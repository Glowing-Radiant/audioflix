package app.audioflix.ui.folders

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import app.audioflix.AppContainer
import app.audioflix.data.ImportResult
import app.audioflix.download.ArchiveCheck
import app.audioflix.download.MediaInstaller
import app.audioflix.provider.CatalogItem
import app.audioflix.provider.local.LocalFolderProvider
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Files other apps open in AudioFlix ("Open with"). An audio file plays straight away without
 * joining the library, like streaming a title from Browse. A zip is checked for audio AudioFlix
 * plays, then unpacked and added to the library.
 */
class OpenedFiles(private val context: Context, private val container: AppContainer) {
  private val resolver: ContentResolver get() = context.contentResolver
  private val local: LocalFolderProvider get() = container.providers.folders(LocalFolderProvider.ID) as LocalFolderProvider

  /** Opens [uri], which another app sent with the type [type], if it said one. */
  fun open(uri: Uri, type: String?) {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
      container.addNotices.post(
        AddOutcome("AudioFlix can't open a file sent this way. Choose its folder under Phone folders in Browse instead."),
      )
      return
    }
    container.appScope.launch {
      // Kept across restarts when the other app allows it; otherwise only for a while.
      runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
      val name = withContext(Dispatchers.IO) { displayName(uri) } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "audio"
      val mime = (type ?: runCatching { resolver.getType(uri) }.getOrNull())?.lowercase()
      val item = local.fileItem(LocalFolderProvider.idOf(uri), name)
      if (isZip(name, mime)) addArchive(uri, item, name) else FolderAdder(container, local).stream(item)
    }
  }

  private suspend fun addArchive(uri: Uri, item: CatalogItem, name: String) {
    val notices = container.addNotices
    notices.post(AddOutcome("Checking $name and adding it to your library…", interim = true))
    val outcome = try {
      val result = container.library.importArchive(item) {
        resolver.openInputStream(uri) ?: throw FileNotFoundException(name)
      }
      when (result) {
        is ImportResult.Added -> {
          val tracks = if (result.trackCount == 1) "1 track" else "${result.trackCount} tracks"
          AddOutcome("Added ${item.title} to your library, $tracks.", item.key)
        }
        ImportResult.AlreadyInLibrary -> AddOutcome("${item.title} is already in your library.", item.key)
        is ImportResult.Rejected -> AddOutcome(rejectedText(name, result.check))
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: FileNotFoundException) {
      AddOutcome(cantReadText(name))
    } catch (e: SecurityException) {
      AddOutcome(cantReadText(name))
    } catch (e: IOException) {
      AddOutcome("Couldn't add $name. ${e.message ?: "The phone may be out of space."}")
    }
    notices.post(outcome)
  }

  private fun rejectedText(name: String, check: ArchiveCheck): String = when (check) {
    is ArchiveCheck.Playable -> "Couldn't add $name."
    ArchiveCheck.NotAZip -> "$name isn't a zip file AudioFlix can open. It may be damaged, or not have finished downloading."
    is ArchiveCheck.NoAudio ->
      "$name has no audio AudioFlix can play, so it wasn't added. AudioFlix plays ${MediaInstaller.AUDIO_FORMATS} files."
    ArchiveCheck.Unreadable ->
      "$name can't be unpacked, so it wasn't added. It may be password-protected, or packed in a way Android can't read."
  }

  private fun cantReadText(name: String) =
    "Couldn't read $name. The app it came from may no longer let AudioFlix open it; try opening it from there again."

  private fun displayName(uri: Uri): String? = runCatching {
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
      if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
    }
  }.getOrNull()?.takeIf { it.isNotBlank() }

  private fun isZip(name: String, mime: String?): Boolean =
    mime in ZIP_TYPES || (MediaInstaller.isArchiveName(name) && mime?.startsWith("audio/") != true)

  private companion object {
    val ZIP_TYPES = setOf("application/zip", "application/x-zip", "application/x-zip-compressed")
  }
}
