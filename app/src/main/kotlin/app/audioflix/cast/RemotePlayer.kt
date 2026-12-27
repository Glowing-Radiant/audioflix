package app.audioflix.cast

import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlin.math.roundToInt

/**
 * The player while casting. It holds the list, like the phone's own player does, and sends the
 * device one file at a time. So progress, chapters, the sleep timer, headset and lock screen
 * buttons work the same as on the phone.
 */
@OptIn(UnstableApi::class)
class RemotePlayer(
  private val output: RemoteOutput,
  private val describe: (MediaItem) -> RemoteFile,
) : SimpleBasePlayer(Looper.getMainLooper()), RemoteOutput.Listener {

  private class Entry(val item: MediaItem) {
    val part = item.clippingConfiguration.let { clip ->
      FilePart(
        uri = item.localConfiguration?.uri?.toString().orEmpty(),
        startMs = clip.startPositionMs,
        endMs = clip.endPositionMs.takeIf { it != C.TIME_END_OF_SOURCE },
      )
    }

    private var data: MediaItemData? = null

    fun data(fileDurationMs: Long): MediaItemData {
      val durationUs = part.durationMs(fileDurationMs)?.let { it * 1000 } ?: C.TIME_UNSET
      return data?.takeIf { it.durationUs == durationUs }
        ?: MediaItemData.Builder(/* uid = */ this).setMediaItem(item).setIsSeekable(true).setDurationUs(durationUs).build()
          .also { data = it }
    }
  }

  private var entries: List<Entry> = emptyList()
  private var index = 0
  private var playWhenReady = false
  private var playWhenReadyReason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
  private var prepared = false
  private var error: PlaybackException? = null
  private var speed = 1f
  private var volume: Float? = null

  /** Where the current item is, whenever the device can't say: before it starts, and after it stops. */
  private var restingMs = 0L

  /** The last item has played to its end. */
  private var ended = false

  /** Paused at the end of the current item, by [pauseAtEnd]; playing on goes to the next. */
  private var held = false

  /** The current item, if the device has its file. */
  private var loaded: Entry? = null
  /** The device has been told to pause. */
  private var paused = false
  /** The device has played some of the file since it was sent. */
  private var heard = false
  private var buffering = false

  /** Where in the file the device last started, to tell a file that won't play from a hiccup. */
  private var startedAtMs = 0L

  /** How long files are, once known. */
  private val fileDurations = HashMap<String, Long>()

  /** Set for the next state only: the list moved on by itself. */
  private var movedOn = false

  /** Pause at the end of each item instead of going on to the next. */
  var pauseAtEnd = false

  private var seekBackMs = C.DEFAULT_SEEK_BACK_INCREMENT_MS
  private var seekForwardMs = C.DEFAULT_SEEK_FORWARD_INCREMENT_MS

  private val clock = Handler(Looper.getMainLooper())
  private val tick = object : Runnable {
    override fun run() {
      watch()
      clock.postDelayed(this, TICK_MS)
    }
  }

  init {
    output.listener = this
    clock.postDelayed(tick, TICK_MS)
  }

  fun setSkipIntervals(backMs: Long, forwardMs: Long) {
    seekBackMs = backMs
    seekForwardMs = forwardMs
    invalidateState()
  }

  /** Tells how long the current item is, as the phone's player found out, until the device does. */
  fun setKnownDuration(durationMs: Long) {
    val part = current?.part ?: return
    if (durationMs > 0 && part.endMs == null) fileDurations[part.uri] = part.startMs + durationMs
    invalidateState()
  }

  private val current: Entry? get() = entries.getOrNull(index)

  /** Whether [output] knows better than [restingMs] where the current item is. */
  private val live: Boolean get() = heard && !held && loaded != null && loaded === current

  private fun position(): Long {
    val part = current?.part ?: return 0
    if (!live) return restingMs
    val at = (output.positionMs - part.startMs).coerceAtLeast(0)
    return durationOf(part)?.let { at.coerceAtMost(it) } ?: at
  }

  private fun durationOf(part: FilePart) = part.durationMs(fileDurations[part.uri] ?: 0)

  override fun getState(): State {
    val commands = Player.Commands.Builder().addAll(
      Player.COMMAND_PLAY_PAUSE,
      Player.COMMAND_PREPARE,
      Player.COMMAND_STOP,
      Player.COMMAND_RELEASE,
      Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
      Player.COMMAND_SEEK_TO_MEDIA_ITEM,
      Player.COMMAND_SET_MEDIA_ITEM,
      Player.COMMAND_CHANGE_MEDIA_ITEMS,
      Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
      Player.COMMAND_GET_TIMELINE,
      Player.COMMAND_GET_METADATA,
      Player.COMMAND_SET_SPEED_AND_PITCH,
    )
    if (entries.isNotEmpty()) {
      commands.addAll(
        Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
        Player.COMMAND_SEEK_BACK,
        Player.COMMAND_SEEK_FORWARD,
        Player.COMMAND_SEEK_TO_PREVIOUS,
      )
    }
    commands.addIf(Player.COMMAND_SEEK_TO_NEXT, index < entries.lastIndex)
    commands.addIf(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, index < entries.lastIndex)
    commands.addIf(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, entries.isNotEmpty() && index > 0)
    val level = volume
    if (level != null) {
      // The volume keys then control the device.
      commands.addAll(
        Player.COMMAND_GET_DEVICE_VOLUME,
        Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
        Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
      )
    }
    val state = State.Builder()
      .setAvailableCommands(commands.build())
      .setPlaylist(entries.map { it.data(fileDurations[it.part.uri] ?: 0) })
      .setCurrentMediaItemIndex(if (entries.isEmpty()) C.INDEX_UNSET else index)
      .setPlayWhenReady(playWhenReady, playWhenReadyReason)
      .setPlaybackState(
        when {
          !prepared -> Player.STATE_IDLE
          entries.isEmpty() || ended -> Player.STATE_ENDED
          playWhenReady && (buffering || !heard) -> Player.STATE_BUFFERING
          else -> Player.STATE_READY
        },
      )
      .setPlayerError(error)
      .setPlaybackParameters(PlaybackParameters(speed))
      .setContentPositionMs(::position)
      .setSeekBackIncrementMs(seekBackMs)
      .setSeekForwardIncrementMs(seekForwardMs)
      .setDeviceInfo(DEVICE_INFO)
      .setDeviceVolume(((level ?: 0f) * VOLUME_STEPS).roundToInt())
    if (movedOn) state.setPositionDiscontinuity(Player.DISCONTINUITY_REASON_AUTO_TRANSITION, 0)
    movedOn = false
    return state.build()
  }

  // --- Keeping the device in line --------------------------------------------------------------

  /** Brings the device in line with the place in the list and the play/pause state. */
  private fun update() {
    val item = current
    when {
      !prepared || item == null || ended -> unload()
      !playWhenReady -> when {
        // Not going yet, so there is nothing to pause; it's loaded again on play.
        loaded !== item || !heard -> unload()
        !paused -> {
          paused = true
          output.pause()
        }
      }
      loaded !== item -> {
        loaded = item
        paused = false
        heard = false
        buffering = true
        startedAtMs = item.part.startMs + restingMs
        output.load(describe(item.item), startedAtMs, speed)
      }
      paused -> {
        paused = false
        output.play()
      }
    }
  }

  private fun unload() {
    if (loaded != null) output.stop()
    forget()
  }

  /** The device no longer has the file, or is about to get another. */
  private fun forget() {
    loaded = null
    paused = false
    heard = false
    buffering = false
  }

  /** Goes to [positionMs] in item [to]. When [playingOn], the device is getting there by itself. */
  private fun moveTo(to: Int, positionMs: Long, playingOn: Boolean = false) {
    val had = loaded
    index = to
    restingMs = positionMs
    held = false
    ended = false
    val item = current
    if (had == null || item == null) return
    if (heard && had.part.uri == item.part.uri) {
      // Another chapter of the same file, or the same item: no need to send it again.
      loaded = item
      if (!playingOn) {
        startedAtMs = item.part.startMs + positionMs
        output.seekTo(startedAtMs)
      }
    } else if (playWhenReady) {
      // Replaced by what comes next, without stopping in between.
      forget()
    } else {
      unload()
    }
  }

  /** The current item is over: on to the next, unless there is none. */
  private fun moveOn() {
    val item = current ?: return
    val next = entries.getOrNull(index + 1)
    if (next == null) {
      restingMs = durationOf(item.part) ?: position()
      held = false
      ended = true
    } else {
      movedOn = true
      moveTo(index + 1, 0, playingOn = item.part.runsInto(next.part))
    }
    update()
  }

  /** The current item has just played to its end. */
  private fun finishItem() {
    val item = current ?: return
    if (pauseAtEnd) {
      restingMs = durationOf(item.part) ?: position()
      playWhenReady = false
      playWhenReadyReason = Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
      if (index < entries.lastIndex) {
        update()
        held = true
      } else {
        moveOn()
      }
    } else {
      moveOn()
    }
    invalidateState()
  }

  /** Parts of a file end without the device knowing. */
  private fun watch() {
    if (!live || paused || !playWhenReady) return
    val end = current?.part?.endMs ?: return
    if (output.positionMs >= end) finishItem()
  }

  private fun done(): ListenableFuture<*> {
    update()
    return Futures.immediateVoidFuture()
  }

  // --- Commands --------------------------------------------------------------------------------

  override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
    restingMs = position()
    this.playWhenReady = playWhenReady
    playWhenReadyReason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
    if (playWhenReady && held) moveOn()
    return done()
  }

  override fun handlePrepare(): ListenableFuture<*> {
    prepared = true
    error = null
    return done()
  }

  override fun handleStop(): ListenableFuture<*> {
    restingMs = position()
    prepared = false
    error = null
    return done()
  }

  override fun handleRelease(): ListenableFuture<*> {
    clock.removeCallbacks(tick)
    output.listener = null
    output.release()
    return Futures.immediateVoidFuture()
  }

  override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
    if (speed != playbackParameters.speed) {
      speed = playbackParameters.speed
      if (loaded != null) output.setSpeed(speed)
    }
    return Futures.immediateVoidFuture()
  }

  override fun handleSetMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
    if (playWhenReady) forget() else unload()
    entries = mediaItems.map(::Entry)
    index = (if (startIndex == C.INDEX_UNSET) 0 else startIndex).coerceIn(0, entries.lastIndex.coerceAtLeast(0))
    restingMs = startPositionMs.orStart()
    held = false
    ended = false
    if (entries.isEmpty()) output.stop()
    return done()
  }

  override fun handleAddMediaItems(index: Int, mediaItems: MutableList<MediaItem>): ListenableFuture<*> {
    val at = index.coerceAtMost(entries.size)
    change(entries.take(at) + mediaItems.map(::Entry) + entries.drop(at), fallbackIndex = 0)
    return done()
  }

  override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
    // When the current item goes, the one after it takes its place.
    change(entries.take(fromIndex) + entries.drop(toIndex), fallbackIndex = fromIndex)
    return done()
  }

  override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int): ListenableFuture<*> {
    val rest = entries.take(fromIndex) + entries.drop(toIndex)
    change(rest.take(newIndex) + entries.subList(fromIndex, toIndex) + rest.drop(newIndex), fallbackIndex = 0)
    return done()
  }

  override fun handleReplaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: MutableList<MediaItem>): ListenableFuture<*> {
    change(entries.take(fromIndex) + mediaItems.map(::Entry) + entries.drop(toIndex), fallbackIndex = fromIndex)
    return done()
  }

  /** Stays on the current item if [next] still has it. */
  private fun change(next: List<Entry>, fallbackIndex: Int) {
    val item = current
    val kept = next.indexOfFirst { it === item }
    entries = next
    if (kept >= 0) {
      index = kept
    } else {
      unload()
      moveTo(fallbackIndex.coerceIn(0, next.lastIndex.coerceAtLeast(0)), 0)
    }
  }

  override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
    if (mediaItemIndex in entries.indices) {
      val length = durationOf(entries[mediaItemIndex].part) ?: Long.MAX_VALUE
      moveTo(mediaItemIndex, positionMs.orStart().coerceIn(0, length))
    }
    return done()
  }

  private fun Long.orStart() = if (this == C.TIME_UNSET) 0 else this

  override fun handleSetDeviceVolume(deviceVolume: Int, flags: Int): ListenableFuture<*> {
    val level = deviceVolume.coerceIn(0, VOLUME_STEPS) / VOLUME_STEPS.toFloat()
    volume = level
    output.setVolume(level)
    return Futures.immediateVoidFuture()
  }

  override fun handleIncreaseDeviceVolume(flags: Int): ListenableFuture<*> = handleSetDeviceVolume(volumeStep() + 1, flags)

  override fun handleDecreaseDeviceVolume(flags: Int): ListenableFuture<*> = handleSetDeviceVolume(volumeStep() - 1, flags)

  private fun volumeStep() = ((volume ?: 0f) * VOLUME_STEPS).roundToInt()

  // --- News from the device --------------------------------------------------------------------

  override fun onPlaying() {
    val item = loaded ?: return
    heard = true
    buffering = false
    output.durationMs.takeIf { it > 0 }?.let { fileDurations[item.part.uri] = it }
    if (paused) {
      // Someone pressed play at the device.
      paused = false
      setPlaying(true)
      if (held) moveOn()
    }
    invalidateState()
  }

  override fun onBuffering() {
    if (loaded == null || paused) return
    buffering = true
    invalidateState()
  }

  override fun onPausedRemotely() {
    // Devices may report "paused" while they get going, or because this app paused them.
    if (loaded == null || paused || !heard) return
    paused = true
    buffering = false
    setPlaying(false)
    invalidateState()
  }

  private fun setPlaying(playing: Boolean) {
    playWhenReady = playing
    playWhenReadyReason = Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE
  }

  override fun onEnded() {
    if (loaded == null) return
    restingMs = position()
    forget()
    finishItem()
  }

  override fun onFailed(message: String) {
    if (loaded == null) return
    restingMs = position()
    val played = heard && output.positionMs - startedAtMs > HICCUP_MS
    forget()
    if (played) {
      // It was going fine, so the file is good: probably the Wi-Fi, or a pause so long that the
      // device let go of the file. Carry on from there; if that fails too, it stops.
      update()
    } else {
      prepared = false
      error = PlaybackException(message, null, PlaybackException.ERROR_CODE_REMOTE_ERROR)
    }
    invalidateState()
  }

  override fun onVolume(volume: Float) {
    this.volume = volume.coerceIn(0f, 1f)
    invalidateState()
  }

  private companion object {
    const val TICK_MS = 200L
    const val HICCUP_MS = 5_000L
    const val VOLUME_STEPS = 20
    val DEVICE_INFO: DeviceInfo = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE)
      .setMinVolume(0)
      .setMaxVolume(VOLUME_STEPS)
      .build()
  }
}
