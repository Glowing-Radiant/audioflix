package app.audioflix.shorts

import android.content.Context
import android.net.Uri
import android.os.PowerManager
import android.os.Process
import android.util.Log
import app.audioflix.audio.AUDIO_RATE
import app.audioflix.audio.AacWriter
import app.audioflix.audio.AudioReader
import app.audioflix.audio.Edits
import app.audioflix.audio.Pcm
import app.audioflix.audio.Stereo
import app.audioflix.audio.framesOf
import app.audioflix.data.DownloadStatus
import app.audioflix.data.LibraryItemWithTracks
import app.audioflix.data.LibraryRepository
import app.audioflix.data.Settings
import app.audioflix.data.ShortsSettings
import app.audioflix.player.PlayerConnection
import app.audioflix.preview.TrailerFx
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** A short in the feed: a clip of [title], from [positionMs] into track [trackIndex]. */
data class ShortClip(
  val id: String,
  val file: File,
  val itemKey: String,
  val title: String,
  val trackIndex: Int,
  val positionMs: Long,
  val lengthMs: Long,
  /** Where it's from, said for the listener: "Episode 4, about 20 minutes in". */
  val fromText: String,
  /** The size of [file]. */
  val bytes: Long = 0,
)

/** Why there are no shorts to play. */
enum class ShortsProblem(val message: String) {
  NOTHING_DOWNLOADED("Shorts are made from titles downloaded to this phone. Download a title, then come back."),
  NOTHING_MATCHES("No downloaded titles match your Shorts settings. Change them in Shorts settings."),
  FAILED("Couldn't make a short just now. Try again."),
}

data class ShortsState(
  val shorts: List<ShortClip> = emptyList(),
  /** A short is being made. */
  val making: Boolean = false,
  val problem: ShortsProblem? = null,
  /** The furthest short played, or -1; Shorts opens on the one after it. */
  val played: Int = -1,
) {
  /** Where Shorts opens when it isn't playing: the first short not heard yet. */
  val resumeAt: Int get() = minOf(played + 1, shorts.size)

  /** The feed can grow by another short. */
  val canGrow: Boolean get() = problem == null

  /** Space the shorts take on the phone. */
  val bytes: Long get() = shorts.sumOf { it.bytes }
}

/**
 * The Shorts feed: clips of about a minute from random downloaded titles, made lazily, a couple
 * ahead of the one playing, never in bulk. It picks titles by what's been learned and what played
 * lately, finds a lively scene that starts and ends in a pause, and learns from what's skipped and
 * what's listened to the end.
 */
class ShortsEngine(
  private val context: Context,
  private val library: LibraryRepository,
  private val settings: Settings,
  private val player: PlayerConnection,
  private val client: OkHttpClient,
  private val scope: CoroutineScope,
) {
  private val dir = File(context.cacheDir, "shorts")
  private val shelf = ShortsShelf(dir)
  private val memory = ShortsMemory(File(context.filesDir, "shorts.json"))
  private val random = Random(System.nanoTime())

  private val _state = MutableStateFlow(ShortsState())
  val state: StateFlow<ShortsState> = _state.asStateFlow()

  private var maker: Job? = null

  /** At least this many shorts: [AHEAD] past the one playing, or one ready to play. */
  private var target = 0

  /** Fill the storage chosen in settings with shorts not heard yet, beyond [target]. */
  private var filling = false

  /** Shorts are made on one thread of low priority, so they don't slow the app or playback. */
  private val worker = Executors.newSingleThreadExecutor { task ->
    Thread({
      Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
      task.run()
    }, "Shorts")
  }.asCoroutineDispatcher()

  private val power = context.getSystemService(PowerManager::class.java)

  /** A place the listener swiped to before its short was made: play it once made. */
  private var playWhenMade: Int? = null

  /** A short the listener chose to continue from: not judged as skipped. */
  private var continued: String? = null

  /** The shorts kept from earlier visits are in [state]. */
  private val loaded = CompletableDeferred<Unit>()

  init {
    scope.launch(Dispatchers.Main) {
      val (shorts, played) = withContext(Dispatchers.IO) { shelf.load() }
      _state.value = _state.value.copy(shorts = shorts, played = played)
      loaded.complete(Unit)
      trim()
      // Keep the feed for the next visit whenever it changes.
      _state.map { it.shorts to it.played }.distinctUntilChanged().drop(1).collect { (shorts, played) ->
        withContext(Dispatchers.IO) { shelf.save(shorts, played) }
      }
    }
    watchListening()
    scope.launch(Dispatchers.Main) {
      // New feed settings make the shorts not yet played out of date.
      settings.shorts.map { it.feed }.distinctUntilChanged().drop(1).collect { whenLoaded(::dropUpcoming) }
    }
    scope.launch(Dispatchers.Main) {
      settings.shorts.map { it.storageMb }.distinctUntilChanged().drop(1).collect {
        trim()
        topUp()
      }
    }
    scope.launch(Dispatchers.Main) {
      // While Shorts is on, fill its storage with shorts, so opening the tab plays at once and
      // swiping rarely waits. Not right as the app starts, though: that's for the app itself.
      var first = true
      settings.shorts.map { it.enabled }.distinctUntilChanged().collect { enabled ->
        if (!enabled) return@collect
        if (first) delay(FILL_DELAY_MS)
        first = false
        topUp()
      }
    }
  }

  /** Makes sure the next shorts are ready, e.g. when Shorts opens. Doesn't start playing. */
  fun prepare() = whenLoaded {
    if (_state.value.problem != null) _state.value = _state.value.copy(problem = null)
    want(playerIndex() ?: _state.value.resumeAt)
  }

  /** Plays short [index], making it first when it isn't ready yet. */
  fun play(index: Int) {
    val shorts = _state.value.shorts
    want(index)
    if (index < shorts.size) {
      playWhenMade = null
      player.playShorts(shorts, index)
    } else {
      playWhenMade = index
    }
  }

  fun next() = play((playerIndex() ?: -1) + 1)

  fun previous() {
    val index = playerIndex() ?: return
    if (index > 0) play(index - 1)
  }

  /** Plays the whole title [short] came from, from the moment it was taken. */
  fun continueFromHere(short: ShortClip) {
    continued = short.id
    if (settings.shorts.value.learn) learn(short.itemKey, CONTINUED)
    player.play(short.itemKey, short.trackIndex, short.positionMs)
  }

  /** Forgets which titles were liked and which spots were used. */
  fun forget() {
    scope.launch(Dispatchers.IO) { memory.forget() }
  }

  private fun learn(itemKey: String, factor: Float) {
    scope.launch(Dispatchers.IO) { memory.adjust(itemKey, factor) }
  }

  /** Where the player is in the feed, or null when it isn't playing shorts. */
  private fun playerIndex(): Int? = player.state.value.let { if (it.shortId != null) it.trackIndex else null }

  /** Short [index] is about to play: make it, and [AHEAD] more past it. */
  private fun want(index: Int) {
    target = maxOf(target, index + 1 + AHEAD)
    fill()
  }

  /**
   * Makes shorts not heard yet until they fill the storage chosen in settings: at least one ready
   * for when Shorts opens. Past that, shorts are made as the listener swipes.
   */
  private fun topUp() = whenLoaded {
    if (!settings.shorts.value.enabled || _state.value.problem != null) return@whenLoaded
    target = maxOf(target, (playerIndex() ?: _state.value.played) + 2)
    filling = true
    fill()
  }

  /** Room for another short in the storage chosen, and the phone isn't saving battery. */
  private fun roomForMore(state: ShortsState): Boolean {
    val feed = settings.shorts.value
    if (!feed.enabled || power?.isPowerSaveMode == true) return false
    val average = if (state.shorts.isEmpty()) feed.clipSeconds * BIT_RATE / 8L else state.bytes / state.shorts.size
    return state.bytes + average <= feed.storageMb * ShortsSettings.MEGABYTE
  }

  /** Runs [block] on the main thread once the kept shorts are loaded. */
  private fun whenLoaded(block: () -> Unit) {
    if (loaded.isCompleted) {
      block()
    } else {
      scope.launch(Dispatchers.Main) {
        loaded.await()
        block()
      }
    }
  }

  /**
   * Keeps the shorts within the storage chosen in settings, removing those already heard, oldest
   * first. Only between visits: while shorts play, the player holds the feed as it is.
   */
  private fun trim() = whenLoaded {
    if (playerIndex() != null) return@whenLoaded
    val state = _state.value
    val limit = settings.shorts.value.storageMb * ShortsSettings.MEGABYTE
    var total = state.bytes
    var drop = 0
    while (total > limit && drop <= state.played) total -= state.shorts[drop++].bytes
    if (drop == 0) return@whenLoaded
    val gone = state.shorts.take(drop)
    _state.value = state.copy(shorts = state.shorts.drop(drop), played = state.played - drop)
    target = maxOf(0, target - drop)
    playWhenMade = playWhenMade?.minus(drop)?.takeIf { it >= 0 }
    scope.launch(Dispatchers.IO) { gone.forEach { it.file.delete() } }
  }

  /** Makes shorts one at a time until there are [target] of them, or the storage is full. */
  private fun fill() {
    if (maker?.isActive == true) return
    // State changes stay on the main thread; making a short moves to a background one.
    maker = scope.launch(Dispatchers.Main) {
      loaded.await()
      while (true) {
        val current = _state.value
        val more = current.shorts.size < target || (filling && roomForMore(current))
        if (!current.canGrow || !more) break
        _state.value = current.copy(making = true)
        val result = try {
          make()
        } catch (e: CancellationException) {
          _state.value = _state.value.copy(making = false)
          throw e
        } catch (e: Exception) {
          Result.failure(e)
        }
        val made = result.getOrNull()
        if (made == null) {
          val problem = (result.exceptionOrNull() as? NoShortsException)?.problem ?: ShortsProblem.FAILED
          // Only a problem when the short wanted next isn't there; otherwise the feed just stops
          // growing for now, and tries again when the listener moves on.
          val needed = (playerIndex() ?: _state.value.played) + 1
          _state.value = _state.value.copy(making = false, problem = problem.takeIf { _state.value.shorts.size <= needed })
          break
        }
        val shorts = _state.value.shorts + made
        _state.value = _state.value.copy(shorts = shorts, making = false)
        player.addShorts(shorts)
        if (playWhenMade == shorts.lastIndex) {
          playWhenMade = null
          player.playShorts(shorts, shorts.lastIndex)
        }
        trim()
      }
    }
  }

  /** Replaces the shorts made but not yet played, after the feed settings changed. */
  private fun dropUpcoming() {
    maker?.cancel()
    val played = maxOf(playerIndex() ?: -1, _state.value.played)
    val keep = played + 1
    val shorts = _state.value.shorts
    shorts.drop(keep).forEach { it.file.delete() }
    _state.value = ShortsState(shorts = shorts.take(keep), played = played)
    player.dropShortsAfter(keep - 1)
    playWhenMade = null
    target = keep
    if (playerIndex() != null) want(keep - 1)
    topUp()
  }

  private class NoShortsException(val problem: ShortsProblem) : Exception(problem.message)

  /** Makes one short, from a title chosen by the settings and what's been learned. */
  private suspend fun make(): Result<ShortClip> = withContext(worker) {
    val feed = settings.shorts.value
    val windowMs = feed.clipSeconds * 1000L + 2 * ShortsPlanner.SNAP_MS
    val downloaded = library.items.first().filter { it.item.status == DownloadStatus.COMPLETED }
    if (downloaded.isEmpty()) throw NoShortsException(ShortsProblem.NOTHING_DOWNLOADED)
    val entries = downloaded.associateBy { it.item.key }
    val titles = ShortsPlanner.eligible(downloaded.map(::toTitle), feed).toMutableList()
    if (titles.isEmpty()) throw NoShortsException(ShortsProblem.NOTHING_MATCHES)

    // A title that couldn't be read is a failure; one with no part left that fits the settings
    // (too short, all used, all spoilers) is a mismatch.
    var failed = false
    repeat(TITLE_TRIES) {
      val title = ShortsPlanner.chooseTitle(titles, if (feed.learn) memory.weights else emptyMap(), memory.recent, random)
        ?: return@repeat
      val entry = entries.getValue(title.key)
      val made = try {
        fromTitle(entry, withLengths(entry, title), feed, windowMs)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w(TAG, "Couldn't make a short from ${title.key}", e)
        failed = true
        null
      }
      if (made != null) return@withContext Result.success(made)
      titles.remove(title)
      if (titles.isEmpty()) {
        throw NoShortsException(if (failed) ShortsProblem.FAILED else ShortsProblem.NOTHING_MATCHES)
      }
    }
    Result.failure(NoShortsException(ShortsProblem.FAILED))
  }

  /** A short from [entry], or null when it has no part left that fits. */
  private suspend fun fromTitle(entry: LibraryItemWithTracks, title: ShortsTitle, feed: ShortsSettings, windowMs: Long): ShortClip? {
    val ranges = ShortsPlanner.ranges(title, feed, windowMs)
    if (ranges.isEmpty()) return null
    val tracks = entry.sortedTracks.associateBy { it.index }
    val folder = File(entry.item.localDir)
    val clipMs = feed.clipSeconds * 1000L

    // Listen to a few stretches and keep the best scene that isn't already a short.
    var best: Triple<Int, Long, Scene>? = null
    repeat(STRETCHES) {
      val (trackIndex, startMs) = ShortsPlanner.stretch(ranges, windowMs, random) ?: return@repeat
      if (memory.isUsed(entry.item.key, trackIndex, startMs + ShortsPlanner.SNAP_MS, clipMs)) return@repeat
      val track = tracks[trackIndex] ?: return@repeat
      val envelope = open(folder, track.relativePath).use { it.envelope(track.startMs + startMs, windowMs) }
      val scene = ShortsPlanner.scene(envelope, clipMs) ?: return@repeat
      if (scene.score > (best?.third?.score ?: Float.NEGATIVE_INFINITY)) best = Triple(trackIndex, startMs, scene)
    }
    val (trackIndex, windowStart, scene) = best ?: return null
    val track = tracks.getValue(trackIndex)
    val positionMs = windowStart + scene.offsetMs

    val decoded = open(folder, track.relativePath).use { it.decode(track.startMs + positionMs, scene.lengthMs) }
    var clip = Edits.leveled(Stereo(Pcm.resample(decoded.stereo, decoded.rate, AUDIO_RATE)), CLIP_LEVEL)
    Edits.fade(clip, inSeconds = 0.4, outSeconds = 1.5)
    if (feed.whoosh) clip = withWhoosh(clip)
    Edits.limit(clip)

    val id = UUID.randomUUID().toString()
    val file = File(dir.apply { mkdirs() }, "$id.m4a")
    AacWriter.write(clip, file, BIT_RATE)
    memory.remember(ShortsMemory.Spot(entry.item.key, trackIndex, positionMs))
    return ShortClip(
      id = id,
      file = file,
      itemKey = entry.item.key,
      title = entry.item.title,
      trackIndex = trackIndex,
      positionMs = positionMs,
      lengthMs = clip.durationMs,
      fromText = fromText(entry, trackIndex, positionMs),
      bytes = file.length(),
    )
  }

  /** [clip] coming in behind a whoosh. */
  private fun withWhoosh(clip: Stereo): Stereo {
    val lead = WHOOSH_SECONDS * 0.55
    val out = Stereo.silence(clip.frames + framesOf(lead))
    Edits.add(out, TrailerFx.whoosh(WHOOSH_SECONDS, random), 0.0, WHOOSH_LEVEL)
    Edits.add(out, clip, lead, 1f)
    return out
  }

  private fun open(folder: File, relativePath: String): AudioReader {
    val file = File(folder, relativePath)
    if (!file.isFile) throw IOException("Missing ${file.name}")
    return AudioReader.open(context, client, Uri.fromFile(file))
  }

  /** [title] with the lengths of its tracks that the library doesn't know yet, read from the files. */
  private suspend fun withLengths(entry: LibraryItemWithTracks, title: ShortsTitle): ShortsTitle {
    if (title.tracks.all { it.durationMs > 0 }) return title
    val folder = File(entry.item.localDir)
    val files = entry.sortedTracks.associateBy { it.index }
    return title.copy(
      tracks = title.tracks.map { track ->
        if (track.durationMs > 0) return@map track
        val t = files[track.index] ?: return@map track
        val fileMs = runCatching { open(folder, t.relativePath).use { it.durationMs } }.getOrDefault(-1)
        track.copy(durationMs = ((t.endMs ?: fileMs) - t.startMs).coerceAtLeast(0))
      },
    )
  }

  private fun toTitle(entry: LibraryItemWithTracks) = ShortsTitle(
    key = entry.item.key,
    kind = entry.item.kind,
    finished = entry.item.finished,
    tracks = entry.sortedTracks.map { t ->
      val length = t.endMs?.let { it - t.startMs } ?: t.durationMs
      ShortsTrack(t.index, length.coerceAtLeast(0), t.positionMs, t.completed)
    },
  )

  /**
   * Learns from listening: a short skipped in its first seconds makes its title come up less often;
   * one heard to the end, more often.
   */
  private fun watchListening() {
    var shortId: String? = null
    var furthestMs = 0L
    scope.launch(Dispatchers.Main) {
      player.state.collect { state ->
        if (state.shortId != shortId) {
          val previous = _state.value.shorts.firstOrNull { it.id == shortId }
          if (previous != null && previous.id != continued && settings.shorts.value.learn) {
            when {
              furthestMs < SKIP_MS -> learn(previous.itemKey, SKIPPED)
              furthestMs >= previous.lengthMs - END_MS -> learn(previous.itemKey, HEARD)
            }
          }
          // Leaving shorts for something else: a good moment to tidy up.
          if (shortId != null && state.shortId == null) {
            trim()
            topUp()
          }
          shortId = state.shortId
          furthestMs = 0
          if (state.shortId != null) {
            if (state.trackIndex > _state.value.played) _state.value = _state.value.copy(played = state.trackIndex)
            want(state.trackIndex)
          }
        }
        if (state.shortId != null) furthestMs = maxOf(furthestMs, state.positionMs)
      }
    }
  }

  private fun fromText(entry: LibraryItemWithTracks, trackIndex: Int, positionMs: Long): String {
    val minutes = (positionMs + 30_000) / 60_000
    val at = when {
      minutes < 1 -> "near the start"
      minutes < 60 -> "about ${plural(minutes, "minute")} in"
      minutes % 60 == 0L -> "about ${plural(minutes / 60, "hour")} in"
      else -> "about ${plural(minutes / 60, "hour")} ${plural(minutes % 60, "minute")} in"
    }
    if (entry.tracks.size <= 1) return at.replaceFirstChar(Char::uppercase)
    val noun = entry.trackNoun.replaceFirstChar(Char::uppercase)
    return "$noun ${trackIndex + 1}, $at"
  }

  private fun plural(n: Long, unit: String) = if (n == 1L) "1 $unit" else "$n ${unit}s"

  companion object {
    /** Shorts made ahead of the one playing. */
    const val AHEAD = 2

    private const val TITLE_TRIES = 6
    private const val STRETCHES = 4
    private const val CLIP_LEVEL = 0.1
    private const val BIT_RATE = 96_000
    private const val WHOOSH_SECONDS = 1.3
    private const val WHOOSH_LEVEL = 0.22f

    private const val TAG = "Shorts"
    private const val FILL_DELAY_MS = 8_000L

    private const val SKIP_MS = 10_000L
    private const val END_MS = 3_000L
    private const val SKIPPED = 0.8f
    private const val HEARD = 1.12f
    private const val CONTINUED = 1.35f
  }
}
