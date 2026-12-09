package app.audioflix.player

import app.audioflix.data.EqBand
import app.audioflix.data.EqCurve
import app.audioflix.data.Leveling
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The sound settings applied to interleaved float samples (-1 to 1): bass cut, equalizer, volume
 * leveling, then a limiter so nothing clips. Changing the settings keeps the filters' state, so the
 * sound changes without a click.
 */
class SoundChain(private val sampleRate: Int, private val channels: Int) {
  // Two high-pass stages (a steep bass cut), then one filter per band.
  private val filters = Array(2 + EqBand.entries.size) { Biquad.IDENTITY }
  private val state = Array(filters.size) { DoubleArray(channels * 2) }
  private var preamp = 1.0
  private var leveler: Leveler? = null
  private val limiter = Limiter(sampleRate)

  fun configure(curve: EqCurve, leveling: Leveling) {
    val nyquistSafe = sampleRate * 0.45
    val highPass = curve.highPassHz?.let { Biquad.highPass(sampleRate, it.toDouble(), BUTTERWORTH_Q) } ?: Biquad.IDENTITY
    filters[0] = highPass
    filters[1] = highPass
    EqBand.entries.forEachIndexed { i, band ->
      val db = curve.gainsDb[i].toDouble()
      filters[2 + i] = when {
        db == 0.0 || band.hz >= nyquistSafe -> Biquad.IDENTITY
        i == 0 -> Biquad.lowShelf(sampleRate, LOW_SHELF_HZ, db)
        i == EqBand.entries.lastIndex -> Biquad.highShelf(sampleRate, HIGH_SHELF_HZ.coerceAtMost(nyquistSafe), db)
        else -> Biquad.peaking(sampleRate, band.hz.toDouble(), db, PEAK_Q)
      }
    }
    // A filter that's off forgets its past, so it starts clean when turned on again.
    filters.forEachIndexed { i, filter -> if (filter === Biquad.IDENTITY) state[i].fill(0.0) }
    // Leave some room for boosts, so the limiter has less to catch.
    preamp = dbToGain(-max(0, curve.gainsDb.max()) * PREAMP_SHARE)
    leveler = if (leveling == Leveling.OFF) null else (leveler?.takeIf { it.leveling == leveling } ?: Leveler(sampleRate, leveling))
  }

  /** Processes [frames] frames of [samples] in place. */
  fun process(samples: FloatArray, frames: Int) {
    for (f in 0 until frames) {
      val base = f * channels
      var peak = 0.0
      for (c in 0 until channels) {
        var x = samples[base + c].toDouble()
        for (i in filters.indices) {
          val filter = filters[i]
          if (filter !== Biquad.IDENTITY) x = filter.process(x, state[i], c * 2)
        }
        x *= preamp
        samples[base + c] = x.toFloat()
        peak = max(peak, abs(x))
      }
      var gain = leveler?.gainFor(samples, base, channels) ?: 1.0
      gain = limiter.gainFor(peak * gain) * gain
      if (gain != 1.0) for (c in 0 until channels) samples[base + c] = (samples[base + c] * gain).toFloat()
    }
  }

  /** Forgets the past, after a seek or when the sound was off for a while. */
  fun reset() {
    state.forEach { it.fill(0.0) }
    leveler?.reset()
    limiter.reset()
  }

  companion object {
    private const val BUTTERWORTH_Q = 0.7071
    private const val PEAK_Q = 1.0
    private const val LOW_SHELF_HZ = 120.0
    private const val HIGH_SHELF_HZ = 7_000.0
    private const val PREAMP_SHARE = 0.5
  }
}

/** A second-order filter, normalised so a0 is 1 (formulas from the Audio EQ Cookbook). */
class Biquad(
  private val b0: Double,
  private val b1: Double,
  private val b2: Double,
  private val a1: Double,
  private val a2: Double,
) {
  /** Filters one sample; [z] holds the filter's memory for a channel at [at] and [at] + 1. */
  fun process(x: Double, z: DoubleArray, at: Int): Double {
    val y = b0 * x + z[at]
    z[at] = b1 * x - a1 * y + z[at + 1]
    z[at + 1] = b2 * x - a2 * y
    return y
  }

  /** How much this filter changes the level at [hz], in dB. */
  fun responseDb(sampleRate: Int, hz: Double): Double {
    val w = 2 * PI * hz / sampleRate
    val cos1 = cos(w)
    val sin1 = sin(w)
    val cos2 = cos(2 * w)
    val sin2 = sin(2 * w)
    val numerator = hypot(b0 + b1 * cos1 + b2 * cos2, -(b1 * sin1 + b2 * sin2))
    val denominator = hypot(1 + a1 * cos1 + a2 * cos2, -(a1 * sin1 + a2 * sin2))
    return 20 * log10(numerator / denominator)
  }

  companion object {
    val IDENTITY = Biquad(1.0, 0.0, 0.0, 0.0, 0.0)

    fun peaking(sampleRate: Int, hz: Double, db: Double, q: Double): Biquad {
      val a = 10.0.pow(db / 40)
      val w = 2 * PI * hz / sampleRate
      val alpha = sin(w) / (2 * q)
      return normalised(1 + alpha * a, -2 * cos(w), 1 - alpha * a, 1 + alpha / a, -2 * cos(w), 1 - alpha / a)
    }

    fun lowShelf(sampleRate: Int, hz: Double, db: Double): Biquad {
      val a = 10.0.pow(db / 40)
      val w = 2 * PI * hz / sampleRate
      val cosW = cos(w)
      val beta = 2 * sqrt(a) * sin(w) / 2 / SHELF_Q
      return normalised(
        a * ((a + 1) - (a - 1) * cosW + beta),
        2 * a * ((a - 1) - (a + 1) * cosW),
        a * ((a + 1) - (a - 1) * cosW - beta),
        (a + 1) + (a - 1) * cosW + beta,
        -2 * ((a - 1) + (a + 1) * cosW),
        (a + 1) + (a - 1) * cosW - beta,
      )
    }

    fun highShelf(sampleRate: Int, hz: Double, db: Double): Biquad {
      val a = 10.0.pow(db / 40)
      val w = 2 * PI * hz / sampleRate
      val cosW = cos(w)
      val beta = 2 * sqrt(a) * sin(w) / 2 / SHELF_Q
      return normalised(
        a * ((a + 1) + (a - 1) * cosW + beta),
        -2 * a * ((a - 1) + (a + 1) * cosW),
        a * ((a + 1) + (a - 1) * cosW - beta),
        (a + 1) - (a - 1) * cosW + beta,
        2 * ((a - 1) - (a + 1) * cosW),
        (a + 1) - (a - 1) * cosW - beta,
      )
    }

    fun highPass(sampleRate: Int, hz: Double, q: Double): Biquad {
      val w = 2 * PI * hz / sampleRate
      val cosW = cos(w)
      val alpha = sin(w) / (2 * q)
      return normalised((1 + cosW) / 2, -(1 + cosW), (1 + cosW) / 2, 1 + alpha, -2 * cosW, 1 - alpha)
    }

    private fun normalised(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) =
      Biquad(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)

    private const val SHELF_Q = 0.7071
  }
}

/**
 * Volume leveling: a compressor that brings loud passages down towards quiet ones, then lifts
 * everything, so dialogue comes up and explosions come down. Near-silence isn't lifted, so hiss
 * between scenes stays quiet.
 */
class Leveler(sampleRate: Int, val leveling: Leveling) {
  private val strong = leveling == Leveling.STRONG
  private val thresholdDb = if (strong) -34.0 else -26.0
  private val ratio = if (strong) 4.0 else 2.0
  private val makeupDb = if (strong) 12.0 else 6.0
  private val releaseMs = if (strong) 300.0 else 400.0

  private val levelCoefficient = smoothing(sampleRate, LEVEL_MS)
  private val attackCoefficient = smoothing(sampleRate, ATTACK_MS)
  private val releaseCoefficient = smoothing(sampleRate, releaseMs)
  private var meanSquare = 0.0
  private var gainDb = 0.0

  /** The gain for the frame at [base] in [samples]. */
  fun gainFor(samples: FloatArray, base: Int, channels: Int): Double {
    var square = 0.0
    for (c in 0 until channels) {
      val x = samples[base + c].toDouble()
      square = max(square, x * x)
    }
    meanSquare += (square - meanSquare) * levelCoefficient
    val target = targetGainDb(10 * log10(meanSquare + 1e-12))
    val coefficient = if (target < gainDb) attackCoefficient else releaseCoefficient
    gainDb += (target - gainDb) * coefficient
    return dbToGain(gainDb)
  }

  /** The gain for a steady sound at [levelDb], once settled. */
  fun targetGainDb(levelDb: Double): Double {
    val over = levelDb - thresholdDb
    val reduction = when {
      over <= -KNEE_DB / 2 -> 0.0
      over >= KNEE_DB / 2 -> over * (1 - 1 / ratio)
      else -> (1 - 1 / ratio) * (over + KNEE_DB / 2).pow(2) / (2 * KNEE_DB)
    }
    // Fade the lift out towards silence.
    val lift = (makeupDb - max(0.0, SILENCE_DB - levelDb)).coerceAtLeast(0.0)
    return lift - reduction
  }

  fun reset() {
    meanSquare = 0.0
    gainDb = 0.0
  }

  private companion object {
    const val LEVEL_MS = 30.0
    const val ATTACK_MS = 15.0
    const val KNEE_DB = 6.0
    const val SILENCE_DB = -55.0
  }
}

/** Keeps peaks just under full scale: turns down at once when needed, and back up gradually. */
class Limiter(sampleRate: Int) {
  private val releaseCoefficient = smoothing(sampleRate, RELEASE_MS)
  private var gain = 1.0

  /** The gain for a frame whose loudest sample is [peak]. */
  fun gainFor(peak: Double): Double {
    gain += (1 - gain) * releaseCoefficient
    if (peak * gain > CEILING) gain = CEILING / peak
    return gain
  }

  fun reset() {
    gain = 1.0
  }

  companion object {
    /** -1 dB below full scale. */
    const val CEILING = 0.891
    private const val RELEASE_MS = 80.0
  }
}

/** The per-sample step that covers about 63% of the way to a target in [ms]. */
private fun smoothing(sampleRate: Int, ms: Double) = 1 - exp(-1000.0 / (ms * sampleRate))

internal fun dbToGain(db: Double) = 10.0.pow(db / 20)
