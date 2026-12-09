package app.audioflix.preview

import app.audioflix.audio.AUDIO_RATE
import app.audioflix.audio.Edits
import app.audioflix.audio.Stereo
import app.audioflix.audio.framesOf
import kotlin.random.Random

/**
 * Lays out a trailer: a rumble swells in under the first moment; whooshes carry each cut, the
 * moment before echoing away; the strongest moment lands with a boom; a riser builds before the
 * last, shortest moment, which comes in after a beat of silence with a boom of its own; and a
 * final hit rings out.
 */
object TrailerMixer {
  /** How loud each moment is made, so quiet and loud ones sit together (root mean square). */
  private const val CLIP_LEVEL = 0.1

  // Peak levels of the effects, under the moments.
  private const val RUMBLE = 0.32f
  private const val WHOOSH = 0.2f
  private const val BOOM = 0.55f
  private const val RISER = 0.22f
  private const val ECHO = 0.45f

  private const val FIRST_CLIP_AT = 1.6
  private const val GAP = 0.15
  private const val DROP = 0.35
  private const val RISER_SECONDS = 3.0
  private const val WHOOSH_SECONDS = 1.4
  private const val ECHO_FROM_END = 1.0
  private const val TAIL = 2.8

  /** Mixes [clips] (in playing order) with effects; [strongest] is the index of the most dramatic. */
  fun mix(clips: List<Stereo>, strongest: Int, random: Random): Stereo {
    require(clips.isNotEmpty())
    val last = clips.lastIndex

    // Where each clip starts, in seconds.
    val starts = DoubleArray(clips.size)
    var t = FIRST_CLIP_AT
    for (i in clips.indices) {
      starts[i] = t
      t += seconds(clips[i]) + if (i + 1 == last) DROP else GAP
    }
    val lastEnd = starts[last] + seconds(clips[last])
    val end = lastEnd + TAIL
    val out = Stereo.silence(framesOf(end))

    Edits.add(out, TrailerFx.rumble(FIRST_CLIP_AT + 2.0, random), 0.0, RUMBLE)
    clips.forEachIndexed { i, raw ->
      val clip = Edits.leveled(raw, CLIP_LEVEL)
      Edits.fade(clip, inSeconds = if (i == 0) 0.8 else 0.06, outSeconds = if (i == last) 0.25 else 0.45)
      Edits.add(out, clip, starts[i], 1f)

      // The end of each moment echoes on into the next.
      val tail = tailOf(clip, ECHO_FROM_END)
      Edits.add(out, TrailerFx.echoes(tail, tailSeconds = 1.8), starts[i] + seconds(clip) - ECHO_FROM_END, ECHO)

      val endsAt = starts[i] + seconds(clip)
      when {
        i == last -> Edits.add(out, TrailerFx.boom(3.0, random), endsAt - 0.05, BOOM)
        i + 1 == last -> {
          Edits.add(out, TrailerFx.riser(RISER_SECONDS, random), endsAt - RISER_SECONDS + DROP * 0.3, RISER)
          Edits.add(out, TrailerFx.boom(2.5, random), starts[last] - 0.02, BOOM)
        }
        else -> Edits.add(out, TrailerFx.whoosh(WHOOSH_SECONDS, random), endsAt + GAP / 2 - WHOOSH_SECONDS * 0.6, WHOOSH)
      }
      if (i == strongest && i != last && i + 1 != last) Edits.add(out, TrailerFx.boom(2.0, random), starts[i] - 0.02, BOOM * 0.8f)
    }

    Edits.fade(out, inSeconds = 0.0, outSeconds = 1.2)
    Edits.limit(out)
    return out
  }

  private fun seconds(clip: Stereo) = clip.frames.toDouble() / AUDIO_RATE

  private fun tailOf(clip: Stereo, seconds: Double): Stereo {
    val frames = framesOf(seconds).coerceAtMost(clip.frames)
    return Stereo(clip.samples.copyOfRange((clip.frames - frames) * 2, clip.frames * 2))
  }
}
