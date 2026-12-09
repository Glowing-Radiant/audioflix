package app.audioflix.shorts

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Keeps the Shorts feed between visits in [file]: the shorts, as places in downloaded titles, and
 * how far the listener got.
 */
class ShortsShelf(private val file: File) {
  @Serializable
  private data class Saved(val shorts: List<SavedShort> = emptyList(), val played: Int = -1)

  @Serializable
  private data class SavedShort(
    val id: String,
    val source: String,
    val sourceStartMs: Long,
    val itemKey: String,
    val title: String,
    val trackIndex: Int,
    val positionMs: Long,
    val lengthMs: Long,
    val fromText: String,
  )

  private val json = Json { ignoreUnknownKeys = true }

  /** The shorts kept, those whose titles are still downloaded, and the furthest one played. */
  fun load(): Pair<List<ShortClip>, Int> {
    val saved = runCatching { json.decodeFromString(Saved.serializer(), file.readText()) }.getOrNull() ?: Saved()
    var played = -1
    val shorts = ArrayList<ShortClip>()
    saved.shorts.forEachIndexed { index, s ->
      val source = File(s.source)
      // A title removed from the library takes its shorts with it.
      if (!source.isFile) return@forEachIndexed
      shorts += ShortClip(s.id, source, s.sourceStartMs, s.itemKey, s.title, s.trackIndex, s.positionMs, s.lengthMs, s.fromText)
      if (index <= saved.played) played = shorts.lastIndex
    }
    return shorts to played
  }

  fun save(shorts: List<ShortClip>, played: Int) {
    runCatching {
      file.parentFile?.mkdirs()
      val saved = Saved(
        shorts = shorts.map {
          SavedShort(it.id, it.source.path, it.sourceStartMs, it.itemKey, it.title, it.trackIndex, it.positionMs, it.lengthMs, it.fromText)
        },
        played = played,
      )
      val temporary = File(file.path + ".part")
      temporary.writeText(json.encodeToString(Saved.serializer(), saved))
      temporary.renameTo(file)
    }
  }
}
