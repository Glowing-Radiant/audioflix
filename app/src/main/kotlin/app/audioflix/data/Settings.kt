package app.audioflix.data

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class Settings(private val prefs: SharedPreferences) {
  private val _wifiOnly = MutableStateFlow(prefs.getBoolean(KEY_WIFI_ONLY, false))
  val wifiOnly: StateFlow<Boolean> = _wifiOnly.asStateFlow()

  private val _playbackSpeed = MutableStateFlow(prefs.getFloat(KEY_SPEED, 1f))
  val playbackSpeed: StateFlow<Float> = _playbackSpeed.asStateFlow()

  private val _skipIntervals = MutableStateFlow(
    SkipIntervals.of(
      backSeconds = prefs.getInt(KEY_SKIP_BACK, SkipIntervals.DEFAULT_BACK),
      forwardSeconds = prefs.getInt(KEY_SKIP_FORWARD, SkipIntervals.DEFAULT_FORWARD),
    ),
  )

  /** How far the player's back and forward buttons move. */
  val skipIntervals: StateFlow<SkipIntervals> = _skipIntervals.asStateFlow()

  private val fastDownloads = mutableMapOf<String, MutableStateFlow<Boolean>>()

  /** Whether [providerId]'s downloads use several connections at once; [default] until changed. */
  fun fastDownloads(providerId: String, default: Boolean): StateFlow<Boolean> = synchronized(fastDownloads) {
    fastDownloads.getOrPut(providerId) { MutableStateFlow(prefs.getBoolean(KEY_FAST + providerId, default)) }
  }

  fun setFastDownloads(providerId: String, value: Boolean) {
    prefs.edit().putBoolean(KEY_FAST + providerId, value).apply()
    synchronized(fastDownloads) { fastDownloads.getOrPut(providerId) { MutableStateFlow(value) } }.value = value
  }

  private val _autoRewind = MutableStateFlow(
    AutoRewind(
      enabled = prefs.getBoolean(KEY_REWIND_ON, false),
      shortSeconds = prefs.getInt(KEY_REWIND_SHORT, AutoRewind.DEFAULT_SHORT),
      longSeconds = prefs.getInt(KEY_REWIND_LONG, AutoRewind.DEFAULT_LONG),
      longPauseMinutes = prefs.getInt(KEY_REWIND_AFTER, AutoRewind.DEFAULT_LONG_PAUSE),
    ),
  )

  /** Going back a little when playback resumes after a pause, so the listener can pick up the thread. */
  val autoRewind: StateFlow<AutoRewind> = _autoRewind.asStateFlow()

  fun setAutoRewind(value: AutoRewind) {
    prefs.edit()
      .putBoolean(KEY_REWIND_ON, value.enabled)
      .putInt(KEY_REWIND_SHORT, value.shortSeconds)
      .putInt(KEY_REWIND_LONG, value.longSeconds)
      .putInt(KEY_REWIND_AFTER, value.longPauseMinutes)
      .apply()
    _autoRewind.value = value
  }

  private val _sleepTimer = MutableStateFlow(
    SleepTimerSettings.of(
      defaultMinutes = prefs.getInt(KEY_SLEEP_MINUTES, SleepTimerSettings.DEFAULT_MINUTES),
      resetOnScreenOn = prefs.getBoolean(KEY_SLEEP_RESET_ON, false),
      startOnScreenOff = prefs.getBoolean(KEY_SLEEP_START_OFF, false),
      fadeSeconds = prefs.getInt(KEY_SLEEP_FADE, SleepTimerSettings.DEFAULT_FADE),
    ),
  )

  /** How the sleep timer starts, how long it runs and how it ends. */
  val sleepTimer: StateFlow<SleepTimerSettings> = _sleepTimer.asStateFlow()

  fun setSleepTimer(value: SleepTimerSettings) {
    val valid = SleepTimerSettings.of(value.defaultMinutes, value.resetOnScreenOn, value.startOnScreenOff, value.fadeSeconds)
    prefs.edit()
      .putInt(KEY_SLEEP_MINUTES, valid.defaultMinutes)
      .putBoolean(KEY_SLEEP_RESET_ON, valid.resetOnScreenOn)
      .putBoolean(KEY_SLEEP_START_OFF, valid.startOnScreenOff)
      .putInt(KEY_SLEEP_FADE, valid.fadeSeconds)
      .apply()
    _sleepTimer.value = valid
  }

  private val _sound = MutableStateFlow(
    SoundSettings(speaker = loadSound(SoundOutput.SPEAKER), headphones = loadSound(SoundOutput.HEADPHONES)),
  )

  /** The equalizer and volume leveling, for the phone speaker and for headphones. */
  val sound: StateFlow<SoundSettings> = _sound.asStateFlow()

  fun setSound(output: SoundOutput, profile: SoundProfile) {
    val key = KEY_SOUND + output.name.lowercase()
    prefs.edit()
      .putString("$key.preset", profile.preset.name)
      .putString("$key.custom", SoundProfile.formatGains(profile.customGainsDb))
      .putString("$key.leveling", profile.leveling.name)
      .apply()
    _sound.value = _sound.value.with(output, profile)
  }

  private fun loadSound(output: SoundOutput): SoundProfile {
    val key = KEY_SOUND + output.name.lowercase()
    val preset = prefs.getString("$key.preset", null)
      ?.let { saved -> SoundPreset.entries.firstOrNull { it.name == saved } }
      ?: SoundPreset.OFF
    return SoundProfile(
      preset = preset,
      customGainsDb = SoundProfile.parseGains(prefs.getString("$key.custom", null)),
      leveling = prefs.getString("$key.leveling", null)
        ?.let { saved -> Leveling.entries.firstOrNull { it.name == saved } }
        ?: Leveling.OFF,
    )
  }
  private val _shorts = MutableStateFlow(
    ShortsSettings(
      enabled = prefs.getBoolean(KEY_SHORTS + "enabled", false),
      source = enumOr(prefs.getString(KEY_SHORTS + "source", null), ShortsSource.ALL),
      kinds = enumOr(prefs.getString(KEY_SHORTS + "kinds", null), ShortsKinds.ALL),
      clipSeconds = prefs.getInt(KEY_SHORTS + "clipSeconds", ShortsSettings.DEFAULT_CLIP_SECONDS)
        .takeIf { it in ShortsSettings.CLIP_CHOICES } ?: ShortsSettings.DEFAULT_CLIP_SECONDS,
      avoidSpoilers = prefs.getBoolean(KEY_SHORTS + "avoidSpoilers", true),
      autoAdvance = prefs.getBoolean(KEY_SHORTS + "autoAdvance", true),
      whoosh = prefs.getBoolean(KEY_SHORTS + "whoosh", false),
      learn = prefs.getBoolean(KEY_SHORTS + "learn", true),
    ),
  )

  /** How the Shorts feed is made and played. */
  val shorts: StateFlow<ShortsSettings> = _shorts.asStateFlow()

  fun setShorts(value: ShortsSettings) {
    prefs.edit()
      .putBoolean(KEY_SHORTS + "enabled", value.enabled)
      .putString(KEY_SHORTS + "source", value.source.name)
      .putString(KEY_SHORTS + "kinds", value.kinds.name)
      .putInt(KEY_SHORTS + "clipSeconds", value.clipSeconds)
      .putBoolean(KEY_SHORTS + "avoidSpoilers", value.avoidSpoilers)
      .putBoolean(KEY_SHORTS + "autoAdvance", value.autoAdvance)
      .putBoolean(KEY_SHORTS + "whoosh", value.whoosh)
      .putBoolean(KEY_SHORTS + "learn", value.learn)
      .apply()
    _shorts.value = value
  }

  private inline fun <reified T : Enum<T>> enumOr(saved: String?, default: T): T =
    enumValues<T>().firstOrNull { it.name == saved } ?: default

  private val _updateConnections = MutableStateFlow(
    prefs.getInt(KEY_UPDATE_CONNECTIONS, UpdateConnections.DEFAULT).let { saved ->
      saved.takeIf { it in UpdateConnections.CHOICES } ?: UpdateConnections.DEFAULT
    },
  )

  /** How many connections an app update downloads over at once. */
  val updateConnections: StateFlow<Int> = _updateConnections.asStateFlow()

  fun setUpdateConnections(value: Int) {
    prefs.edit().putInt(KEY_UPDATE_CONNECTIONS, value).apply()
    _updateConnections.value = value
  }

  /** The latest version the update screen was opened for automatically, so it opens only once. */
  var updatePromptedVersion: String?
    get() = prefs.getString(KEY_UPDATE_PROMPTED, null)
    set(value) = prefs.edit().putString(KEY_UPDATE_PROMPTED, value).apply()

  /** The version being installed by the updater, until the new version starts. */
  var pendingUpdateVersion: String?
    get() = prefs.getString(KEY_UPDATE_PENDING, null)
    // Written synchronously: the installer may kill the process right after.
    set(value) {
      prefs.edit().putString(KEY_UPDATE_PENDING, value).commit()
    }

  fun setWifiOnly(value: Boolean) {
    prefs.edit().putBoolean(KEY_WIFI_ONLY, value).apply()
    _wifiOnly.value = value
  }

  fun setPlaybackSpeed(value: Float) {
    prefs.edit().putFloat(KEY_SPEED, value).apply()
    _playbackSpeed.value = value
  }

  fun setSkipIntervals(value: SkipIntervals) {
    val valid = SkipIntervals.of(value.backSeconds, value.forwardSeconds)
    prefs.edit()
      .putInt(KEY_SKIP_BACK, valid.backSeconds)
      .putInt(KEY_SKIP_FORWARD, valid.forwardSeconds)
      .apply()
    _skipIntervals.value = valid
  }

  private companion object {
    const val KEY_WIFI_ONLY = "downloads.wifiOnly"
    const val KEY_SPEED = "player.speed"
    const val KEY_SKIP_BACK = "player.skip.backSeconds"
    const val KEY_SKIP_FORWARD = "player.skip.forwardSeconds"
    const val KEY_UPDATE_PROMPTED = "updates.promptedVersion"
    const val KEY_UPDATE_PENDING = "updates.pendingVersion"
    const val KEY_UPDATE_CONNECTIONS = "updates.connections"
    const val KEY_FAST = "downloads.fast."
    const val KEY_REWIND_ON = "player.rewind.enabled"
    const val KEY_REWIND_SHORT = "player.rewind.shortSeconds"
    const val KEY_REWIND_LONG = "player.rewind.longSeconds"
    const val KEY_REWIND_AFTER = "player.rewind.longPauseMinutes"
    const val KEY_SOUND = "player.sound."
    const val KEY_SLEEP_MINUTES = "player.sleep.defaultMinutes"
    const val KEY_SLEEP_RESET_ON = "player.sleep.resetOnScreenOn"
    const val KEY_SLEEP_START_OFF = "player.sleep.startOnScreenOff"
    const val KEY_SLEEP_FADE = "player.sleep.fadeSeconds"
    const val KEY_SHORTS = "shorts."
  }
}

/** The choices for [Settings.updateConnections]. */
object UpdateConnections {
  const val DEFAULT = 6
  val CHOICES = listOf(1, 2, 4, 6, 8)
}

/**
 * Auto-rewind: on resuming after a pause, go back [shortSeconds], or [longSeconds] when the pause
 * lasted [longPauseMinutes] or more.
 */
data class AutoRewind(
  val enabled: Boolean = false,
  val shortSeconds: Int = DEFAULT_SHORT,
  val longSeconds: Int = DEFAULT_LONG,
  val longPauseMinutes: Int = DEFAULT_LONG_PAUSE,
) {
  /** How far to go back after a pause of [pausedMs], in milliseconds; 0 when off. */
  fun rewindMs(pausedMs: Long): Long = when {
    !enabled || pausedMs < MIN_PAUSE_MS -> 0
    pausedMs >= longPauseMinutes * 60_000L -> longSeconds * 1_000L
    else -> shortSeconds * 1_000L
  }

  companion object {
    const val DEFAULT_SHORT = 5
    const val DEFAULT_LONG = 30
    const val DEFAULT_LONG_PAUSE = 30

    /** Pauses shorter than this (a quick double tap) don't rewind. */
    const val MIN_PAUSE_MS = 1_000L

    val SHORT_CHOICES = listOf(2, 3, 5, 10, 15, 20, 30)
    val LONG_CHOICES = listOf(10, 15, 20, 30, 45, 60, 90, 120)
    val LONG_PAUSE_CHOICES = listOf(5, 10, 15, 30, 60, 120, 240, 480)
  }
}

/**
 * How far the player's back and forward buttons skip. The choices match the numbers on the
 * player's icons, so what a button shows and what it does always agree.
 */
data class SkipIntervals(
  val backSeconds: Int = DEFAULT_BACK,
  val forwardSeconds: Int = DEFAULT_FORWARD,
) {
  val backMs: Long get() = backSeconds * 1_000L
  val forwardMs: Long get() = forwardSeconds * 1_000L

  companion object {
    const val DEFAULT_BACK = 10
    const val DEFAULT_FORWARD = 30

    val BACK_CHOICES = listOf(5, 10, 15, 30)
    val FORWARD_CHOICES = listOf(5, 10, 15, 30)

    /** The saved choice, or the default when it isn't one the player offers. */
    fun of(backSeconds: Int, forwardSeconds: Int) = SkipIntervals(
      backSeconds = backSeconds.takeIf { it in BACK_CHOICES } ?: DEFAULT_BACK,
      forwardSeconds = forwardSeconds.takeIf { it in FORWARD_CHOICES } ?: DEFAULT_FORWARD,
    )
  }
}

/**
 * The sleep timer: how long it runs when turned on from the player ([defaultMinutes]), whether
 * waking the screen starts it over ([resetOnScreenOn]), whether the screen going off starts it
 * ([startOnScreenOff]), and how long the volume fades before playback pauses ([fadeSeconds], 0 for
 * no fade).
 */
data class SleepTimerSettings(
  val defaultMinutes: Int = DEFAULT_MINUTES,
  val resetOnScreenOn: Boolean = false,
  val startOnScreenOff: Boolean = false,
  val fadeSeconds: Int = DEFAULT_FADE,
) {
  companion object {
    const val DEFAULT_MINUTES = 30
    const val DEFAULT_FADE = 30

    val MINUTE_CHOICES = listOf(5, 10, 15, 20, 30, 45, 60, 90, 120)
    val FADE_CHOICES = listOf(0, 10, 30, 60)

    /** The saved choices, with the default for any the app doesn't offer. */
    fun of(defaultMinutes: Int, resetOnScreenOn: Boolean, startOnScreenOff: Boolean, fadeSeconds: Int) = SleepTimerSettings(
      defaultMinutes = defaultMinutes.takeIf { it in MINUTE_CHOICES } ?: DEFAULT_MINUTES,
      resetOnScreenOn = resetOnScreenOn,
      startOnScreenOff = startOnScreenOff,
      fadeSeconds = fadeSeconds.takeIf { it in FADE_CHOICES } ?: DEFAULT_FADE,
    )
  }
}
