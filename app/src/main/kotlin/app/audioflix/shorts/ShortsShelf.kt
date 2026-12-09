package app.audioflix.shorts

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Keeps the Shorts feed between visits: the shorts' audio files in [dir], and a list of them with
 * how far the listener got. Files the list doesn't know (an interrupted short, say) are removed.
 */
class ShortsShelf(private val dir: File) {
  @Serializable
  private data class Saved(val shorts: List<SavedShort> = emptyList(), val played: Int = -1)

  @Serializable
  private data class SavedShort(
    val id: String,
    val fileName: String,
    val itemKey: String,
    val title: String,
    val trackIndex: Int,
    val positionMs: Long,
    val lengthMs: Long,
    val fromText: String,
    val bytes: Long,
  )

  private val list = File(dir, LIST)
  private val json = Json { ignoreUnknownKeys = true }

  /** The shorts kept, those whose files are still there, and the furthest one played. */
  fun load(): Pair<List<ShortClip>, Int> {
    dir.mkdirs()
    val saved = runCatching { json.decodeFromString(Saved.serializer(), list.readText()) }.getOrNull() ?: Saved()
    var played = -1
    val shorts = ArrayList<ShortClip>()
    saved.shorts.forEachIndexed { index, s ->
      val file = File(dir, s.fileName)
      // The system may clear the cache: keep only shorts still there.
      if (!file.isFile) return@forEachIndexed
      shorts += ShortClip(s.id, file, s.itemKey, s.title, s.trackIndex, s.positionMs, s.lengthMs, s.fromText, s.bytes)
      if (index <= saved.played) played = shorts.lastIndex
    }
    val known = shorts.mapTo(HashSet()) { it.file.name } + LIST
    dir.listFiles()?.filter { it.name !in known }?.forEach { it.deleteRecursively() }
    return shorts to played
  }

  fun save(shorts: List<ShortClip>, played: Int) {
    runCatching {
      dir.mkdirs()
      val saved = Saved(
        shorts = shorts.map {
          SavedShort(it.id, it.file.name, it.itemKey, it.title, it.trackIndex, it.positionMs, it.lengthMs, it.fromText, it.bytes)
        },
        played = played,
      )
      val temporary = File(dir, "$LIST.part")
      temporary.writeText(json.encodeToString(Saved.serializer(), saved))
      temporary.renameTo(list)
    }
  }

  private companion object {
    const val LIST = "feed.json"
  }
}
