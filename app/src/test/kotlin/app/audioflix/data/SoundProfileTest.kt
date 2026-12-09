package app.audioflix.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundProfileTest {
  @Test fun offByDefault() {
    assertTrue(SoundProfile().isOff)
    assertFalse(SoundProfile(leveling = Leveling.GENTLE).isOff)
  }

  @Test fun customStartsFromThePresetInUse() {
    val custom = SoundProfile(preset = SoundPreset.CLEAR_VOICES).choose(SoundPreset.CUSTOM)
    assertEquals(SoundPreset.CLEAR_VOICES.curveOrNull()!!.gainsDb, custom.customGainsDb)
  }

  @Test fun onlyTheSpeakerCutsDeepBassAndNotWhenOff() {
    val sound = SoundSettings(
      speaker = SoundProfile(preset = SoundPreset.CUSTOM),
      headphones = SoundProfile(preset = SoundPreset.CINEMA),
    )
    assertEquals(SPEAKER_HIGH_PASS_HZ, sound[SoundOutput.SPEAKER].curve.highPassHz)
    assertEquals(null, sound[SoundOutput.HEADPHONES].curve.highPassHz)
    assertTrue(SoundSettings()[SoundOutput.SPEAKER].isOff)
  }

  @Test fun customKeepsItsOwnSettingWhenChosenAgain() {
    val custom = SoundProfile(preset = SoundPreset.CUSTOM, customGainsDb = listOf(1, 2, 3, 4, 5))
    assertEquals(listOf(1, 2, 3, 4, 5), custom.choose(SoundPreset.CUSTOM).customGainsDb)
  }

  @Test fun gainsStayInRange() {
    val profile = SoundProfile(preset = SoundPreset.CUSTOM).withGain(EqBand.VOICE, 40)
    assertEquals(EqBand.MAX_DB, profile.customGainsDb[EqBand.VOICE.ordinal])
  }

  @Test fun savedGainsRoundTrip() {
    val gains = listOf(-3, 0, 2, 12, -12)
    assertEquals(gains, SoundProfile.parseGains(SoundProfile.formatGains(gains)))
    assertEquals(EqCurve.FLAT.gainsDb, SoundProfile.parseGains("1,2"))
    assertEquals(EqCurve.FLAT.gainsDb, SoundProfile.parseGains("a,b,c,d,e"))
    assertEquals(EqCurve.FLAT.gainsDb, SoundProfile.parseGains(null))
  }

  @Test fun summaries() {
    assertEquals("Off", SoundProfile().summary)
    assertEquals("Strong volume leveling", SoundProfile(leveling = Leveling.STRONG).summary)
    assertEquals(
      "Cinema, gentle volume leveling",
      SoundProfile(preset = SoundPreset.CINEMA, leveling = Leveling.GENTLE).summary,
    )
  }

  @Test fun spokenLabels() {
    assertEquals("Voice, 3 kilohertz", EqBand.VOICE.spokenLabel)
    assertEquals("Bass, 100 hertz", EqBand.BASS.spokenLabel)
    assertEquals("plus 4 decibels", spokenDecibels(4))
    assertEquals("minus 1 decibel", spokenDecibels(-1))
  }
}
