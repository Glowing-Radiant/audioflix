package app.audioflix.shorts

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import app.audioflix.audio.AacWriter
import app.audioflix.preview.TrailerFx
import java.io.File
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * The whoosh a short can come in behind. It's made once and kept, and played over the short as it
 * starts, rather than mixed into it.
 */
class ShortsWhoosh(private val context: Context, private val scope: CoroutineScope) {
  private var pool: SoundPool? = null
  private var sound = 0
  @Volatile private var ready = false

  /** Gets the whoosh ready to play, making it the first time. */
  fun prepare() {
    if (pool != null) return
    val pool = SoundPool.Builder()
      .setMaxStreams(1)
      .setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build(),
      )
      .build()
      .also { pool = it }
    pool.setOnLoadCompleteListener { _, _, status -> ready = status == 0 }
    scope.launch(Dispatchers.IO) {
      val file = File(context.filesDir, FILE)
      if (!file.isFile) {
        runCatching {
          val part = File(context.filesDir, "$FILE.part")
          AacWriter.write(TrailerFx.whoosh(SECONDS, Random(WHOOSH_SEED)), part, BIT_RATE)
          part.renameTo(file)
        }
      }
      if (file.isFile) sound = pool.load(file.path, 1)
    }
  }

  fun play() {
    if (ready) pool?.play(sound, LEVEL, LEVEL, 1, 0, 1f) else prepare()
  }

  fun release() {
    pool?.release()
    pool = null
    ready = false
  }

  private companion object {
    const val FILE = "shorts-whoosh.m4a"
    const val SECONDS = 1.3
    const val LEVEL = 0.22f
    const val BIT_RATE = 96_000
    const val WHOOSH_SEED = 11
  }
}
