package app.audioflix.player

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import app.audioflix.MainActivity
import app.audioflix.cast.CastRoute
import app.audioflix.cast.RemoteFile
import app.audioflix.cast.RemotePlayer
import app.audioflix.container
import app.audioflix.data.Leveling
import app.audioflix.shorts.ShortsWhoosh
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Background playback with a media notification. It also owns listening progress: positions are
 * written to the library while playing, on pause and on track changes, so progress is kept even
 * when the UI is gone.
 *
 * While casting, a [RemotePlayer] takes over the list and the session; [player] is whichever of
 * the two is in charge.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
  private var session: MediaSession? = null
  private lateinit var phonePlayer: ExoPlayer
  private lateinit var player: Player
  private val scope = MainScope()
  private var saveLoop: Job? = null
  private val writeLock = Mutex()
  private val sound = SoundProcessor()

  /** A short is playing: it fades in and out, and is leveled. */
  private val playingShort = MutableStateFlow(false)
  private var fader: Job? = null
  private val whoosh by lazy { ShortsWhoosh(this, scope) }

  /** The sleep timer's countdown, while it runs, and how loud its fade-out lets playback be. */
  private var sleepCountdown: Job? = null
  private var sleepLevel = 1f

  /** Where the current track was last seen, so it can be saved after the player moved on. */
  private var lastMediaId: String? = null
  private var lastPositionMs = 0L
  private var lastDurationMs = 0L

  /**
   * When playback last paused (by the listener, a call, headphones coming out), on the
   * [SystemClock.elapsedRealtime] clock; null while playing, and after any seek or track change,
   * which are deliberate moves that auto-rewind shouldn't undo.
   */
  private var pausedAt: Long? = null

  override fun onCreate() {
    super.onCreate()
    applySoundSettings()
    phonePlayer = ExoPlayer.Builder(this, renderersFactory())
      .setMediaSourceFactory(DefaultMediaSourceFactory(container.mediaSources))
      .setAudioAttributes(
        AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
        /* handleAudioFocus = */ true,
      )
      .setHandleAudioBecomingNoisy(true)
      .setWakeMode(C.WAKE_MODE_LOCAL)
      .setSeekBackIncrementMs(container.settings.skipIntervals.value.backMs)
      .setSeekForwardIncrementMs(container.settings.skipIntervals.value.forwardMs)
      .build()
    player = phonePlayer
    player.addListener(progressListener)
    // Skip buttons follow the setting, here and on the lock screen and headset controls.
    scope.launch {
      container.settings.skipIntervals.collect { skip ->
        phonePlayer.setSeekBackIncrementMs(skip.backMs)
        phonePlayer.setSeekForwardIncrementMs(skip.forwardMs)
        (player as? RemotePlayer)?.setSkipIntervals(skip.backMs, skip.forwardMs)
      }
    }
    scope.launch { container.settings.shorts.collect { updatePauseAtEnd() } }
    watchSleepTimer()
    scope.launch {
      container.settings.shorts.map { it.enabled && it.whoosh }.distinctUntilChanged().collect { if (it) whoosh.prepare() }
    }

    val openApp = PendingIntent.getActivity(
      this,
      0,
      Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    session = MediaSession.Builder(this, player)
      .setSessionActivity(openApp)
      .setCallback(sessionCallback)
      .build()

    scope.launch { container.cast.route.collect(::follow) }

    saveLoop = scope.launch {
      var ticks = 0
      while (isActive) {
        delay(1_000)
        snapshot()
        if (player.isPlaying && ++ticks % SAVE_EVERY_SECONDS == 0) save()
      }
    }
  }

  override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

  /** Hands playback over to a cast device, or back to the phone, where it was. */
  private fun follow(route: CastRoute) {
    val from = player
    val output = route.output
    if (output == null && from === phonePlayer) return
    snapshot()
    save()
    val items = List(from.mediaItemCount, from::getMediaItemAt)
    val index = from.currentMediaItemIndex
    val position = from.currentPosition
    val duration = from.duration
    val ongoing = from.playbackState == Player.STATE_READY || from.playbackState == Player.STATE_BUFFERING
    val playing = ongoing && from.playWhenReady && route.carryOn
    val speed = from.playbackParameters
    from.removeListener(progressListener)

    val to: Player = if (output == null) {
      phonePlayer
    } else {
      val skip = container.settings.skipIntervals.value
      RemotePlayer(output, ::describe).apply { setSkipIntervals(skip.backMs, skip.forwardMs) }
    }
    to.playWhenReady = false
    to.playbackParameters = speed
    if (items.isNotEmpty()) {
      to.setMediaItems(items, index, position)
      (to as? RemotePlayer)?.setKnownDuration(duration)
      to.prepare()
    }
    player = to
    pausedAt = null
    updatePauseAtEnd()
    session?.player = to
    to.addListener(progressListener)
    if (from === phonePlayer) {
      phonePlayer.stop()
      phonePlayer.clearMediaItems()
    } else {
      from.release()
    }
    to.playWhenReady = playing
    fadeShort()
  }

  /** What a cast device is told, and shows on its screen. */
  private fun describe(item: MediaItem): RemoteFile {
    val meta = item.mediaMetadata
    val title = meta.albumTitle?.toString().orEmpty()
    // The device plays on from one chapter to the next in the same file, so naming one would
    // soon be wrong.
    val track = meta.title?.toString().orEmpty().takeIf { item.clippingConfiguration == MediaItem.ClippingConfiguration.UNSET }
    return RemoteFile(
      uri = item.localConfiguration?.uri?.toString().orEmpty(),
      title = track?.ifEmpty { null } ?: title,
      subtitle = title.takeIf { track != null && it != track }.orEmpty(),
    )
  }

  /**
   * Runs the sleep timer: counts it down while it's on, pauses at the end of the episode when
   * that's what was chosen, and passes on the screen turning on and off.
   */
  private fun watchSleepTimer() {
    val timer = container.sleepTimer
    scope.launch {
      timer.state.map { it is SleepTimerState.Counting }.distinctUntilChanged().collect { counting ->
        sleepCountdown?.cancel()
        if (counting) sleepCountdown = scope.launch { countDownSleepTimer() } else setSleepLevel(1f)
      }
    }
    scope.launch {
      timer.state.map { it == SleepTimerState.EndOfTrack }.distinctUntilChanged().collect { updatePauseAtEnd() }
    }
    ContextCompat.registerReceiver(
      this,
      screenReceiver,
      IntentFilter().apply {
        addAction(Intent.ACTION_SCREEN_ON)
        addAction(Intent.ACTION_SCREEN_OFF)
      },
      ContextCompat.RECEIVER_NOT_EXPORTED,
    )
  }

  /** Feeds the sleep timer the time that passes while audio plays, fades by it, and pauses when it runs out. */
  private suspend fun countDownSleepTimer() {
    val timer = container.sleepTimer
    var last = SystemClock.elapsedRealtime()
    while (scope.isActive) {
      delay(SLEEP_TICK_MS)
      val now = SystemClock.elapsedRealtime()
      val expired = timer.tick(now - last, player.isPlaying)
      last = now
      if (expired) {
        player.pause()
        setSleepLevel(1f)
        return
      }
      setSleepLevel(timer.volume(container.settings.sleepTimer.value.fadeSeconds))
    }
  }

  private val screenReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      val settings = container.settings.sleepTimer.value
      when (intent.action) {
        Intent.ACTION_SCREEN_ON -> container.sleepTimer.onScreenOn(settings)
        Intent.ACTION_SCREEN_OFF -> container.sleepTimer.onScreenOff(settings, player.isPlaying)
      }
    }
  }

  private fun setSleepLevel(level: Float) {
    if (level == sleepLevel) return
    sleepLevel = level
    player.volume = if (isShort()) shortVolume() * sleepLevel else sleepLevel
  }

  /**
   * The equalizer and volume leveling for the phone speaker or headphones, whichever is in use.
   * Shorts come from different titles, recorded at different levels, so they're always leveled,
   * at least gently.
   */
  private fun applySoundSettings() {
    val settings = container.settings.sound
    val output = container.audioOutput.output
    fun profile(sound: app.audioflix.data.SoundSettings, output: app.audioflix.data.SoundOutput, short: Boolean) =
      sound[output].let { if (short && it.leveling == Leveling.OFF) it.copy(leveling = Leveling.GENTLE) else it }
    sound.profile = profile(settings.value, output.value, playingShort.value)
    scope.launch { combine(settings, output, playingShort, ::profile).collect { sound.profile = it } }
  }

  /** Adds the sound settings to the audio path, ahead of the speed change. */
  private fun renderersFactory() = object : DefaultRenderersFactory(this) {
    override fun buildAudioSink(
      context: Context,
      enableFloatOutput: Boolean,
      enableAudioOutputPlaybackParams: Boolean,
    ): AudioSink = DefaultAudioSink.Builder(context)
      .setEnableFloatOutput(enableFloatOutput)
      .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
      .setAudioProcessors(arrayOf(sound))
      .build()
  }

  override fun onDestroy() {
    unregisterReceiver(screenReceiver)
    sleepCountdown?.cancel()
    snapshot()
    save()
    saveLoop?.cancel()
    whoosh.release()
    session?.release()
    session = null
    if (player !== phonePlayer) player.release()
    phonePlayer.release()
    container.cast.shutDown()
    scope.cancel()
    super.onDestroy()
  }

  private val sessionCallback = object : MediaSession.Callback {
    // Controllers can't pass playable URIs directly, so the file URI travels in request metadata.
    override fun onAddMediaItems(
      mediaSession: MediaSession,
      controller: MediaSession.ControllerInfo,
      mediaItems: MutableList<MediaItem>,
    ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(
      mediaItems.map { item ->
        item.requestMetadata.mediaUri?.let { item.buildUpon().setUri(it).build() } ?: item
      }.toMutableList(),
    )
  }

  private val progressListener = object : Player.Listener {
    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
      val previous = lastMediaId
      if (previous != null && previous != mediaItem?.mediaId) {
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
          complete(previous, isLast = false)
        } else {
          save()
        }
      }
      lastMediaId = mediaItem?.mediaId
      updatePauseAtEnd()
      val short = MediaIds.shortOf(mediaItem?.mediaId) != null
      playingShort.value = short
      if (short && player === phonePlayer && player.playWhenReady && container.settings.shorts.value.whoosh) whoosh.play()
      fadeShort()
      pausedAt = null
      lastPositionMs = player.currentPosition
      lastDurationMs = player.duration.coerceAtLeast(0)
      save()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
      fadeShort()
      if (isPlaying) {
        container.audioOutput.refresh()
        rewindAfterPause()
      } else if (player.playbackState == Player.STATE_READY) {
        // Paused, or held back by a call; buffering and the end of the title aren't pauses.
        pausedAt = SystemClock.elapsedRealtime()
      }
      snapshot()
      save()
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
      if (playbackState == Player.STATE_ENDED) {
        lastMediaId?.let { complete(it, isLast = !player.hasNextMediaItem()) }
        // The title ended: an "end of episode" timer has nothing left to wait for.
        container.sleepTimer.onTrackEndPause()
      }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
      if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
        container.sleepTimer.onTrackEndPause()
      }
    }

    override fun onPositionDiscontinuity(
      oldPosition: Player.PositionInfo,
      newPosition: Player.PositionInfo,
      reason: Int,
    ) {
      if (reason == Player.DISCONTINUITY_REASON_SEEK) {
        fadeShort()
        pausedAt = null
        snapshot()
        save()
      }
    }
  }

  /**
   * A short fades in over its first moments and out over its last, by the player's volume, which
   * is otherwise left at full.
   */
  private fun fadeShort() {
    if (!isShort()) {
      fader?.cancel()
      fader = null
      player.volume = sleepLevel
      return
    }
    player.volume = shortVolume() * sleepLevel
    if (fader?.isActive == true || !player.isPlaying) return
    fader = scope.launch {
      while (isActive && player.isPlaying && isShort()) {
        player.volume = shortVolume() * sleepLevel
        delay(FADE_STEP_MS)
      }
      if (!isShort()) player.volume = sleepLevel
    }
  }

  private fun isShort() = MediaIds.shortOf(player.currentMediaItem?.mediaId) != null

  private fun shortVolume(): Float {
    val position = player.currentPosition
    val length = player.duration
    var level = (position.toFloat() / FADE_IN_MS).coerceIn(0f, 1f)
    if (length > 0) level = minOf(level, ((length - position).toFloat() / FADE_OUT_MS).coerceIn(0f, 1f))
    return level * level
  }

  /**
   * Playback pauses at the end of the episode or chapter when the sleep timer is set to, and at the
   * end of each short unless the next should play by itself.
   */
  private fun updatePauseAtEnd() {
    val pause = container.sleepTimer.state.value == SleepTimerState.EndOfTrack ||
      (isShort() && !container.settings.shorts.value.autoAdvance)
    phonePlayer.pauseAtEndOfMediaItems = pause
    (player as? RemotePlayer)?.pauseAtEnd = pause
  }

  /** Goes back a little on resuming, per the auto-rewind setting, never past the track's start. */
  private fun rewindAfterPause() {
    val since = pausedAt ?: return
    pausedAt = null
    val back = container.settings.autoRewind.value.rewindMs(SystemClock.elapsedRealtime() - since)
    if (back <= 0) return
    val position = player.currentPosition
    if (position <= 0) return
    player.seekTo((position - back).coerceAtLeast(0))
  }

  private fun snapshot() {
    val current = player.currentMediaItem ?: return
    if (current.mediaId != lastMediaId) return
    lastPositionMs = player.currentPosition
    player.duration.takeIf { it > 0 }?.let { lastDurationMs = it }
  }

  private fun save() {
    val (key, index) = MediaIds.parse(lastMediaId) ?: return
    val position = lastPositionMs
    val duration = lastDurationMs
    write { container.library.savePosition(key, index, position, duration) }
  }

  private fun complete(mediaId: String, isLast: Boolean) {
    val (key, index) = MediaIds.parse(mediaId) ?: return
    write { container.library.completeTrack(key, index, isLast) }
  }

  // Writes run on the app scope so they outlive the service, and in call order so a late position
  // save can't undo a completion.
  private fun write(block: suspend () -> Unit) {
    container.appScope.launch(start = CoroutineStart.UNDISPATCHED) { writeLock.withLock { block() } }
  }

  companion object {
    private const val SAVE_EVERY_SECONDS = 5
    private const val FADE_IN_MS = 400f
    private const val FADE_OUT_MS = 1_500f
    private const val FADE_STEP_MS = 25L
    private const val SLEEP_TICK_MS = 250L
  }
}

/**
 * Media ids are "<library key>#<track index>". A title's preview is "preview|<library key>" and a
 * short is "short|<short id>": they aren't tracks, so no listening progress is kept for them.
 */
object MediaIds {
  private const val PREVIEW = "preview|"
  private const val SHORT = "short|"

  fun of(itemKey: String, index: Int) = "$itemKey#$index"

  fun preview(itemKey: String) = PREVIEW + itemKey

  /** The title whose preview [mediaId] is, or null when it isn't a preview. */
  fun previewOf(mediaId: String?): String? = mediaId?.takeIf { it.startsWith(PREVIEW) }?.removePrefix(PREVIEW)

  fun short(id: String) = SHORT + id

  /** The id of the short [mediaId] is, or null when it isn't a short. */
  fun shortOf(mediaId: String?): String? = mediaId?.takeIf { it.startsWith(SHORT) }?.removePrefix(SHORT)

  fun parse(mediaId: String?): Pair<String, Int>? {
    if (mediaId == null || mediaId.startsWith(PREVIEW) || mediaId.startsWith(SHORT)) return null
    val hash = mediaId.lastIndexOf('#')
    if (hash <= 0) return null
    val index = mediaId.substring(hash + 1).toIntOrNull() ?: return null
    return mediaId.substring(0, hash) to index
  }
}
