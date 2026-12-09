package app.audioflix.shorts

import java.io.File
import kotlin.math.abs
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What Shorts remembers between visits, kept in a small file on the phone: the spots already made
 * into shorts, so they don't come back soon, the titles of recent shorts, and how much each title
 * is liked, learned from what's skipped and what's listened to.
 */
class ShortsMemory(private val file: File) {
  @Serializable
  data class Spot(val itemKey: String, val track: Int, val startMs: Long)

  @Serializable
  private data class Saved(
    val used: List<Spot> = emptyList(),
    val recent: List<String> = emptyList(),
    val weights: Map<String, Float> = emptyMap(),
  )

  private val json = Json { ignoreUnknownKeys = true }
  private var saved: Saved? = null

  private fun data(): Saved = saved ?: (runCatching { json.decodeFromString(Saved.serializer(), file.readText()) }.getOrNull() ?: Saved())
    .also { saved = it }

  private fun save(value: Saved) {
    saved = value
    runCatching {
      file.parentFile?.mkdirs()
      val temporary = File(file.path + ".part")
      temporary.writeText(json.encodeToString(Saved.serializer(), value))
      temporary.renameTo(file)
    }
  }

  @get:Synchronized
  val weights: Map<String, Float> get() = data().weights

  /** Titles of recent shorts, the latest last. */
  @get:Synchronized
  val recent: List<String> get() = data().recent

  /** Whether a clip of [lengthMs] at [startMs] would overlap a spot already used. */
  @Synchronized
  fun isUsed(itemKey: String, track: Int, startMs: Long, lengthMs: Long): Boolean =
    data().used.any { it.itemKey == itemKey && it.track == track && abs(it.startMs - startMs) < lengthMs }

  @Synchronized
  fun remember(spot: Spot) {
    val d = data()
    save(d.copy(used = (d.used + spot).takeLast(MAX_USED), recent = (d.recent + spot.itemKey).takeLast(MAX_RECENT)))
  }

  /** Makes [itemKey] [factor] times as likely to come up, within limits. */
  @Synchronized
  fun adjust(itemKey: String, factor: Float) {
    val d = data()
    val weight = ((d.weights[itemKey] ?: 1f) * factor).coerceIn(MIN_WEIGHT, MAX_WEIGHT)
    save(d.copy(weights = d.weights + (itemKey to weight)))
  }

  /** Forgets what's been learned about which titles are liked, and which spots were used. */
  @Synchronized
  fun forget() {
    save(Saved())
  }

  private companion object {
    const val MAX_USED = 600
    const val MAX_RECENT = 30
    const val MIN_WEIGHT = 0.2f
    const val MAX_WEIGHT = 4f
  }
}
