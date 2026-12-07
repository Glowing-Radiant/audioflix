package app.audioflix.download

import android.media.MediaMetadataRetriever
import app.audioflix.chapters.Chapter
import app.audioflix.chapters.Mp4Chapters
import app.audioflix.data.Track
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.charset.Charset
import java.util.zip.ZipFile

/** Turns a finished download (a single audio file or a zip of them) into playable tracks. */
object MediaInstaller {
  const val PART_FILE = "download.part"

  private val audioExtensions =
    setOf("mp3", "m4a", "m4b", "aac", "ogg", "oga", "opus", "flac", "wav", "wma", "mka")

  /**
   * Moves [part] into place inside [dir]: zips are extracted (and deleted), anything else is renamed
   * to [fileName]. Returns true when the download was an archive.
   */
  fun install(part: File, dir: File, fileName: String?, fallbackTitle: String): Boolean {
    if (isZip(part)) {
      unzip(part, dir)
      part.delete()
      return true
    }
    var name = sanitizeFileName(fileName ?: fallbackTitle)
    if (name.substringAfterLast('.', "").lowercase() !in audioExtensions) name += ".mp3"
    val target = File(dir, name)
    if (target.exists()) target.delete()
    if (!part.renameTo(target)) throw IOException("Couldn't move the downloaded file into place")
    return false
  }

  /** The kinds of audio file AudioFlix plays, said to the listener. */
  const val AUDIO_FORMATS = "MP3, M4A, M4B, AAC, OGG, Opus, FLAC, WAV, WMA and MKA"

  fun isAudioName(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in audioExtensions

  fun isArchiveName(name: String): Boolean = name.substringAfterLast('.', "").lowercase() == "zip"

  /**
   * Unpacks every zip under [dir] next to where it lies, then deletes it. Used for titles that
   * arrive as several files, some of which may be archives.
   */
  fun extractArchives(dir: File) {
    val zips = dir.walkTopDown().filter { it.isFile && isArchiveName(it.name) && isZip(it) }.toList()
    for (zip in zips) {
      unzip(zip, zip.parentFile ?: dir)
      zip.delete()
    }
  }

  /**
   * All audio files under [dir], in natural (episode) order, as tracks of [itemKey]. Files with
   * chapters (audiobooks) become one track per chapter.
   */
  fun scanTracks(dir: File, itemKey: String): List<Track> {
    val root = dir.canonicalFile
    val files = root.walkTopDown()
      .onEnter { it.name != "__MACOSX" }
      .filter { it.isFile && !it.name.startsWith("._") && isAudioName(it.name) }
      .map { it.relativeTo(root).path.replace(File.separatorChar, '/') }
      .sortedWith(NaturalOrder)
      .toList()
    val tracks = mutableListOf<Track>()
    for (rel in files) {
      val file = File(root, rel)
      val info = if (Mp4Chapters.isMp4Name(rel)) Mp4Chapters.readFile(file) else null
      val durationMs = info?.durationMs?.takeIf { it > 0 } ?: probeDurationMs(file)
      tracks += tracksForFile(itemKey, tracks.size, rel, durationMs, info?.chapters.orEmpty(), remoteFileId = null)
    }
    return tracks
  }

  /**
   * The tracks one file contributes, numbered from [firstIndex]: one per chapter when it has two
   * or more [chapters], otherwise the whole file.
   */
  fun tracksForFile(
    itemKey: String,
    firstIndex: Int,
    relativePath: String,
    durationMs: Long,
    chapters: List<Chapter>,
    remoteFileId: String?,
  ): List<Track> {
    if (chapters.size < 2) {
      return listOf(
        Track(
          itemKey = itemKey,
          index = firstIndex,
          title = trackTitle(relativePath),
          relativePath = relativePath,
          durationMs = durationMs,
          remoteFileId = remoteFileId,
        ),
      )
    }
    return chapters.mapIndexed { i, chapter ->
      val end = chapters.getOrNull(i + 1)?.startMs
      val length = (end ?: durationMs) - chapter.startMs
      Track(
        itemKey = itemKey,
        index = firstIndex + i,
        title = chapter.title,
        relativePath = relativePath,
        durationMs = length.coerceAtLeast(0),
        remoteFileId = remoteFileId,
        startMs = chapter.startMs,
        endMs = end,
      )
    }
  }

  fun isZip(file: File): Boolean = runCatching {
    FileInputStream(file).use { input ->
      val sig = ByteArray(4)
      input.read(sig) == 4 && sig[0] == 'P'.code.toByte() && sig[1] == 'K'.code.toByte() &&
        sig[2] == 3.toByte() && sig[3] == 4.toByte()
    }
  }.getOrDefault(false)

  /**
   * Checks what the zip [file] holds before it's unpacked: whether it's a zip at all, whether it has
   * audio AudioFlix plays, and whether that audio can be unpacked.
   */
  fun inspectArchive(file: File): ArchiveCheck {
    if (!isZip(file)) return ArchiveCheck.NotAZip
    val zip = try {
      openZip(file)
    } catch (e: IOException) {
      return ArchiveCheck.NotAZip
    }
    zip.use { z ->
      val files = z.entries().asSequence()
        .filter { !it.isDirectory && !isJunkPath(it.name) }
        .toList()
      val audio = files.filter { isAudioName(it.name) }
      if (audio.isEmpty()) return ArchiveCheck.NoAudio(files.size)
      // Password-protected zips, and ways of packing files Android can't unpack, fail here.
      val readable = runCatching {
        z.getInputStream(audio.first()).use { it.read(ByteArray(8 * 1024)) }
      }.isSuccess
      return if (readable) ArchiveCheck.Playable(audio.size) else ArchiveCheck.Unreadable
    }
  }

  /** Files a Mac adds to zips it makes, which aren't part of what was packed. */
  private fun isJunkPath(path: String): Boolean =
    path.startsWith("__MACOSX/") || path.substringAfterLast('/').startsWith("._")

  private fun openZip(zip: File): ZipFile {
    // Zips made on Windows often use the legacy code page for names instead of UTF-8.
    val zipFile = ZipFile(zip, Charsets.UTF_8)
    if (runCatching { zipFile.entries().asSequence().forEach { it.name } }.isSuccess) return zipFile
    zipFile.close()
    return ZipFile(zip, Charset.forName("IBM437"))
  }

  private fun unzip(zip: File, dir: File) {
    val root = dir.canonicalFile
    openZip(zip).use { z ->
      for (entry in z.entries()) {
        val target = File(root, entry.name).canonicalFile
        // Reject entries that would escape the item directory ("zip slip").
        if (!target.path.startsWith(root.path + File.separator)) continue
        if (entry.isDirectory) {
          target.mkdirs()
          continue
        }
        target.parentFile?.mkdirs()
        z.getInputStream(entry).use { input -> target.outputStream().use { input.copyTo(it, 64 * 1024) } }
      }
    }
  }

  private fun probeDurationMs(file: File): Long {
    val retriever = MediaMetadataRetriever()
    return try {
      retriever.setDataSource(file.path)
      retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
    } catch (_: Exception) {
      0L
    } finally {
      runCatching { retriever.release() }
    }
  }

  /** A track's title from its file name: "Episode_01.mp3" -> "Episode 01". */
  fun trackTitle(relativePath: String): String =
    relativePath.substringAfterLast('/').substringBeforeLast('.').replace('_', ' ').trim()

  /** [name] made safe as a single file or folder name on the phone's storage. */
  fun sanitizeFileName(name: String): String =
    name.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_").trim().take(150).ifEmpty { "audio" }
}

/** What [MediaInstaller.inspectArchive] found in a zip. */
sealed interface ArchiveCheck {
  /** It has [audioFiles] audio files AudioFlix plays. */
  data class Playable(val audioFiles: Int) : ArchiveCheck

  /** It isn't a zip file, or it's damaged. */
  data object NotAZip : ArchiveCheck

  /** A zip with no audio AudioFlix plays, only [otherFiles] files of other kinds. */
  data class NoAudio(val otherFiles: Int) : ArchiveCheck

  /** Its audio can't be unpacked: it's password-protected, or packed in a way Android can't read. */
  data object Unreadable : ArchiveCheck
}

/** Orders "Episode 2" before "Episode 10" by comparing digit runs numerically. */
object NaturalOrder : Comparator<String> {
  private val chunk = Regex("""\d+|\D+""")

  override fun compare(a: String, b: String): Int {
    val ca = chunk.findAll(a.lowercase()).map { it.value }.toList()
    val cb = chunk.findAll(b.lowercase()).map { it.value }.toList()
    for (i in 0 until minOf(ca.size, cb.size)) {
      val x = ca[i]
      val y = cb[i]
      val cmp = if (x[0].isDigit() && y[0].isDigit()) {
        val nx = x.trimStart('0')
        val ny = y.trimStart('0')
        if (nx.length != ny.length) nx.length - ny.length else nx.compareTo(ny)
      } else {
        x.compareTo(y)
      }
      if (cmp != 0) return cmp
    }
    return ca.size - cb.size
  }
}
