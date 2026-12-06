package app.audioflix.ui.library

import app.audioflix.data.DownloadStatus
import app.audioflix.data.LibraryItemWithTracks
import app.audioflix.provider.MediaKind
import app.audioflix.provider.local.LocalFolderProvider
import app.audioflix.ui.formatBytes
import app.audioflix.ui.formatDuration
import app.audioflix.ui.spokenDuration
import kotlin.math.roundToInt

fun kindLabel(kind: MediaKind?): String? = when (kind) {
  MediaKind.MOVIE -> "Movie"
  MediaKind.SHOW -> "TV show"
  null -> null
}

/** One-line status for a library entry: download progress, or how far the user has listened. */
fun statusSummary(entry: LibraryItemWithTracks): String {
  val item = entry.item
  return when (item.status) {
    DownloadStatus.QUEUED -> item.error ?: "Waiting to download"
    DownloadStatus.DOWNLOADING -> if (item.totalBytes > 0) {
      "Downloading ${downloadPercent(entry)}%, ${formatBytes(item.bytesDownloaded)} of ${formatBytes(item.totalBytes)}"
    } else {
      "Downloading, ${formatBytes(item.bytesDownloaded)}"
    }
    DownloadStatus.EXTRACTING -> "Unpacking files"
    DownloadStatus.FAILED -> "Download failed: ${item.error ?: "unknown error"}"
    DownloadStatus.COMPLETED, DownloadStatus.ONLINE -> listeningSummary(entry)
  }
}

/** How far the user has listened: "Streaming, 9 tracks, 40% listened, up to track 4". */
fun listeningSummary(entry: LibraryItemWithTracks): String {
  val item = entry.item
  val count = entry.tracks.size
  val parts = mutableListOf<String>()
  if (item.status == DownloadStatus.ONLINE) parts += if (item.providerId == LocalFolderProvider.ID) "Plays from phone folder" else "Streaming"
  if (count > 1) parts += "$count ${entry.trackNoun}s"
  parts += when {
    item.finished -> "Finished"
    entry.listenedMs <= 0 -> "Not started"
    // A stream with no known length has a start but no percentage yet.
    entry.totalDurationMs <= 0 -> "In progress"
    else -> "${(entry.listenedFraction * 100).roundToInt().coerceIn(1, 99)}% listened"
  }
  if (count > 1 && !item.finished && entry.listenedMs > 0) {
    parts += "up to ${entry.trackNoun} ${item.currentTrackIndex + 1}"
  }
  return parts.joinToString(", ")
}

fun downloadPercent(entry: LibraryItemWithTracks): Int {
  val item = entry.item
  return if (item.totalBytes > 0) (item.bytesDownloaded * 100 / item.totalBytes).toInt().coerceIn(0, 100) else 0
}

/** A short note on where a title stands in the library, for rows in Browse. */
fun libraryStatusLabel(entry: LibraryItemWithTracks): String {
  val item = entry.item
  return when (item.status) {
    DownloadStatus.COMPLETED -> "In library"
    DownloadStatus.ONLINE ->
      if (item.providerId == LocalFolderProvider.ID) "In library, plays from folder" else "In library, streaming"
    DownloadStatus.QUEUED -> "Waiting to download"
    DownloadStatus.DOWNLOADING ->
      if (item.totalBytes > 0) "Downloading ${downloadPercent(entry)}%" else "Downloading"
    DownloadStatus.EXTRACTING -> "Unpacking"
    DownloadStatus.FAILED -> "Download failed"
  }
}

/** Where a Continue watching entry picks up: "Episode 3 of 10, 42% listened". */
fun continueSummary(entry: LibraryItemWithTracks, percent: Int): String {
  val parts = mutableListOf<String>()
  if (entry.tracks.size > 1) {
    parts += "${entry.trackNoun.replaceFirstChar(Char::uppercase)} ${currentTrackNumber(entry)} of ${entry.tracks.size}"
  }
  parts += "$percent% listened"
  val track = entry.sortedTracks.getOrNull(entry.item.currentTrackIndex)
  if (entry.tracks.size == 1 && track != null && track.positionMs > 0 && track.durationMs > 0) {
    parts += "${formatDuration(track.positionMs)} of ${formatDuration(track.durationMs)}"
  }
  return parts.joinToString(", ")
}

/** The same, with durations in words, for screen readers. */
fun spokenContinueSummary(entry: LibraryItemWithTracks, percent: Int): String {
  val parts = mutableListOf<String>()
  if (entry.tracks.size > 1) {
    parts += "${entry.trackNoun.replaceFirstChar(Char::uppercase)} ${currentTrackNumber(entry)} of ${entry.tracks.size}"
  }
  parts += "$percent percent listened"
  val track = entry.sortedTracks.getOrNull(entry.item.currentTrackIndex)
  if (entry.tracks.size == 1 && track != null && track.positionMs > 0 && track.durationMs > 0) {
    parts += "${spokenDuration(track.positionMs)} of ${spokenDuration(track.durationMs)}"
  }
  return parts.joinToString(", ")
}

private fun currentTrackNumber(entry: LibraryItemWithTracks): Int =
  entry.item.currentTrackIndex.coerceIn(0, (entry.tracks.size - 1).coerceAtLeast(0)) + 1
