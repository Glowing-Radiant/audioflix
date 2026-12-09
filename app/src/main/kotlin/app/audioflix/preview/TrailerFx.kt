package app.audioflix.preview

import app.audioflix.audio.AUDIO_RATE
import app.audioflix.audio.Stereo
import app.audioflix.audio.framesOf
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh
import kotlin.random.Random

/**
 * Trailer sound effects, made from noise and tones rather than recordings: a rumble, a whoosh, a
 * boom, a riser and an echo. Each peaks near full scale; the mixer sets how loud each one is.
 */
object TrailerFx {
  /** A low rumble that swells in and settles. */
  fun rumble(seconds: Double, random: Random): Stereo {
    val frames = framesOf(seconds)
    val out = FloatArray(frames * 2)
    val low = OnePole(60.0)
    val lowR = OnePole(60.0)
    var phase = 0.0
    for (f in 0 until frames) {
      val t = f.toDouble() / frames
      val env = if (t < 0.75) (t / 0.75).pow(2) else (1 - t) / 0.25
      phase += 2 * PI * 41 / AUDIO_RATE
      val tone = sin(phase) * 0.5
      out[f * 2] = ((low.process(random.nextDouble(-1.0, 1.0)) * 6 + tone) * env).toFloat()
      out[f * 2 + 1] = ((lowR.process(random.nextDouble(-1.0, 1.0)) * 6 + tone) * env).toFloat()
    }
    return normalised(out)
  }

  /** Air rushing past, left to right, its pitch sweeping up and back down. */
  fun whoosh(seconds: Double, random: Random): Stereo {
    val frames = framesOf(seconds)
    val out = FloatArray(frames * 2)
    val filter = BandPass()
    for (f in 0 until frames) {
      val t = f.toDouble() / frames
      val sweep = if (t < 0.6) t / 0.6 else 1 - (t - 0.6) / 0.4 * 0.7
      val hz = 250 * (5_000.0 / 250).pow(sweep)
      val env = sin(PI * t.pow(0.8)).pow(2)
      val x = filter.process(random.nextDouble(-1.0, 1.0), hz, 1.4) * env
      val pan = t
      out[f * 2] = (x * (1 - pan * 0.7)).toFloat()
      out[f * 2 + 1] = (x * (0.3 + pan * 0.7)).toFloat()
    }
    return normalised(out)
  }

  /** A deep hit: a falling low tone with a short crack on top, ringing away. */
  fun boom(seconds: Double, random: Random): Stereo {
    val frames = framesOf(seconds)
    val out = FloatArray(frames * 2)
    val crack = OnePole(1_800.0)
    var phase = 0.0
    for (f in 0 until frames) {
      val time = f.toDouble() / AUDIO_RATE
      val hz = 32 + 48 * exp(-time / 0.35)
      phase += 2 * PI * hz / AUDIO_RATE
      val body = sin(phase) * exp(-time / 0.7)
      val noise = crack.process(random.nextDouble(-1.0, 1.0)) * exp(-time / 0.04) * 2.5
      val attack = min(1.0, time / 0.004)
      val x = tanh((body + noise) * 1.6 * attack)
      out[f * 2] = x.toFloat()
      out[f * 2 + 1] = x.toFloat()
    }
    return normalised(out)
  }

  /** Tension building: rising noise and a climbing tone, getting louder until it stops dead. */
  fun riser(seconds: Double, random: Random): Stereo {
    val frames = framesOf(seconds)
    val out = FloatArray(frames * 2)
    val filter = BandPass()
    val filterR = BandPass()
    var phase = 0.0
    for (f in 0 until frames) {
      val t = f.toDouble() / frames
      val hz = 300 * (6_000.0 / 300).pow(t)
      val toneHz = 110 * (880.0 / 110).pow(t * t)
      phase += 2 * PI * toneHz / AUDIO_RATE
      val env = t.pow(2.2)
      val tone = (sin(phase) + 0.3 * sin(phase * 2.01)) * 0.35
      out[f * 2] = ((filter.process(random.nextDouble(-1.0, 1.0), hz, 2.0) + tone) * env).toFloat()
      out[f * 2 + 1] = ((filterR.process(random.nextDouble(-1.0, 1.0), hz * 1.03, 2.0) + tone) * env).toFloat()
    }
    return normalised(out)
  }

  /**
   * Only the echoes of [input], bouncing left and right and getting duller as they fade; [tailSeconds]
   * longer than the input so they can ring on after it.
   */
  fun echoes(input: Stereo, tailSeconds: Double, delayMs: Long = 320, feedback: Double = 0.45): Stereo {
    val delay = framesOf(delayMs)
    val frames = input.frames + framesOf(tailSeconds)
    val out = FloatArray(frames * 2)
    val lineL = FloatArray(delay)
    val lineR = FloatArray(delay)
    val dullL = OnePole(3_000.0)
    val dullR = OnePole(3_000.0)
    var at = 0
    for (f in 0 until frames) {
      val inL = if (f < input.frames) input.samples[f * 2] else 0f
      val inR = if (f < input.frames) input.samples[f * 2 + 1] else 0f
      val echoL = lineL[at]
      val echoR = lineR[at]
      out[f * 2] = echoL
      out[f * 2 + 1] = echoR
      // Ping-pong: each side feeds the other.
      lineL[at] = (dullL.process(inR + echoR * feedback)).toFloat()
      lineR[at] = (dullR.process(inL + echoL * feedback)).toFloat()
      at = (at + 1) % delay
    }
    return Stereo(out)
  }

  /** Scales [samples] so the loudest is at full scale. */
  private fun normalised(samples: FloatArray): Stereo {
    var peak = 0f
    for (s in samples) peak = max(peak, kotlin.math.abs(s))
    if (peak > 0) for (i in samples.indices) samples[i] /= peak
    return Stereo(samples)
  }
}

/** A gentle low-pass filter. */
private class OnePole(hz: Double) {
  private val a = 1 - exp(-2 * PI * hz / AUDIO_RATE)
  private var y = 0.0

  fun process(x: Double): Double {
    y += a * (x - y)
    return y
  }
}

/** A band-pass filter whose centre can move every sample (a state-variable filter). */
private class BandPass {
  private var low = 0.0
  private var band = 0.0

  fun process(x: Double, hz: Double, damping: Double): Double {
    val f = 2 * sin(PI * min(hz, AUDIO_RATE / 6.0) / AUDIO_RATE)
    val high = x - low - damping * band
    band += f * high
    low += f * band
    return band
  }
}
