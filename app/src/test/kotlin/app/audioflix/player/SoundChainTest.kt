package app.audioflix.player

import app.audioflix.data.EqBand
import app.audioflix.data.EqCurve
import app.audioflix.data.Leveling
import app.audioflix.data.SoundPreset
import app.audioflix.data.SoundProfile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundChainTest {
  private val rate = 48_000

  @Test fun peakingFilterLiftsItsBandByTheGain() {
    val filter = Biquad.peaking(rate, 3_000.0, 5.0, 1.0)
    assertEquals(5.0, filter.responseDb(rate, 3_000.0), 0.01)
    assertEquals(0.0, filter.responseDb(rate, 100.0), 0.2)
  }

  @Test fun shelvesLiftTheirEnds() {
    assertEquals(6.0, Biquad.lowShelf(rate, 120.0, 6.0).responseDb(rate, 20.0), 0.5)
    assertEquals(-3.0, Biquad.highShelf(rate, 7_000.0, -3.0).responseDb(rate, 18_000.0), 0.5)
  }

  @Test fun highPassCutsDeepBass() {
    val filter = Biquad.highPass(rate, 150.0, 0.7071)
    assertTrue(filter.responseDb(rate, 40.0) < -20)
    assertEquals(0.0, filter.responseDb(rate, 1_000.0), 0.2)
  }

  @Test fun flatChainLeavesTheSoundAlone() {
    val chain = SoundChain(rate, 2)
    chain.configure(EqCurve.FLAT, Leveling.OFF)
    val samples = stereoTone(440.0, 0.5, 4_800)
    val original = samples.copyOf()
    chain.process(samples, 4_800)
    for (i in samples.indices) assertEquals(original[i], samples[i], 1e-6f)
  }

  @Test fun speakerClearVoicesLiftsSpeechAndCutsRumble() {
    val curve = SoundProfile(preset = SoundPreset.CLEAR_VOICES, onSpeaker = true).curve
    assertTrue(levelDb(curve, 3_000.0) - levelDb(curve, 1_000.0) > 3)
    assertTrue(levelDb(curve, 50.0) - levelDb(curve, 1_000.0) < -15)
  }

  @Test fun boostsNeverClip() {
    val chain = SoundChain(rate, 2)
    chain.configure(EqCurve(List(EqBand.entries.size) { EqBand.MAX_DB }), Leveling.STRONG)
    val samples = stereoTone(100.0, 1.0, rate)
    chain.process(samples, rate)
    assertTrue(samples.all { abs(it) <= Limiter.CEILING + 1e-4f })
  }

  @Test fun levelingBringsQuietAndLoudCloser() {
    for (leveling in listOf(Leveling.GENTLE, Leveling.STRONG)) {
      val quiet = settledRms(0.02, leveling)
      val loud = settledRms(0.5, leveling)
      val inputGap = 20 * log10(0.5 / 0.02)
      val outputGap = 20 * log10(loud / quiet)
      assertTrue("$leveling: $outputGap dB apart, was $inputGap", outputGap < inputGap - 6)
      assertTrue("$leveling lifts quiet sounds", quiet > rms(stereoTone(1_000.0, 0.02, rate)))
    }
  }

  @Test fun levelingLeavesNearSilenceAlone() {
    val leveler = Leveler(rate, Leveling.STRONG)
    assertEquals(0.0, leveler.targetGainDb(-80.0), 0.01)
    assertTrue(leveler.targetGainDb(-40.0) > 10)
  }

  /** The level of a steady tone at [hz] after [curve], in dB. */
  private fun levelDb(curve: EqCurve, hz: Double): Double {
    val chain = SoundChain(rate, 1)
    chain.configure(curve, Leveling.OFF)
    val samples = FloatArray(rate) { (0.1 * sin(2 * PI * hz * it / rate)).toFloat() }
    chain.process(samples, rate)
    return 20 * log10(rms(samples.copyOfRange(rate / 2, rate)) / (0.1 / sqrt(2.0)))
  }

  private fun settledRms(amplitude: Double, leveling: Leveling): Double {
    val chain = SoundChain(rate, 2)
    chain.configure(EqCurve.FLAT, leveling)
    val samples = stereoTone(1_000.0, amplitude, rate * 3)
    chain.process(samples, rate * 3)
    return rms(samples.copyOfRange(samples.size - rate, samples.size))
  }

  private fun stereoTone(hz: Double, amplitude: Double, frames: Int) =
    FloatArray(frames * 2) { (amplitude * sin(2 * PI * hz * (it / 2) / rate)).toFloat() }

  private fun rms(samples: FloatArray): Double {
    val sum = samples.sumOf { it.toDouble() * it }
    return sqrt(sum / samples.size)
  }
}
