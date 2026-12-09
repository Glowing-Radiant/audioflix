package app.audioflix.audio

import kotlin.math.abs
import kotlin.math.exp

/** Simple edits on clips: fades, evening out loudness, and keeping peaks from clipping. */
object Edits {
  /** The loudest a clip may peak, 1 dB under full scale. */
  const val CEILING = 0.89

  /** Fades [clip] in and out, in place, along a smooth curve. */
  fun fade(clip: Stereo, inSeconds: Double, outSeconds: Double) {
    val inFrames = framesOf(inSeconds).coerceAtMost(clip.frames)
    val outFrames = framesOf(outSeconds).coerceAtMost(clip.frames)
    for (f in 0 until inFrames) scale(clip, f, smooth(f.toDouble() / inFrames))
    for (f in 0 until outFrames) scale(clip, clip.frames - 1 - f, smooth(f.toDouble() / outFrames))
  }

  /** [clip] brought to about [level] (root mean square), never more than 12 dB louder or quieter. */
  fun leveled(clip: Stereo, level: Double): Stereo {
    val rms = Pcm.rms(clip.samples)
    val gain = if (rms <= 0) 1f else (level / rms).coerceIn(0.25, 4.0).toFloat()
    return Stereo(FloatArray(clip.samples.size) { clip.samples[it] * gain })
  }

  /** Keeps peaks under [CEILING], in place: turns down at once when needed and back up over a moment. */
  fun limit(clip: Stereo) {
    val release = 1 - exp(-1000.0 / (120.0 * AUDIO_RATE))
    var gain = 1.0
    for (f in 0 until clip.frames) {
      val peak = maxOf(abs(clip.samples[f * 2]), abs(clip.samples[f * 2 + 1])).toDouble()
      gain += (1 - gain) * release
      if (peak * gain > CEILING) gain = CEILING / peak
      clip.samples[f * 2] = (clip.samples[f * 2] * gain).toFloat()
      clip.samples[f * 2 + 1] = (clip.samples[f * 2 + 1] * gain).toFloat()
    }
  }

  /** Adds [sound] into [out] at [atSeconds] (cut off at the start and end), at [gain]. */
  fun add(out: Stereo, sound: Stereo, atSeconds: Double, gain: Float) {
    val at = framesOf(atSeconds)
    for (f in 0 until sound.frames) {
      val o = at + f
      if (o < 0) continue
      if (o >= out.frames) break
      out.samples[o * 2] += sound.samples[f * 2] * gain
      out.samples[o * 2 + 1] += sound.samples[f * 2 + 1] * gain
    }
  }

  private fun smooth(t: Double) = (t * t * (3 - 2 * t)).toFloat()

  private fun scale(clip: Stereo, frame: Int, gain: Float) {
    clip.samples[frame * 2] *= gain
    clip.samples[frame * 2 + 1] *= gain
  }
}
