package app.audioflix.preview

import app.audioflix.audio.AacWriter
import app.audioflix.audio.AUDIO_RATE
import app.audioflix.audio.AudioReader
import app.audioflix.audio.Pcm
import app.audioflix.audio.Stereo
import android.content.Context
import android.net.Uri
import app.audioflix.data.LibraryRepository
import app.audioflix.player.trackUri
import app.audioflix.provider.ProviderRegistry
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** A preview couldn't be made, for a reason to tell the listener. */
class PreviewException(message: String) : Exception(message)

/**
 * Makes a title's preview: a trailer of its most dramatic moments, cut together with effects,
 * saved as a small audio file and kept for next time.
 */
class PreviewMaker(
  private val context: Context,
  private val library: LibraryRepository,
  private val providers: ProviderRegistry,
  private val client: OkHttpClient,
) {
  private val dir = File(context.cacheDir, "previews")

  /** The preview made earlier for [itemKey], if it's still kept. */
  fun saved(itemKey: String): File? = fileFor(itemKey).takeIf { it.isFile && it.length() > 0 }

  /**
   * The preview for [itemKey]: the saved one, or a new one when there's none or [fresh] asks for
   * different moments. [onStep] hears each step, said for the listener, and how far along it is.
   */
  suspend fun make(itemKey: String, fresh: Boolean, onStep: (step: String, fraction: Float) -> Unit): File =
    withContext(Dispatchers.IO) {
      if (!fresh) saved(itemKey)?.let { return@withContext it }
      dir.mkdirs()
      val entry = library.get(itemKey) ?: throw PreviewException("This title is no longer in AudioFlix.")
      val provider = providers[entry.item.providerId]
      val folder = File(entry.item.localDir)
      val tracks = entry.sortedTracks
      val sources = tracks.map { track ->
        val uri = trackUri(folder, provider, track)
          ?: throw PreviewException("Some of this title isn't on the phone and can't be streamed, so it can't be previewed yet.")
        Source(uri, track.startMs, track.endMs, track.durationMs)
      }
      if (sources.isEmpty()) throw PreviewException("This title has nothing to play yet.")

      onStep(LISTENING, 0f)
      val random = if (fresh) Random(System.nanoTime()) else Random(itemKey.hashCode())
      val slots = plan(sources, random)
      val candidates = ArrayList<Candidate>()
      val where = ArrayList<Pair<Int, Long>>()
      readEach(sources, slots.groupBy { it.source }) { source, reader, group ->
        for (slot in group) {
          val fileStart = slot.fileStartMs(reader.durationMs, sources[source])
          val envelope = reader.envelope(fileStart, WINDOW_MS)
          if (envelope.size * Pcm.ENVELOPE_MS < 4_000) continue
          candidates += Candidate(slot.titleMs, envelope)
          where += source to fileStart
          onStep(LISTENING, 0.7f * candidates.size / slots.size)
        }
      }

      val moments = MomentPicker.pick(candidates, random)
      if (moments.size < MIN_MOMENTS) {
        throw PreviewException("Couldn't find enough moments for a preview. The title may be very short or mostly quiet.")
      }

      onStep(CUTTING, 0.75f)
      val clips = arrayOfNulls<Stereo>(moments.size)
      val bySource = moments.indices.groupBy { where[moments[it].candidate].first }
      readEach(sources, bySource) { _, reader, group ->
        for (i in group) {
          val moment = moments[i]
          val decoded = reader.decode(where[moment.candidate].second + moment.offsetMs, moment.lengthMs)
          clips[i] = Stereo(Pcm.resample(decoded.stereo, decoded.rate, AUDIO_RATE))
        }
      }

      onStep(EFFECTS, 0.85f)
      val strongest = moments.indices.maxBy { moments[it].score }
      val trailer = TrailerMixer.mix(clips.map { it ?: Stereo.silence(0) }, strongest, random)

      onStep(SAVING, 0.95f)
      val file = fileFor(itemKey)
      AacWriter.write(trailer, file)
      file
    }

  /** Opens each source in turn, one at a time, for [block] with that source's group. */
  private suspend fun <T> readEach(
    sources: List<Source>,
    groups: Map<Int, List<T>>,
    block: suspend (Int, AudioReader, List<T>) -> Unit,
  ) {
    for ((source, group) in groups.toSortedMap()) {
      val reader = try {
        AudioReader.open(context, client, sources[source].uri)
      } catch (e: IOException) {
        throw PreviewException("Couldn't read the audio. ${e.message ?: ""}".trim())
      }
      reader.use { block(source, it, group) }
    }
  }

  private fun fileFor(itemKey: String): File {
    val hash = MessageDigest.getInstance("SHA-1").digest(itemKey.toByteArray()).joinToString("") { "%02x".format(it) }
    return File(dir, "$hash.m4a")
  }

  /** Where to listen: stretches spread over the title, skipping its opening and its ending. */
  private fun plan(sources: List<Source>, random: Random): List<Slot> {
    // Lengths not known until played are guessed from the others, so stretches spread fairly.
    val known = sources.map { it.knownLengthMs }.filter { it > 0 }
    val guess = if (known.isEmpty()) GUESS_MS else known.average().toLong()
    val lengths = sources.map { it.knownLengthMs.takeIf { l -> l > 0 } ?: guess }
    val total = lengths.sum().toDouble()
    val starts = lengths.runningFold(0L) { a, b -> a + b }
    val count = SLOTS
    return (0 until count).map { k ->
      val t = START + (END - START) * (k + 0.2 + 0.6 * random.nextDouble()) / count
      val at = (t * total).toLong()
      val source = (starts.indexOfLast { it <= at }).coerceIn(sources.indices)
      val within = ((at - starts[source]).toDouble() / lengths[source]).coerceIn(TRACK_START, TRACK_END)
      Slot(source, within, at)
    }
  }

  private class Source(val uri: Uri, val startMs: Long, val endMs: Long?, val durationMs: Long) {
    val knownLengthMs: Long get() = endMs?.let { it - startMs } ?: durationMs
  }

  /** A stretch to listen to: [fraction] of the way through source [source]; [titleMs] in the title. */
  private class Slot(val source: Int, val fraction: Double, val titleMs: Long) {
    fun fileStartMs(fileDurationMs: Long, source: Source): Long {
      val end = source.endMs ?: fileDurationMs.takeIf { it > 0 } ?: (source.startMs + source.durationMs)
      val length = (end - source.startMs - WINDOW_MS).coerceAtLeast(0)
      return source.startMs + (length * fraction).toLong()
    }
  }

  companion object {
    const val LISTENING = "Listening for the best moments…"
    const val CUTTING = "Cutting the trailer…"
    const val EFFECTS = "Adding effects…"
    const val SAVING = "Saving the preview…"

    private const val SLOTS = 16
    private const val WINDOW_MS = 16_000L
    private const val MIN_MOMENTS = 3
    private const val GUESS_MS = 30 * 60_000L

    // Across the whole title: skip the opening and, for no spoilers, the last part.
    private const val START = 0.04
    private const val END = 0.85

    // Within each file: skip intros and closing credits.
    private const val TRACK_START = 0.05
    private const val TRACK_END = 0.93
  }
}
