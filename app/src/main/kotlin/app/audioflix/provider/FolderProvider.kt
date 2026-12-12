package app.audioflix.provider

import android.content.SharedPreferences
import app.audioflix.download.MediaInstaller
import app.audioflix.download.NaturalOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * One entry of a remote folder listing. [label] is what it's called on screen, when that differs
 * from its file [name] (a page of uploads lists titles, not file names). [description] is what the
 * source says about it, when it says anything. [detail] is a short line about it, such as who
 * makes a podcast; [durationMs] (0 when unknown) and [publishedAt] are what the source says of a
 * file's length and date.
 */
data class RemoteEntry(
  val id: String,
  val name: String,
  val type: Type,
  val label: String = name,
  val description: String? = null,
  val detail: String? = null,
  val durationMs: Long = 0,
  val publishedAt: Long? = null,
) {
  enum class Type {
    FOLDER,
    FILE,

    /** Nothing that can be added as audio: a document, an image, a web page. */
    OTHER,
  }
}

/** A folder listing: [id] is the provider's id for the folder itself. */
data class RemoteFolder(
  val id: String,
  val title: String,
  val entries: List<RemoteEntry>,
  /** What the source says about the folder as a whole, such as a podcast's description. */
  val description: String? = null,
)

/** A titled group of folders a provider suggests on its page in Browse, such as a chart of podcasts. */
data class FolderSection(val title: String, val entries: List<RemoteEntry>)

/**
 * What a provider's folders and files are called on screen, in the singular: "podcast" and
 * "episode" for podcasts. [filesHeading] heads the list of files on a folder's screen.
 */
data class EntryNames(
  val folder: String = "folder",
  val file: String = "audio file",
  val filesHeading: String = "Files",
)

/** A folder the user opened, kept so they can come back to it. */
@Serializable
data class SavedFolder(val id: String, val title: String)

/** What a link the user pasted points at. */
sealed interface LinkTarget {
  data class Folder(val id: String) : LinkTarget
  data class File(val id: String, val name: String, val description: String? = null) : LinkTarget
}

/** Thrown when pasted text isn't a link this provider can open. */
class InvalidLinkException(message: String) : Exception(message)

/** Thrown when a folder or file is there but can't be read, in a way retrying won't fix soon. */
open class FolderUnavailableException(message: String) : Exception(message)

/**
 * A provider the user browses by opening a link rather than by searching a catalog: shared Google
 * Drive folders, a folder listing on a website. Folders are walked, and either a whole folder (with
 * its subfolders) or a single file becomes a library title, to stream or to download.
 */
interface FolderProvider : CatalogProvider {
  /** Label of the link box in Browse, e.g. "Google Drive link". */
  val linkLabel: String

  /** What the link box accepts, said to the listener above it. */
  val linkHelp: String

  /**
   * True for folders on the phone itself: they're chosen with the system folder picker rather than
   * a pasted link, "streaming" plays files in place, and "downloading" copies them into AudioFlix.
   */
  val isLocal: Boolean get() = false

  /** What downloading is called for this provider, as a verb: "Download", or "Copy". */
  val copyVerb: String get() = if (isLocal) "Copy" else "Download"

  /** What its folders and files are called on screen. */
  val names: EntryNames get() = EntryNames()

  /** Said under the button that streams a whole folder as one title. */
  val wholeFolderHelp: String
    get() = "Plays everything in it, subfolders included, as one title. More options adds it to your library or downloads it."

  /**
   * True when the box in Browse also searches the provider by name (podcasts, say): words are
   * searched with [searchFolders], and what [isLink] says is a link is opened with [resolveLink].
   */
  val searchable: Boolean get() = false

  /** Folders whose names match [query], best first. Throws when the search can't be done. */
  suspend fun searchFolders(query: String): List<RemoteEntry> = emptyList()

  /** Whether [text] typed in the box is a link to open rather than words to search for. */
  fun isLink(text: String): Boolean = true

  /** True when the provider suggests folders of its own on its page in Browse, from [featured]. */
  val hasFeatured: Boolean get() = false

  /**
   * Sections of folders to suggest, such as top podcasts. Throws when none can be had; a section
   * that fails on its own is left out.
   */
  suspend fun featured(): List<FolderSection> = emptyList()

  /** The folder a library title of this provider is, or null when it's a single file. */
  fun folderIdOf(remoteId: String): String?

  /** Heading above the folders the user opened before. */
  val savedHeading: String get() = "Your folders"

  /** The folders the user opened before, newest first. */
  val savedFolders: StateFlow<List<SavedFolder>>

  /** Remembers [folder] at the top of [savedFolders]. */
  fun saveFolder(folder: SavedFolder)

  fun removeFolder(folderId: String)

  /** Lists one folder. Throws [FolderUnavailableException] when it can't be read. */
  suspend fun listFolder(folderId: String): RemoteFolder

  /**
   * Works out whether pasted text points at a folder or a single file, asking the server when the
   * link alone doesn't say. Throws [InvalidLinkException] when it isn't a link for this provider.
   */
  suspend fun resolveLink(text: String): LinkTarget

  /** The library title a whole folder becomes. */
  fun folderItem(folderId: String, title: String): CatalogItem

  /** The library title a single file becomes, with what the source says about it, if anything. */
  fun fileItem(fileId: String, name: String, description: String? = null): CatalogItem
}

/** The saved-folder list of one provider, kept in [prefs] under [key]. */
class SavedFolderStore(private val prefs: SharedPreferences, private val key: String) {
  private val json = Json { ignoreUnknownKeys = true }
  private val serializer = ListSerializer(SavedFolder.serializer())

  private val _folders = MutableStateFlow(load())
  val folders: StateFlow<List<SavedFolder>> = _folders.asStateFlow()

  fun save(folder: SavedFolder) {
    _folders.update { list -> listOf(folder) + list.filter { it.id != folder.id } }
    persist()
  }

  fun remove(folderId: String) {
    _folders.update { list -> list.filter { it.id != folderId } }
    persist()
  }

  private fun load(): List<SavedFolder> =
    prefs.getString(key, null)
      ?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }
      .orEmpty()

  private fun persist() {
    prefs.edit().putString(key, json.encodeToString(serializer, _folders.value)).apply()
  }
}

/**
 * The audio files and zips under [rootId], subfolders included, with paths that mirror the folder
 * layout. Stops at [maxDepth] levels and [maxFiles] files, so a huge or looping tree can't run away.
 */
suspend fun FolderProvider.collectFolderFiles(
  rootId: String,
  maxDepth: Int = 6,
  maxFiles: Int = 2_000,
): List<RemoteFile> {
  val files = mutableListOf<RemoteFile>()
  val usedPaths = HashSet<String>()
  val visited = hashSetOf(rootId)

  suspend fun walk(folderId: String, prefix: String, depth: Int) {
    val folder = listFolder(folderId)
    for (entry in folder.entries.sortedWith(compareBy(NaturalOrder) { it.name })) {
      if (files.size >= maxFiles) return
      when (entry.type) {
        RemoteEntry.Type.FOLDER -> if (depth < maxDepth && visited.add(entry.id)) {
          walk(entry.id, prefix + MediaInstaller.sanitizeFileName(entry.name) + "/", depth + 1)
        }
        RemoteEntry.Type.FILE ->
          if (MediaInstaller.isAudioName(entry.name) || MediaInstaller.isArchiveName(entry.name)) {
            files += RemoteFile(entry.id, uniquePath(prefix + MediaInstaller.sanitizeFileName(entry.name), usedPaths))
          }
        RemoteEntry.Type.OTHER -> {}
      }
    }
  }

  walk(rootId, "", 0)
  return files
}

/** [path], or "name (2).ext" and so on when a folder holds two files with the same name. */
fun uniquePath(path: String, used: MutableSet<String>): String {
  if (used.add(path.lowercase())) return path
  val dir = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
  val file = path.substringAfterLast('/')
  val base = file.substringBeforeLast('.', file)
  val ext = if ('.' in file) "." + file.substringAfterLast('.') else ""
  var n = 2
  while (true) {
    val candidate = "$dir$base ($n)$ext"
    if (used.add(candidate.lowercase())) return candidate
    n++
  }
}
