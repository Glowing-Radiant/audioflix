package app.audioflix.player

import app.audioflix.data.SleepTimerSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where the sleep timer is. */
sealed interface SleepTimerState {
  /** Not running: playback carries on. */
  data object Off : SleepTimerState

  /**
   * Counting down: [remainingMs] of listening left out of [totalMs]. It only counts while audio
   * plays, so a pause, by the listener or a call, holds it.
   */
  data class Counting(val totalMs: Long, val remainingMs: Long) : SleepTimerState {
    /** Whole minutes left, rounded up, so "1 minute" covers the last minute. */
    val minutesLeft: Int get() = ((remainingMs + MINUTE_MS - 1) / MINUTE_MS).toInt()
  }

  /** Playback pauses when the episode or chapter playing ends. */
  data object EndOfTrack : SleepTimerState
}

/**
 * The sleep timer. The player turns it on and off; the playback service feeds it time while audio
 * plays ([tick]) and the screen turning on and off, fades the volume by [volume] and pauses when
 * [tick] says time is up. It knows nothing of Android, so the rules can be tested on their own.
 */
class SleepTimer {
  private val _state = MutableStateFlow<SleepTimerState>(SleepTimerState.Off)
  val state: StateFlow<SleepTimerState> = _state.asStateFlow()

  /** Counts down from [minutes], replacing whatever was running. */
  fun start(minutes: Int) {
    val ms = minutes * MINUTE_MS
    _state.value = SleepTimerState.Counting(totalMs = ms, remainingMs = ms)
  }

  /** Pauses at the end of the episode or chapter playing. */
  fun startEndOfTrack() {
    _state.value = SleepTimerState.EndOfTrack
  }

  fun stop() {
    _state.value = SleepTimerState.Off
  }

  /** The player's one-tap toggle: on at [defaultMinutes] when off, off when running. True if it's now on. */
  fun toggle(defaultMinutes: Int): Boolean {
    if (_state.value == SleepTimerState.Off) {
      start(defaultMinutes)
      return true
    }
    stop()
    return false
  }

  /** Adds [minutes] to a running countdown; the total grows too, so a reset goes back to the longer length. */
  fun add(minutes: Int) {
    val counting = _state.value as? SleepTimerState.Counting ?: return
    val ms = minutes * MINUTE_MS
    _state.value = SleepTimerState.Counting(totalMs = counting.totalMs + ms, remainingMs = counting.remainingMs + ms)
  }

  /**
   * [elapsedMs] went by, with audio playing when [playing]. True when time just ran out: the timer
   * is then off and playback should pause.
   */
  fun tick(elapsedMs: Long, playing: Boolean): Boolean {
    val counting = _state.value as? SleepTimerState.Counting ?: return false
    if (!playing || elapsedMs <= 0) return false
    val remaining = counting.remainingMs - elapsedMs
    if (remaining <= 0) {
      _state.value = SleepTimerState.Off
      return true
    }
    _state.value = counting.copy(remainingMs = remaining)
    return false
  }

  /**
   * The screen came on. With [SleepTimerSettings.resetOnScreenOn], a countdown starts over at its
   * full length, so picking up the phone shows the listener is still awake.
   */
  fun onScreenOn(settings: SleepTimerSettings) {
    val counting = _state.value as? SleepTimerState.Counting ?: return
    if (settings.resetOnScreenOn) _state.value = counting.copy(remainingMs = counting.totalMs)
  }

  /**
   * The screen went off, with audio playing when [playing]. With
   * [SleepTimerSettings.startOnScreenOff], a countdown starts over at its full length, or one starts
   * at the default length when the timer was off. "End of episode" is left alone: it was chosen.
   */
  fun onScreenOff(settings: SleepTimerSettings, playing: Boolean) {
    if (!settings.startOnScreenOff || !playing) return
    when (val current = _state.value) {
      is SleepTimerState.Counting -> _state.value = current.copy(remainingMs = current.totalMs)
      SleepTimerState.Off -> start(settings.defaultMinutes)
      SleepTimerState.EndOfTrack -> Unit
    }
  }

  /** The player reached the end of an episode or chapter and paused there. True when that was the timer's doing. */
  fun onTrackEndPause(): Boolean {
    if (_state.value != SleepTimerState.EndOfTrack) return false
    _state.value = SleepTimerState.Off
    return true
  }

  /**
   * How loud playback should be, from 1 down to 0 over the last [fadeSeconds] of a countdown. The
   * curve is squared, so the drop sounds even rather than sudden at the end.
   */
  fun volume(fadeSeconds: Int): Float {
    val counting = _state.value as? SleepTimerState.Counting ?: return 1f
    val fadeMs = fadeSeconds * 1_000L
    if (fadeMs <= 0 || counting.remainingMs >= fadeMs) return 1f
    val level = (counting.remainingMs.toFloat() / fadeMs).coerceIn(0f, 1f)
    return level * level
  }
}

internal const val MINUTE_MS = 60_000L
