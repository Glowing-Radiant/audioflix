package app.audioflix.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaFormat
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.inspector.MediaExtractorCompat
import java.io.Closeable
import java.io.IOException
import java.nio.ByteOrder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient

/** Stereo samples at [rate]. */
class Decoded(val stereo: FloatArray, val rate: Int)

/**
 * Decodes stretches of one audio file, on the phone or on the web, with the phone's own decoders.
 * Web files are read in byte ranges, so only the stretches asked for are fetched. Files are read
 * the way the player reads them, so a time here is the same moment the player plays at that time:
 * the phone's own reader only estimates where a time is in some MP3s, seconds off.
 */
@OptIn(UnstableApi::class)
class AudioReader private constructor(
  private val extractor: MediaExtractorCompat,
  private val source: MediaDataSource?,
  private val format: MediaFormat,
) : Closeable {
  private val codec: MediaCodec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).apply {
    configure(format, null, null, 0)
    start()
  }

  /** The file's length, or -1 when it doesn't say. */
  val durationMs: Long =
    if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1000 else -1

  /** Decodes [lengthMs] from [startMs] in the file. Shorter near the end of the file. */
  suspend fun decode(startMs: Long, lengthMs: Long): Decoded {
    var out = FloatArray(((lengthMs * format.getInteger(MediaFormat.KEY_SAMPLE_RATE) / 1000) * 2).toInt().coerceAtLeast(1024))
    var size = 0
    val rate = read(startMs, lengthMs) { left, right, _ ->
      if (size + 2 > out.size) out = out.copyOf(out.size * 2)
      out[size++] = left
      out[size++] = right
    }
    return Decoded(out.copyOf(size), rate)
  }

  /**
   * How loud [lengthMs] from [startMs] is, every [Pcm.ENVELOPE_MS], in dB below full scale: like
   * [Pcm.envelopeDb] of [decode], without keeping the audio.
   */
  suspend fun envelope(startMs: Long, lengthMs: Long): FloatArray {
    val levels = ArrayList<Float>((lengthMs / Pcm.ENVELOPE_MS).toInt() + 1)
    var sum = 0.0
    var count = 0
    read(startMs, lengthMs) { left, right, rate ->
      val mid = (left + right) * 0.5
      sum += mid * mid
      if (++count >= rate * Pcm.ENVELOPE_MS / 1000) {
        levels += Pcm.toDb(kotlin.math.sqrt(sum / count))
        sum = 0.0
        count = 0
      }
    }
    return levels.toFloatArray()
  }

  /** Decodes [lengthMs] from [startMs], handing each frame (left, right, sample rate) to [sink]; returns the rate. */
  private suspend fun read(startMs: Long, lengthMs: Long, sink: (Float, Float, Int) -> Unit): Int {
    val startUs = startMs * 1000
    val endUs = (startMs + lengthMs) * 1000
    extractor.seekTo(startUs, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)
    codec.flush()

    var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
    var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
    var float = false
    val info = MediaCodec.BufferInfo()
    var inputDone = false
    var done = false
    while (!done) {
      currentCoroutineContext().ensureActive()
      if (!inputDone) {
        val index = codec.dequeueInputBuffer(TIMEOUT_US)
        if (index >= 0) {
          val buffer = codec.getInputBuffer(index)!!
          val read = extractor.readSampleData(buffer, 0)
          val time = extractor.sampleTime
          if (read < 0 || time > endUs + LOOKAHEAD_US) {
            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            inputDone = true
          } else {
            codec.queueInputBuffer(index, 0, read, time, 0)
            extractor.advance()
          }
        }
      }
      val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
      if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
        val changed = codec.outputFormat
        rate = changed.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        channels = changed.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        float = changed.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
          changed.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
      } else if (index >= 0) {
        if (info.size > 0) {
          val buffer = codec.getOutputBuffer(index)!!.order(ByteOrder.nativeOrder())
          buffer.position(info.offset)
          val samples = info.size / if (float) 4 else 2
          val frames = samples / channels
          for (f in 0 until frames) {
            val timeUs = info.presentationTimeUs + f * 1_000_000L / rate
            var left = 0f
            var right = 0f
            for (c in 0 until channels) {
              val sample = if (float) buffer.getFloat() else buffer.getShort() / 32_768f
              if (c == 0) left = sample
              if (c == 1) right = sample
            }
            if (timeUs in startUs until endUs) sink(left, if (channels > 1) right else left, rate)
          }
        }
        codec.releaseOutputBuffer(index, false)
        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || info.presentationTimeUs >= endUs) done = true
      }
    }
    return rate
  }

  override fun close() {
    runCatching { codec.stop() }
    codec.release()
    extractor.release()
    source?.close()
  }

  companion object {
    private const val TIMEOUT_US = 10_000L
    private const val LOOKAHEAD_US = 500_000L

    /** Opens the audio in [uri]: a file, a content:// document, or an http(s) address. */
    fun open(context: Context, client: OkHttpClient, uri: Uri): AudioReader {
      val extractor = MediaExtractorCompat(context)
      var source: MediaDataSource? = null
      try {
        if (uri.scheme == "http" || uri.scheme == "https") {
          source = HttpMediaSource(client, uri.toString())
          extractor.setDataSource(source)
        } else {
          extractor.setDataSource(context, uri, emptyMap())
        }
        val track = (0 until extractor.trackCount).firstOrNull {
          extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: throw IOException("No audio in this file")
        extractor.selectTrack(track)
        return AudioReader(extractor, source, extractor.getTrackFormat(track))
      } catch (e: Exception) {
        extractor.release()
        source?.close()
        throw if (e is IOException) e else IOException(e.message ?: "Couldn't read this file", e)
      }
    }
  }
}
