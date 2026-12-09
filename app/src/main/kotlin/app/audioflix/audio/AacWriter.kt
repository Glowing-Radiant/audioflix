package app.audioflix.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteOrder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Saves audio as an AAC (.m4a) file with the phone's own encoder. */
object AacWriter {
  private const val BIT_RATE = 128_000
  private const val TIMEOUT_US = 10_000L

  /** Writes [audio] to [file] at [bitRate] bits a second, replacing it only once the new one is complete. */
  suspend fun write(audio: Stereo, file: File, bitRate: Int = BIT_RATE) {
    val temporary = File(file.path + ".part")
    val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, AUDIO_RATE, 2).apply {
      setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
      setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
      setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
    }
    val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    var muxer: MediaMuxer? = null
    try {
      codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
      codec.start()
      muxer = MediaMuxer(temporary.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
      var track = -1
      var frame = 0
      var inputDone = false
      val info = MediaCodec.BufferInfo()
      while (true) {
        currentCoroutineContext().ensureActive()
        if (!inputDone) {
          val index = codec.dequeueInputBuffer(TIMEOUT_US)
          if (index >= 0) {
            val buffer = codec.getInputBuffer(index)!!.order(ByteOrder.nativeOrder())
            buffer.clear()
            val presentationUs = frame * 1_000_000L / AUDIO_RATE
            val count = minOf(buffer.capacity() / 4, audio.frames - frame)
            if (count <= 0) {
              codec.queueInputBuffer(index, 0, 0, presentationUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
              inputDone = true
            } else {
              for (i in frame * 2 until (frame + count) * 2) {
                buffer.putShort((audio.samples[i] * 32_767f).toInt().coerceIn(-32_768, 32_767).toShort())
              }
              codec.queueInputBuffer(index, 0, count * 4, presentationUs, 0)
              frame += count
            }
          }
        }
        val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
          track = muxer.addTrack(codec.outputFormat)
          muxer.start()
        } else if (index >= 0) {
          val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
          if (info.size > 0 && !isConfig && track >= 0) {
            val buffer = codec.getOutputBuffer(index)!!
            buffer.position(info.offset)
            buffer.limit(info.offset + info.size)
            muxer.writeSampleData(track, buffer, info)
          }
          codec.releaseOutputBuffer(index, false)
          if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
      }
      muxer.stop()
    } catch (e: Throwable) {
      temporary.delete()
      throw e
    } finally {
      runCatching { muxer?.release() }
      runCatching { codec.stop() }
      codec.release()
    }
    if (!temporary.renameTo(file)) {
      temporary.delete()
      throw java.io.IOException("Couldn't save the preview")
    }
  }
}
