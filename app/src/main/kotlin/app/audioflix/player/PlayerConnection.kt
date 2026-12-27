package app.audioflix.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.audioflix.data.LibraryRepository
import app.audioflix.data.Settings
import app.audioflix.data.Track
import app.audioflix.provider.CatalogProvider
import app.audioflix.download.MediaInstaller
import app.audioflix.provider.ProviderRegistry
import app.audioflix.shorts.ShortClip
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class PlayerUiState(
  val itemKey: String? = null,
  val itemTitle: String = "",
  val trackTitle: String = "",
  val trackIndex: Int = 0,
  val trackCount: Int = 0,
  val isPlaying: Boolean = false,
  val isBuffering: Boolean = false,
  val positionMs: Long = 0,
  val durationMs: Long = 0,
  val speed: Float = 1f,
  /** Why playback stopped, when it failed (e.g. a stream that couldn't be loaded). */
  val error: String? = null,
  /** The file a chapter belongs to, when the title has several files with chapters. */
  val partTitle: String = "",
  /** What a track is called: "chapter", "episode" or "track". */
  val trackNoun: String = "episode",
  /** The title whose preview is playing, when it's a preview rather than the title itself. */
  val previewOf: String? = null,
  /** The short playing, when it's Shorts; [trackIndex] is then its place in the feed. */
  val shortId: String? = null,
) {
  val hasMedia: Boolean get() = itemKey != null || previewOf != null || shortId != null
}

/** The app's handle on [PlaybackService]: loads library items and exposes playback state. */
class PlayerConnection(
  private val context: Context,
  private val library: LibraryRepository,
  private val providers: ProviderRegistry,
  private val settings: Settings,
  private val scope: CoroutineScope,
) {
  private val _state = MutableStateFlow(PlayerUiState(speed = settings.playbackSpeed.value))
  val state: StateFlow<PlayerUiState> = _state.asStateFlow()

  private var controller: MediaController? = null
  private val connectLock = Mutex()

  /** Connects to the service (starting it if needed) so state is available, e.g. for the mini player. */
  fun connect() {
    scope.launch(Dispatchers.Main) { controller() }
  }

  /**
   * Plays [itemKey] from where the user left off, or from [trackIndex] (at that track's saved
   * position) when given.
   */
  fun play(itemKey: String, trackIndex: Int? = null, atMs: Long? = null) {
    scope.launch { playNow(itemKey, trackIndex, atMs) }
  }

  /**
   * Like [play], returning once playback has started; false when there was nothing to play.
   * [atMs] starts at that point of the track instead of where the user left off.
   */
  suspend fun playNow(itemKey: String, trackIndex: Int? = null, atMs: Long? = null): Boolean = withContext(Dispatchers.Main) {
    var entry = library.get(itemKey) ?: return@withContext false
    if (trackIndex == null && entry.item.finished) {
      // Listening again from the start.
      library.setFinished(itemKey, false)
      entry = library.get(itemKey) ?: return@withContext false
    }
    val tracks = entry.sortedTracks
    if (tracks.isEmpty()) return@withContext false
    val index = (trackIndex ?: entry.item.currentTrackIndex).coerceIn(tracks.indices)
    val track = tracks[index]
    var startMs = when {
      atMs != null -> atMs
      track.completed -> 0L
      track.durationMs > 0 && track.positionMs >= track.durationMs - 2_000 -> 0L
      else -> track.positionMs
    }
    val c = controller()
    // Resuming a title paused earlier (perhaps before the app was closed): auto-rewind goes back
    // a little, by how long ago it was last played. Not when switching tracks mid-play.
    val resuming = atMs == null && startMs > 0 && !c.isPlaying && (trackIndex == null || trackIndex == entry.item.currentTrackIndex)
    val pausedMs = entry.item.lastPlayedAt?.let { System.currentTimeMillis() - it } ?: 0L
    if (resuming) startMs = (startMs - settings.autoRewind.value.rewindMs(pausedMs)).coerceAtLeast(0)

    if (_state.value.itemKey == itemKey && c.mediaItemCount == tracks.size) {
      c.seekTo(index, startMs)
    } else {
      val dir = File(entry.item.localDir)
      val provider = providers[entry.item.providerId]
      val noun = entry.trackNoun
      val severalFiles = entry.hasSeveralFiles
      val items = tracks.map { t ->
        val uri = trackUri(dir, provider, t) ?: File(dir, t.relativePath).toUri()
        MediaItem.Builder()
          .setMediaId(MediaIds.of(itemKey, t.index))
          .setUri(uri)
          .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
          .apply {
            // A chapter plays as a slice of its file; positions are then relative to the chapter.
            if (t.isChapter) {
              setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                  .setStartPositionMs(t.startMs)
                  .setEndPositionMs(t.endMs ?: C.TIME_END_OF_SOURCE)
                  .build(),
              )
            }
          }
          .setMediaMetadata(
            MediaMetadata.Builder()
              .setTitle(if (tracks.size == 1) entry.item.title else t.title)
              .setArtist(entry.item.title)
              .setAlbumTitle(entry.item.title)
              .setTrackNumber(t.index + 1)
              .setTotalTrackCount(tracks.size)
              .setSubtitle(if (severalFiles && t.isChapter) MediaInstaller.trackTitle(t.relativePath) else null)
              .setExtras(Bundle().apply { putString(EXTRA_TRACK_NOUN, noun) })
              .build(),
          )
          .build()
      }
      c.setMediaItems(items, index, startMs)
      c.prepare()
    }
    c.setPlaybackSpeed(settings.playbackSpeed.value)
    c.play()
    true
  }

  /** Plays [file], the preview of [itemKey] (called [title]), at normal speed and without keeping progress. */
  fun playPreview(itemKey: String, title: String, file: File) {
    scope.launch(Dispatchers.Main) {
      val c = controller()
      val uri = file.toUri()
      val label = "Preview of $title"
      c.setMediaItem(
        MediaItem.Builder()
          .setMediaId(MediaIds.preview(itemKey))
          .setUri(uri)
          .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
          .setMediaMetadata(
            MediaMetadata.Builder().setTitle(label).setAlbumTitle(label).setArtist(title).build(),
          )
          .build(),
      )
      c.prepare()
      c.setPlaybackSpeed(1f)
      c.play()
    }
  }

  /**
   * Plays the Shorts feed from short [index]. When the player already holds this feed, it only
   * moves to that short; otherwise it loads the feed.
   */
  fun playShorts(shorts: List<ShortClip>, index: Int) {
    scope.launch(Dispatchers.Main) {
      val c = controller()
      val holdsFeed = MediaIds.shortOf(c.currentMediaItem?.mediaId) != null &&
        c.mediaItemCount <= shorts.size &&
        (0 until c.mediaItemCount).all { c.getMediaItemAt(it).mediaId == MediaIds.short(shorts[it].id) }
      if (holdsFeed) {
        if (c.mediaItemCount < shorts.size) c.addMediaItems(shorts.drop(c.mediaItemCount).map(::shortItem))
        if (c.currentMediaItemIndex != index) c.seekToDefaultPosition(index)
      } else {
        c.setMediaItems(shorts.map(::shortItem), index, 0)
      }
      if (c.playbackState == Player.STATE_IDLE || c.playerError != null) c.prepare()
      c.setPlaybackSpeed(1f)
      c.play()
    }
  }

  /** Adds new shorts to the end of the feed, when the player is playing it. */
  fun addShorts(shorts: List<ShortClip>) = withController { c ->
    if (MediaIds.shortOf(c.currentMediaItem?.mediaId) == null) return@withController
    if (c.mediaItemCount < shorts.size) c.addMediaItems(shorts.drop(c.mediaItemCount).map(::shortItem))
  }

  /** Removes the shorts after [index] from the feed, when the player is playing it. */
  fun dropShortsAfter(index: Int) = withController { c ->
    if (MediaIds.shortOf(c.currentMediaItem?.mediaId) == null) return@withController
    if (c.mediaItemCount > index + 1) c.removeMediaItems(index + 1, c.mediaItemCount)
  }

  /** A short plays as a slice of its title's file. */
  private fun shortItem(short: ShortClip): MediaItem {
    val uri = short.source.toUri()
    return MediaItem.Builder()
      .setMediaId(MediaIds.short(short.id))
      .setUri(uri)
      .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
      .setClippingConfiguration(
        MediaItem.ClippingConfiguration.Builder()
          .setStartPositionMs(short.sourceStartMs)
          .setEndPositionMs(short.sourceStartMs + short.lengthMs)
          .build(),
      )
      .setMediaMetadata(
        MediaMetadata.Builder()
          .setTitle(short.title)
          .setAlbumTitle("Shorts")
          .setArtist(short.title)
          .setSubtitle(short.fromText)
          .setExtras(Bundle().apply { putString(EXTRA_TRACK_NOUN, "short") })
          .build(),
      )
      .build()
  }

  fun togglePlayPause() = withController { if (it.isPlaying) it.pause() else it.play() }

  fun seekTo(positionMs: Long) = withController { it.seekTo(positionMs) }

  fun seekBack() = withController { it.seekBack() }

  fun seekForward() = withController { it.seekForward() }

  fun next() = withController { if (it.hasNextMediaItem()) it.seekToNextMediaItem() }

  fun previous() = withController {
    // Like most players: restart the track unless we're right at its beginning.
    if (it.currentPosition > 5_000 || !it.hasPreviousMediaItem()) it.seekTo(0) else it.seekToPreviousMediaItem()
  }

  fun setSpeed(speed: Float) {
    settings.setPlaybackSpeed(speed)
    withController { it.setPlaybackSpeed(speed) }
  }

  /** Stops and unloads playback if it's currently on [itemKey] (e.g. before deleting it). */
  fun stopIfPlaying(itemKey: String) = withController {
    if (_state.value.itemKey == itemKey) {
      it.stop()
      it.clearMediaItems()
    }
  }

  private fun withController(block: (MediaController) -> Unit) {
    scope.launch(Dispatchers.Main) { block(controller()) }
  }

  private suspend fun controller(): MediaController = connectLock.withLock {
    controller?.let { return it }
    val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
    val c = MediaController.Builder(context, token).buildAsync().await()
    c.addListener(object : Player.Listener {
      override fun onEvents(player: Player, events: Player.Events) = refresh(player)
    })
    controller = c
    refresh(c)
    scope.launch(Dispatchers.Main) {
      while (true) {
        delay(500)
        if (c.isPlaying) refresh(c)
      }
    }
    c
  }

  private fun refresh(p: Player) {
    val ids = MediaIds.parse(p.currentMediaItem?.mediaId)
    val meta = p.mediaMetadata
    _state.value = PlayerUiState(
      itemKey = ids?.first,
      itemTitle = meta.albumTitle?.toString().orEmpty(),
      trackTitle = meta.title?.toString().orEmpty(),
      trackIndex = p.currentMediaItemIndex,
      trackCount = p.mediaItemCount,
      isPlaying = p.isPlaying,
      isBuffering = p.playbackState == Player.STATE_BUFFERING,
      positionMs = p.currentPosition.coerceAtLeast(0),
      durationMs = p.duration.coerceAtLeast(0),
      speed = p.playbackParameters.speed,
      error = p.playerError?.let(::describe),
      partTitle = meta.subtitle?.toString().orEmpty(),
      trackNoun = meta.extras?.getString(EXTRA_TRACK_NOUN) ?: "episode",
      previewOf = MediaIds.previewOf(p.currentMediaItem?.mediaId),
      shortId = MediaIds.shortOf(p.currentMediaItem?.mediaId),
    )
  }

  private fun describe(error: PlaybackException): String = when (error.errorCode) {
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    -> "Couldn't connect. Check your internet connection and press play to try again."
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
    PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    -> "Couldn't play this file. If it streams from Google Drive, Drive may be limiting it for now, " +
      "or it is no longer shared. Try again later, or download it."
    // Already worded, by the cast code.
    PlaybackException.ERROR_CODE_REMOTE_ERROR -> error.message ?: "The TV or speaker couldn't play this file."
    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "The audio file is missing from the phone. Try downloading it again."
    else -> "Couldn't play this file (${error.errorCodeName})."
  }
}

private const val EXTRA_TRACK_NOUN = "audioflix.trackNoun"

/**
 * Where [track] plays from: downloaded files from the phone ([dir] is the title's folder), the rest
 * streamed from [provider]. Null when it's neither on the phone nor streamable.
 */
fun trackUri(dir: File, provider: CatalogProvider, track: Track): Uri? =
  File(dir, track.relativePath).takeIf { it.exists() }?.toUri()
    ?: track.remoteFileId?.let { provider.streamUrl(it) }?.toUri()
