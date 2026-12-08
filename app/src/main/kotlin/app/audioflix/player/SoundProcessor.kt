package app.audioflix.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import app.audioflix.data.SoundProfile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Applies the sound settings for the output in use to everything the player plays. It runs before
 * the speed change, and passes audio through untouched while the sound is off.
 */
@OptIn(UnstableApi::class)
class SoundProcessor : BaseAudioProcessor() {
  /** Set from the main thread; read on the playback thread for each buffer. */
  @Volatile var profile: SoundProfile = SoundProfile()

  private var chain: SoundChain? = null
  private var applied: SoundProfile? = null
  private var samples = FloatArray(0)

  override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
    // Anything else (rare for audio files) plays as it is.
    if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
      return AudioProcessor.AudioFormat.NOT_SET
    }
    return inputAudioFormat
  }

  override fun queueInput(inputBuffer: ByteBuffer) {
    val size = inputBuffer.remaining()
    if (size == 0) return
    val output = replaceOutputBuffer(size)
    val current = profile
    if (current.isOff) {
      output.put(inputBuffer)
      output.flip()
      // Start afresh when it comes back on, rather than from where it was left.
      chain?.reset()
      applied = null
      return
    }

    val format = inputAudioFormat
    val chain = chain ?: SoundChain(format.sampleRate, format.channelCount).also { chain = it }
    if (current != applied) {
      chain.configure(current.curve, current.leveling)
      applied = current
    }

    val input = inputBuffer.order(ByteOrder.nativeOrder())
    val float = format.encoding == C.ENCODING_PCM_FLOAT
    val count = size / if (float) 4 else 2
    if (samples.size < count) samples = FloatArray(count)
    if (float) {
      for (i in 0 until count) samples[i] = input.getFloat()
    } else {
      for (i in 0 until count) samples[i] = input.getShort() / 32_768f
    }

    chain.process(samples, count / format.channelCount)

    if (float) {
      for (i in 0 until count) output.putFloat(samples[i])
    } else {
      for (i in 0 until count) output.putShort((samples[i] * 32_768f).toInt().coerceIn(-32_768, 32_767).toShort())
    }
    output.flip()
  }

  // After a seek, or a new format (its sample rate may differ): start a new chain.
  override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
    chain = null
    applied = null
  }

  override fun onReset() {
    chain = null
    applied = null
    samples = FloatArray(0)
  }
}
