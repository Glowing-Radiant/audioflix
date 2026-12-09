package app.audioflix.audio

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/** Clips (previews, shorts) are made at this rate, in stereo; samples are interleaved floats from -1 to 1. */
const val AUDIO_RATE = 44_100

/** Stereo audio at [AUDIO_RATE]: left, right, left, right... */
class Stereo(val samples: FloatArray) {
  val frames: Int get() = samples.size / 2
  val durationMs: Long get() = frames * 1000L / AUDIO_RATE

  companion object {
    fun silence(frames: Int) = Stereo(FloatArray(frames * 2))
  }
}

fun framesOf(ms: Long): Int = (ms * AUDIO_RATE / 1000).toInt()
fun framesOf(seconds: Double): Int = (seconds * AUDIO_RATE).toInt()

object Pcm {
  /** Interleaved samples with [channels] channels as stereo: mono is doubled, extra channels are dropped. */
  fun toStereo(samples: FloatArray, channels: Int): FloatArray {
    if (channels == 2) return samples
    val frames = samples.size / channels
    val out = FloatArray(frames * 2)
    for (f in 0 until frames) {
      val left = samples[f * channels]
      val right = if (channels > 1) samples[f * channels + 1] else left
      out[f * 2] = left
      out[f * 2 + 1] = right
    }
    return out
  }

  /** Stereo samples from [fromRate] to [toRate], by linear interpolation. */
  fun resample(stereo: FloatArray, fromRate: Int, toRate: Int): FloatArray {
    if (fromRate == toRate || stereo.isEmpty()) return stereo
    val inFrames = stereo.size / 2
    val outFrames = (inFrames.toLong() * toRate / fromRate).toInt()
    val out = FloatArray(outFrames * 2)
    val step = fromRate.toDouble() / toRate
    for (f in 0 until outFrames) {
      val at = f * step
      val i = at.toInt().coerceAtMost(inFrames - 1)
      val next = (i + 1).coerceAtMost(inFrames - 1)
      val t = (at - i).toFloat()
      out[f * 2] = stereo[i * 2] + (stereo[next * 2] - stereo[i * 2]) * t
      out[f * 2 + 1] = stereo[i * 2 + 1] + (stereo[next * 2 + 1] - stereo[i * 2 + 1]) * t
    }
    return out
  }

  /** Loudness every [frameMs] of stereo audio at [rate], in dB below full scale (floor -90). */
  fun envelopeDb(stereo: FloatArray, rate: Int, frameMs: Int = ENVELOPE_MS): FloatArray {
    val per = max(1, rate * frameMs / 1000)
    val frames = stereo.size / 2
    val count = frames / per
    return FloatArray(count) { i ->
      var sum = 0.0
      for (f in i * per until (i + 1) * per) {
        val mid = (stereo[f * 2] + stereo[f * 2 + 1]) * 0.5
        sum += mid * mid
      }
      toDb(sqrt(sum / per))
    }
  }

  /** The overall loudness of [stereo], as a level from 0 to 1 (root mean square). */
  fun rms(stereo: FloatArray): Double {
    if (stereo.isEmpty()) return 0.0
    var sum = 0.0
    for (s in stereo) sum += s.toDouble() * s
    return sqrt(sum / stereo.size)
  }

  fun toDb(level: Double): Float = (20 * log10(max(level, 1e-9))).toFloat().coerceAtLeast(-90f)

  const val ENVELOPE_MS = 50
}
