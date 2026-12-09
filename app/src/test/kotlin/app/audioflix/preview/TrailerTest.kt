package app.audioflix.preview

import app.audioflix.audio.AUDIO_RATE
import app.audioflix.audio.Edits
import app.audioflix.audio.Pcm
import app.audioflix.audio.Stereo
import app.audioflix.audio.framesOf
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MomentPickerTest {
  private val frame = Pcm.ENVELOPE_MS

  /** 16 seconds of loudness: [quiet] everywhere, with [loud] from [from] to [to] seconds. */
  private fun envelope(quiet: Float, loud: Float = quiet, from: Double = 0.0, to: Double = 0.0) =
    FloatArray(16_000 / frame) { i -> if (i * frame / 1000.0 in from..to) loud else quiet }

  @Test fun prefersDramaOverSilenceAndCalm() {
    val candidates = listOf(
      Candidate(0, envelope(-70f)),
      Candidate(60_000, envelope(-30f)),
      Candidate(120_000, envelope(-35f, loud = -6f, from = 8.0, to = 11.0)),
    )
    val moment = MomentPicker.pick(candidates).first { it.candidate == 2 }
    assertTrue(candidates[2].startMs >= 0)
    // The loud stretch is inside the moment, late rather than early.
    assertTrue(moment.offsetMs < 8_000 && moment.offsetMs + moment.lengthMs > 9_000)
    assertTrue(MomentPicker.pick(candidates).none { it.candidate == 0 })
  }

  @Test fun picksFiveInOrderGettingShorter() {
    val random = Random(7)
    val candidates = (0 until 16).map { i ->
      Candidate(i * 300_000L, FloatArray(16_000 / frame) { -40f + 25f * random.nextFloat() })
    }
    val moments = MomentPicker.pick(candidates, Random(1))
    assertEquals(MomentPicker.LENGTHS_MS.size, moments.size)
    assertEquals(moments.map { it.candidate }.sorted(), moments.map { it.candidate })
    assertTrue(moments.first().lengthMs > moments.last().lengthMs)
  }

  @Test fun cutsLandInPauses() {
    // Speech-like: loud, with a short pause every second and a half.
    val e = FloatArray(16_000 / frame) { i -> if ((i * frame) % 1_500 < 200) -70f else -18f + (i % 7) }
    val moment = MomentPicker.best(listOf(Candidate(0, e)), 0, 8_000)
    assertNotNull(moment)
    assertEquals(-70f, e[(moment!!.offsetMs / frame).toInt()])
    assertEquals(-70f, e[((moment.offsetMs + moment.lengthMs) / frame).toInt()])
  }

  @Test fun nothingFromSilence() {
    assertTrue(MomentPicker.pick(List(6) { Candidate(it * 1000L, envelope(-80f)) }).isEmpty())
  }
}

class TrailerMixTest {
  private fun tone(seconds: Double, hz: Double, level: Double) =
    Stereo(FloatArray(framesOf(seconds) * 2) { (level * sin(2 * PI * hz * (it / 2) / AUDIO_RATE)).toFloat() })

  @Test fun effectsAreTheLengthAskedAndFullScale() {
    val random = Random(3)
    for (fx in listOf(
      TrailerFx.rumble(2.0, random),
      TrailerFx.whoosh(1.4, random),
      TrailerFx.boom(2.5, random),
      TrailerFx.riser(3.0, random),
    )) {
      assertTrue(fx.samples.all { it.isFinite() })
      assertEquals(1f, fx.samples.maxOf { abs(it) }, 1e-4f)
    }
    assertEquals(framesOf(1.4), TrailerFx.whoosh(1.4, random).frames)
  }

  @Test fun echoesRingOnAfterTheSound() {
    val echoes = TrailerFx.echoes(tone(0.5, 440.0, 0.5), tailSeconds = 1.0)
    assertEquals(framesOf(1.5), echoes.frames)
    val late = echoes.samples.copyOfRange(framesOf(0.6) * 2, framesOf(0.9) * 2)
    assertTrue(Pcm.rms(late) > 0.01)
  }

  @Test fun trailerNeverClipsAndHoldsEveryMoment() {
    val clips = listOf(11.0, 9.0, 7.5, 6.0, 4.5).map { tone(it, 220.0, 0.9) }
    val trailer = TrailerMixer.mix(clips, strongest = 1, random = Random(5))
    assertTrue(trailer.samples.all { abs(it) <= Edits.CEILING + 1e-4 })
    val clipSeconds = clips.sumOf { it.frames.toDouble() / AUDIO_RATE }
    val seconds = trailer.frames.toDouble() / AUDIO_RATE
    assertTrue("$seconds seconds", seconds > clipSeconds + 1.5 && seconds < clipSeconds + 12)
  }

  @Test fun quietAndLoudMomentsComeOutAlike() {
    val trailer = TrailerMixer.mix(listOf(tone(8.0, 300.0, 0.05), tone(8.0, 300.0, 0.5)), 0, Random(1))
    // Middle second of each moment.
    val first = Pcm.rms(trailer.samples.copyOfRange(framesOf(4.0) * 2, framesOf(5.0) * 2))
    val second = Pcm.rms(trailer.samples.copyOfRange(framesOf(13.5) * 2, framesOf(14.5) * 2))
    assertTrue("$first vs $second", abs(Pcm.toDb(first) - Pcm.toDb(second)) < 4)
  }

  @Test fun fadesEndAtSilence() {
    val clip = tone(1.0, 100.0, 0.5)
    Edits.fade(clip, 0.2, 0.2)
    assertEquals(0f, clip.samples[0], 1e-6f)
    assertEquals(0f, clip.samples.last(), 1e-3f)
  }
}

class PcmTest {
  @Test fun monoBecomesStereo() {
    assertEquals(listOf(0.1f, 0.1f, 0.2f, 0.2f), Pcm.toStereo(floatArrayOf(0.1f, 0.2f), 1).toList())
  }

  @Test fun resamplingKeepsLength() {
    val stereo = FloatArray(48_000 * 2) { 0.5f }
    val out = Pcm.resample(stereo, 48_000, AUDIO_RATE)
    assertEquals(AUDIO_RATE * 2, out.size)
    assertTrue(out.all { abs(it - 0.5f) < 1e-6 })
  }

  @Test fun envelopeFollowsLoudness() {
    val loud = FloatArray(AUDIO_RATE * 2) { if (it < AUDIO_RATE) 0.5f else 0.005f }
    val e = Pcm.envelopeDb(loud, AUDIO_RATE)
    assertEquals(20, e.size)
    assertEquals(-6f, e.first(), 0.1f)
    assertEquals(-46f, e.last(), 0.1f)
  }
}
