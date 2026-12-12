package app.audioflix.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import app.audioflix.chapters.ChapterReader
import app.audioflix.chapters.Mp4Chapters
import app.audioflix.download.ArchiveCheck
import app.audioflix.download.DownloadQuota
import app.audioflix.download.DownloadWorker
import app.audioflix.download.MediaInstaller
import app.audioflix.download.NaturalOrder
import app.audioflix.download.QuotaStatus
import app.audioflix.provider.CatalogItem
import app.audioflix.provider.CatalogProvider
import app.audioflix.provider.FolderProvider
import app.audioflix.provider.MediaKind
import app.audioflix.provider.ProviderRegistry
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * What checking folder titles for new files found: [newFiles] across the [titles] that had any, of
 * [checked] titles looked at, [failed] of which couldn't be read.
 */
data class FolderRefresh(val newFiles: Int, val titles: List<String>, val checked: Int, val failed: Int)

sealed interface DownloadResult {
  data object Queued : DownloadResult
  data class LimitReached(val status: QuotaStatus) : DownloadResult
}

sealed interface StreamResult {
  /** [skippedArchives] zips were left out: they can only be downloaded. */
  data class Added(val trackCount: Int, val skippedArchives: Int) : StreamResult
  data object AlreadyInLibrary : StreamResult

  /** Ready to play, without being added to the library; [skippedArchives] as for [Added]. */
  data class Ready(val skippedArchives: Int) : StreamResult

  /** It's being downloaded as a zip, so there's nothing to play until that finishes. */
  data object NotPlayableYet : StreamResult

  /** Nothing here can be streamed; [archives] zips could still be downloaded. */
  data class NothingToStream(val archives: Int) : StreamResult
}

/** What happened when a zip opened from another app was added. */
sealed interface ImportResult {
  data class Added(val trackCount: Int) : ImportResult
  data object AlreadyInLibrary : ImportResult

  /** It wasn't added: [check] says why. */
  data class Rejected(val check: ArchiveCheck) : ImportResult
}

class LibraryRepository(
  private val context: Context,
  private val dao: LibraryDao,
  private val settings: Settings,
  val quota: DownloadQuota,
  private val chapters: ChapterReader,
  private val providers: ProviderRegistry,
) {
  private val workManager get() = WorkManager.getInstance(context)

  val items: Flow<List<LibraryItemWithTracks>> = dao.observeAll()

  fun observe(key: String): Flow<LibraryItemWithTracks?> = dao.observe(key)

  suspend fun get(key: String): LibraryItemWithTracks? = dao.get(key)

  /**
   * Adds [item] to the library and starts downloading it, or downloads it if it's in the library
   * for streaming. A new download counts against [dailyLimit]; retrying one that failed doesn't.
   */
  suspend fun download(item: CatalogItem, dailyLimit: Int?): DownloadResult {
    val existing = dao.getItem(item.key)
    if (existing != null) return downloadExisting(existing, dailyLimit)
    if (dailyLimit != null && !quota.tryUse(item.providerId, dailyLimit)) {
      return DownloadResult.LimitReached(quota.status(item.providerId, dailyLimit))
    }
    dao.insert(
      LibraryItem(
        key = item.key,
        providerId = item.providerId,
        remoteId = item.remoteId,
        title = item.title,
        kind = item.kind,
        description = item.description,
        status = DownloadStatus.QUEUED,
        localDir = itemDir(item.providerId, item.remoteId).path,
        addedAt = System.currentTimeMillis(),
      ),
    )
    enqueue(item.key)
    return DownloadResult.Queued
  }

  /** Downloads a library item that is only streamed so far, or retries a failed download. */
  suspend fun download(key: String, dailyLimit: Int?): DownloadResult {
    val existing = dao.getItem(key) ?: return DownloadResult.Queued
    return downloadExisting(existing, dailyLimit)
  }

  private suspend fun downloadExisting(existing: LibraryItem, dailyLimit: Int?): DownloadResult {
    when (existing.status) {
      DownloadStatus.FAILED -> retry(existing.key)
      DownloadStatus.ONLINE -> {
        if (dailyLimit != null && !quota.tryUse(existing.providerId, dailyLimit)) {
          return DownloadResult.LimitReached(quota.status(existing.providerId, dailyLimit))
        }
        retry(existing.key)
      }
      else -> {}
    }
    return DownloadResult.Queued
  }

  /**
   * Adds [item] to the library without downloading it: its audio files become tracks that play
   * straight from [provider]. Zips can't be streamed, so they're left out. Audiobook files are
   * split into their chapters, read from a few byte ranges of each file.
   */
  suspend fun addForStreaming(item: CatalogItem, provider: CatalogProvider): StreamResult {
    dao.get(item.key)?.let { existing ->
      if (existing.item.inLibrary) return StreamResult.AlreadyInLibrary
      // Streamed before: it joins the library with its listening progress.
      dao.addToLibrary(item.key, System.currentTimeMillis())
      val count = if (existing.tracks.isEmpty()) reloadStreaming(item.key, provider) ?: 0 else existing.tracks.size
      return StreamResult.Added(count, 0)
    }
    val (count, archives) = insertStreaming(item, provider, inLibrary = true) ?: return StreamResult.AlreadyInLibrary
    return if (count == 0) StreamResult.NothingToStream(archives) else StreamResult.Added(count, archives)
  }

  /**
   * Gets [item] ready to stream without adding it to the library: its tracks are kept (hidden from
   * the library) so the player can resume it, and it can still be added later. A title already
   * there, in the library or not, is used as it is.
   */
  suspend fun prepareStream(item: CatalogItem, provider: CatalogProvider): StreamResult {
    forgetStaleStreams(keep = item.key)
    dao.get(item.key)?.let { existing ->
      if (existing.playable) return StreamResult.Ready(0)
      if (existing.item.status != DownloadStatus.ONLINE) return StreamResult.NotPlayableYet
      // Left without tracks: read its files again.
      val count = reloadStreaming(item.key, provider) ?: 0
      return if (count > 0) StreamResult.Ready(0) else StreamResult.NothingToStream(0)
    }
    val (count, archives) = insertStreaming(item, provider, inLibrary = false) ?: return StreamResult.Ready(0)
    return if (count == 0) StreamResult.NothingToStream(archives) else StreamResult.Ready(archives)
  }

  /** Streamed-only titles are forgotten, progress and all, after a month without being played. */
  private suspend fun forgetStaleStreams(keep: String) {
    val before = System.currentTimeMillis() - STREAM_ONLY_KEEP_MS
    dao.staleStreamOnly(keep, before).forEach { delete(it.key) }
  }

  /**
   * Reads [item]'s files and stores it as a streamed title. Returns its track count (0 when nothing
   * can be streamed, and then nothing is stored) and how many zips were left out, or null when
   * it was added meanwhile.
   */
  private suspend fun insertStreaming(item: CatalogItem, provider: CatalogProvider, inLibrary: Boolean): Pair<Int, Int>? {
    val (tracks, archives) = streamTracks(item.key, item.remoteId, provider)
    if (tracks.isEmpty()) return 0 to archives
    // The title and its tracks go in together, only once every file has been looked at. Adding the
    // title first left it empty in the library while chapters were read, and for good if that was
    // interrupted.
    if (dao.getItem(item.key) != null) return null
    dao.insertWithTracks(
      LibraryItem(
        key = item.key,
        providerId = item.providerId,
        remoteId = item.remoteId,
        title = item.title,
        kind = item.kind,
        description = item.description,
        status = DownloadStatus.ONLINE,
        localDir = itemDir(item.providerId, item.remoteId).path,
        addedAt = System.currentTimeMillis(),
        inLibrary = inLibrary,
      ),
      tracks,
    )
    return tracks.size to archives
  }

  /**
   * Reads a streamed title's files from its provider again, keeping listening progress for files
   * that are still there. Repairs titles that were left without tracks, and picks up files added to
   * the folder since. Returns the number of tracks, or null when the title isn't streamed.
   */
  suspend fun reloadStreaming(key: String, provider: CatalogProvider): Int? {
    val entry = dao.get(key) ?: return null
    if (entry.item.status != DownloadStatus.ONLINE) return null
    val (scanned, _) = streamTracks(key, entry.item.remoteId, provider)
    if (scanned.isEmpty()) return 0
    val oldByPath = entry.tracks.associateBy { it.relativePath to it.startMs }
    val tracks = scanned.map { track ->
      val previous = oldByPath[track.relativePath to track.startMs]
      track.copy(
        positionMs = previous?.positionMs ?: 0,
        completed = previous?.completed ?: false,
        durationMs = track.durationMs.takeIf { it > 0 } ?: previous?.durationMs ?: 0,
      )
    }
    dao.replaceTracks(key, tracks)
    val current = entry.tracks.firstOrNull { it.index == entry.item.currentTrackIndex }
    val newIndex = current?.let { c -> tracks.firstOrNull { it.relativePath == c.relativePath && it.startMs == c.startMs }?.index } ?: 0
    if (newIndex != entry.item.currentTrackIndex) dao.setCurrentTrack(key, newIndex)
    return tracks.size
  }

  /**
   * Checks [provider]'s folder titles in the library for new files: a streamed one gets them as
   * tracks, and a downloaded one, when [downloadNew], downloads only the files it doesn't have yet.
   */
  suspend fun refreshFolderTitles(provider: FolderProvider, downloadNew: Boolean): FolderRefresh {
    val titles = dao.observeAll().first().filter {
      it.item.providerId == provider.id && provider.folderIdOf(it.item.remoteId) != null
    }
    var newFiles = 0
    var failed = 0
    val updated = mutableListOf<String>()
    for (entry in titles) {
      try {
        val found = when (entry.item.status) {
          DownloadStatus.ONLINE -> {
            val before = entry.tracks.mapTo(HashSet()) { it.relativePath }
            reloadStreaming(entry.item.key, provider)
            dao.get(entry.item.key)?.tracks.orEmpty().map { it.relativePath }.distinct().count { it !in before }
          }
          DownloadStatus.COMPLETED -> if (downloadNew) {
            val dir = File(entry.item.localDir)
            val missing = provider.files(entry.item.remoteId).orEmpty().count { !File(dir, it.relativePath).exists() }
            if (missing > 0) retry(entry.item.key)
            missing
          } else {
            0
          }
          else -> 0
        }
        if (found > 0) {
          newFiles += found
          updated += entry.item.title
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        failed++
      }
    }
    return FolderRefresh(newFiles, updated, checked = titles.size, failed = failed)
  }

  /** The tracks [remoteId] streams as, and how many zips were left out. */
  private suspend fun streamTracks(itemKey: String, remoteId: String, provider: CatalogProvider): Pair<List<Track>, Int> {
    val files = provider.files(remoteId) ?: return emptyList<Track>() to 0
    val archives = files.count { MediaInstaller.isArchiveName(it.relativePath) }
    val audio = files
      .filter { MediaInstaller.isAudioName(it.relativePath) && provider.streamUrl(it.id) != null }
      .sortedWith(compareBy(NaturalOrder) { it.relativePath })
    if (audio.isEmpty()) return emptyList<Track>() to archives
    val infos = coroutineScope {
      val permits = Semaphore(4)
      audio.map { file ->
        async {
          val url = provider.streamUrl(file.id)
          if (url != null && Mp4Chapters.isMp4Name(file.relativePath)) {
            permits.withPermit { chapters.readRemote(url) }
          } else {
            null
          }
        }
      }.awaitAll()
    }
    val tracks = mutableListOf<Track>()
    audio.forEachIndexed { i, file ->
      val info = infos[i]
      tracks += MediaInstaller.tracksForFile(
        itemKey = itemKey,
        firstIndex = tracks.size,
        relativePath = file.relativePath,
        // What the file itself says, else what the provider says; otherwise unknown until played,
        // and the player fills it in then.
        durationMs = info?.durationMs?.takeIf { it > 0 } ?: file.durationMs,
        chapters = info?.chapters.orEmpty(),
        remoteFileId = file.id,
      )
    }
    return tracks to archives
  }

  /**
   * Stops a download, or removes downloaded files, of an item that can be streamed: it stays in the
   * library with its listening progress. Items that can't be streamed are deleted instead.
   */
  suspend fun removeDownload(key: String) {
    val entry = dao.get(key) ?: return
    if (!entry.streamable) return delete(key)
    runCatching { workManager.cancelUniqueWork(workName(key)).result.await() }
    dao.setStatus(key, DownloadStatus.ONLINE)
    dao.setProgress(key, 0, -1)
    withContext(Dispatchers.IO) { File(entry.item.localDir).deleteRecursively() }
  }

  /** Starts the download again. A downloaded title is kept, so one only streamed joins the library. */
  suspend fun retry(key: String) {
    dao.addToLibrary(key, System.currentTimeMillis())
    dao.setStatus(key, DownloadStatus.QUEUED)
    enqueue(key)
  }

  /** Re-queues downloads that were interrupted, e.g. by the app being killed. */
  suspend fun resumePending() {
    dao.pending().forEach { enqueue(it.key, ExistingWorkPolicy.KEEP) }
  }

  /** Removes the item, cancelling any download and deleting its files. */
  suspend fun delete(key: String) {
    val item = dao.getItem(key) ?: return
    runCatching { workManager.cancelUniqueWork(workName(key)).result.await() }
    dao.delete(key)
    withContext(Dispatchers.IO) { File(item.localDir).deleteRecursively() }
  }

  /**
   * Adds a title that was only streamed to the library. One whose files AudioFlix may read only for
   * now (a file another app opened in it) is copied in instead, so it still plays later; returns
   * true then.
   */
  suspend fun addToLibrary(key: String): Boolean {
    val item = dao.getItem(key) ?: return false
    val provider = runCatching { providers[item.providerId] }.getOrNull()
    if (item.status == DownloadStatus.ONLINE && provider != null && !provider.keepsAccess(item.remoteId)) {
      retry(key)
      return true
    }
    dao.addToLibrary(key, System.currentTimeMillis())
    return false
  }

  /**
   * Adds a zip of audio that another app opened in AudioFlix: it's copied in from [open], checked,
   * unpacked and added to the library, ready to play. Nothing is kept when the check fails.
   */
  suspend fun importArchive(item: CatalogItem, open: () -> InputStream): ImportResult = importLock.withLock {
    dao.getItem(item.key)?.let { existing ->
      if (existing.status != DownloadStatus.FAILED) {
        if (!existing.inLibrary) dao.addToLibrary(item.key, System.currentTimeMillis())
        return@withLock ImportResult.AlreadyInLibrary
      }
      delete(item.key)
    }
    val dir = itemDir(item.providerId, item.remoteId)
    withContext(Dispatchers.IO) {
      try {
        dir.deleteRecursively()
        dir.mkdirs()
        val part = File(dir, MediaInstaller.PART_FILE)
        open().use { input -> part.outputStream().use { input.copyTo(it, 64 * 1024) } }
        val check = MediaInstaller.inspectArchive(part)
        if (check !is ArchiveCheck.Playable) {
          dir.deleteRecursively()
          return@withContext ImportResult.Rejected(check)
        }
        MediaInstaller.install(part, dir, fileName = null, fallbackTitle = item.title)
        val tracks = MediaInstaller.scanTracks(dir, item.key)
        if (tracks.isEmpty()) {
          dir.deleteRecursively()
          return@withContext ImportResult.Rejected(ArchiveCheck.NoAudio(0))
        }
        val severalFiles = tracks.distinctBy { it.relativePath }.size > 1
        dao.insertWithTracks(
          LibraryItem(
            key = item.key,
            providerId = item.providerId,
            remoteId = item.remoteId,
            title = item.title,
            kind = item.kind ?: if (severalFiles) MediaKind.SHOW else MediaKind.MOVIE,
            description = item.description,
            status = DownloadStatus.COMPLETED,
            localDir = dir.path,
            addedAt = System.currentTimeMillis(),
          ),
          tracks,
        )
        ImportResult.Added(tracks.size)
      } catch (t: Throwable) {
        dir.deleteRecursively()
        throw t
      }
    }
  }

  private val importLock = Mutex()

  suspend fun setFinished(key: String, finished: Boolean) {
    dao.setFinished(key, finished)
    dao.setAllTracksCompleted(key, finished)
    if (!finished) dao.setPlayed(key, 0, System.currentTimeMillis())
  }

  suspend fun setTrackCompleted(key: String, index: Int, completed: Boolean) {
    dao.setTrackCompleted(key, index, completed, 0)
    if (!completed) dao.setFinished(key, false)
  }

  // Playback progress, written by the playback service.

  suspend fun savePosition(key: String, index: Int, positionMs: Long, durationMs: Long) {
    if (durationMs > 0) dao.fillTrackDuration(key, index, durationMs)
    dao.setTrackPosition(key, index, positionMs)
    dao.setPlayed(key, index, System.currentTimeMillis())
  }

  suspend fun completeTrack(key: String, index: Int, isLast: Boolean) {
    dao.setTrackCompleted(key, index, true, 0)
    if (isLast) {
      dao.setFinished(key, true)
    } else {
      dao.setPlayed(key, index + 1, System.currentTimeMillis())
    }
  }

  private fun enqueue(key: String, policy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE) {
    // Keys are "<providerId>:<remoteId>". Copying from a phone folder needs no network at all.
    val needsNetwork = runCatching { providers[key.substringBefore(':')].needsNetwork }.getOrDefault(true)
    val network = when {
      !needsNetwork -> NetworkType.NOT_REQUIRED
      settings.wifiOnly.value -> NetworkType.UNMETERED
      else -> NetworkType.CONNECTED
    }
    val request = OneTimeWorkRequestBuilder<DownloadWorker>()
      .setInputData(workDataOf(DownloadWorker.KEY_ITEM to key))
      .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
      .addTag(DownloadWorker.TAG)
      .build()
    workManager.enqueueUniqueWork(workName(key), policy, request)
  }

  private fun workName(key: String) = "download:$key"

  private fun itemDir(providerId: String, remoteId: String): File {
    val base = context.getExternalFilesDir(null) ?: context.filesDir
    return File(base, "library/$providerId/${dirName(remoteId)}")
  }

  /**
   * [remoteId] as one directory name. Ids that hold a whole web address can be longer than a file
   * system allows, so those are cut short and told apart by a hash of the whole id.
   */
  private fun dirName(remoteId: String): String =
    if (remoteId.length <= MAX_DIR_NAME) remoteId
    else remoteId.take(MAX_DIR_NAME - 9) + "-" + Integer.toHexString(remoteId.hashCode())
}

private const val MAX_DIR_NAME = 120

private const val STREAM_ONLY_KEEP_MS = 30L * 24 * 60 * 60 * 1000
