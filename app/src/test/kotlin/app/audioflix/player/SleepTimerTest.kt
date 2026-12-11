package app.audioflix.player

import app.audioflix.data.SleepTimerSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepTimerTest {
  private val minute = 60_000L

  private fun counting(timer: SleepTimer) = timer.state.value as SleepTimerState.Counting

  @Test fun toggleStartsAtTheDefaultAndStops() {
    val timer = SleepTimer()

    assertTrue(timer.toggle(30))
    assertEquals(SleepTimerState.Counting(30 * minute, 30 * minute), timer.state.value)
    assertFalse(timer.toggle(30))
    assertEquals(SleepTimerState.Off, timer.state.value)
  }

  @Test fun toggleTurnsOffAnEndOfEpisodeTimer() {
    val timer = SleepTimer()
    timer.startEndOfTrack()

    assertFalse(timer.toggle(30))
    assertEquals(SleepTimerState.Off, timer.state.value)
  }

  @Test fun countsDownOnlyWhilePlaying() {
    val timer = SleepTimer()
    timer.start(10)

    timer.tick(minute, playing = true)
    timer.tick(5 * minute, playing = false)

    assertEquals(9 * minute, counting(timer).remainingMs)
  }

  @Test fun runningOutTurnsItOffAndSaysSo() {
    val timer = SleepTimer()
    timer.start(5)

    assertFalse(timer.tick(5 * minute - 1, playing = true))
    assertTrue(timer.tick(1, playing = true))
    assertEquals(SleepTimerState.Off, timer.state.value)
    // Once off, nothing more runs out.
    assertFalse(timer.tick(minute, playing = true))
  }

  @Test fun minutesLeftRoundUp() {
    val timer = SleepTimer()
    timer.start(10)

    timer.tick(30_000, playing = true)
    assertEquals(10, counting(timer).minutesLeft)
    timer.tick(9 * minute, playing = true)
    assertEquals(1, counting(timer).minutesLeft)
  }

  @Test fun addingTimeLengthensTheCountdownAndItsReset() {
    val timer = SleepTimer()
    timer.start(20)
    timer.tick(15 * minute, playing = true)

    timer.add(10)

    assertEquals(SleepTimerState.Counting(30 * minute, 15 * minute), timer.state.value)
  }

  @Test fun addingTimeDoesNothingWhenOff() {
    val timer = SleepTimer()
    timer.add(10)

    assertEquals(SleepTimerState.Off, timer.state.value)
  }

  @Test fun screenOnStartsOverOnlyWhenSetTo() {
    val timer = SleepTimer()
    timer.start(30)
    timer.tick(20 * minute, playing = true)

    timer.onScreenOn(SleepTimerSettings(resetOnScreenOn = false))
    assertEquals(10 * minute, counting(timer).remainingMs)

    timer.onScreenOn(SleepTimerSettings(resetOnScreenOn = true))
    assertEquals(30 * minute, counting(timer).remainingMs)
  }

  @Test fun screenOnDoesNotStartATimerThatIsOff() {
    val timer = SleepTimer()
    timer.onScreenOn(SleepTimerSettings(resetOnScreenOn = true))

    assertEquals(SleepTimerState.Off, timer.state.value)
  }

  @Test fun screenOffStartsTheTimerAtTheDefaultWhileListening() {
    val timer = SleepTimer()
    val settings = SleepTimerSettings(defaultMinutes = 15, startOnScreenOff = true)

    timer.onScreenOff(settings, playing = false)
    assertEquals(SleepTimerState.Off, timer.state.value)

    timer.onScreenOff(settings, playing = true)
    assertEquals(SleepTimerState.Counting(15 * minute, 15 * minute), timer.state.value)
  }

  @Test fun screenOffStartsARunningTimerOverAtItsOwnLength() {
    val timer = SleepTimer()
    timer.start(60)
    timer.tick(50 * minute, playing = true)

    timer.onScreenOff(SleepTimerSettings(defaultMinutes = 15, startOnScreenOff = true), playing = true)

    assertEquals(SleepTimerState.Counting(60 * minute, 60 * minute), timer.state.value)
  }

  @Test fun screenOffDoesNothingUnlessSetTo() {
    val timer = SleepTimer()
    timer.onScreenOff(SleepTimerSettings(startOnScreenOff = false), playing = true)

    assertEquals(SleepTimerState.Off, timer.state.value)
  }

  @Test fun screenOffLeavesAnEndOfEpisodeTimerAlone() {
    val timer = SleepTimer()
    timer.startEndOfTrack()

    timer.onScreenOff(SleepTimerSettings(startOnScreenOff = true), playing = true)

    assertEquals(SleepTimerState.EndOfTrack, timer.state.value)
  }

  @Test fun endOfEpisodePauseEndsOnlyThatTimer() {
    val timer = SleepTimer()
    assertFalse(timer.onTrackEndPause())

    timer.start(30)
    assertFalse(timer.onTrackEndPause())
    assertTrue(timer.state.value is SleepTimerState.Counting)

    timer.startEndOfTrack()
    assertTrue(timer.onTrackEndPause())
    assertEquals(SleepTimerState.Off, timer.state.value)
  }

  @Test fun volumeFadesOverTheLastSeconds() {
    val timer = SleepTimer()
    assertEquals(1f, timer.volume(30), 0f)

    timer.start(1)
    timer.tick(30_000, playing = true)
    assertEquals(1f, timer.volume(30), 0f)

    timer.tick(15_000, playing = true)
    assertEquals(0.25f, timer.volume(30), 0.001f)
    assertEquals(1f, timer.volume(0), 0f)
  }

  @Test fun settingsFallBackToDefaultsForChoicesNotOffered() {
    val settings = SleepTimerSettings.of(defaultMinutes = 7, resetOnScreenOn = true, startOnScreenOff = true, fadeSeconds = 45)

    assertEquals(SleepTimerSettings.DEFAULT_MINUTES, settings.defaultMinutes)
    assertEquals(SleepTimerSettings.DEFAULT_FADE, settings.fadeSeconds)
    assertTrue(settings.resetOnScreenOn)
    assertTrue(settings.startOnScreenOff)
  }
}
