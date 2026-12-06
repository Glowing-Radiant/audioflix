package app.audioflix.data

import app.audioflix.provider.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinueWatchingTest {
  /** A library title with [tracks], which are re-keyed to it. */
  private fun entry(
    key: String,
    tracks: List<Track>,
    status: DownloadStatus = DownloadStatus.COMPLETED,
    finished: Boolean = false,
    lastPlayedAt: Long? = 1L,
    currentTrackIndex: Int = 0,
    inLibrary: Boolean = true,
  ) = LibraryItemWithTracks(
    LibraryItem(
      key = key,
      providerId = "test",
      remoteId = key,
      title = key,
      kind = MediaKind.MOVIE,
      description = null,
      status = status,
      localDir = "/tmp/$key",
      addedAt = 0,
      lastPlayedAt = lastPlayedAt,
      currentTrackIndex = currentTrackIndex,
      finished = finished,
      inLibrary = inLibrary,
    ),
    tracks.map { it.copy(itemKey = key) },
  )

  private fun track(
    index: Int,
    durationMs: Long,
    positionMs: Long = 0,
    completed: Boolean = false,
    remoteFileId: String? = null,
  ) = Track(
    itemKey = "unkeyed",
    index = index,
    title = "Track ${index + 1}",
    relativePath = "track$index.mp3",
    durationMs = durationMs,
    positionMs = positionMs,
    completed = completed,
    remoteFileId = remoteFileId,
  )

  @Test fun listsStartedTitlesMostRecentlyPlayedFirst() {
    val older = entry("older", listOf(track(0, 1_000, 500)), lastPlayedAt = 100)
    val newer = entry("newer", listOf(track(0, 1_000, 500)), lastPlayedAt = 300)
    val neverPlayed = entry("never", listOf(track(0, 1_000)), lastPlayedAt = null)

    val shelf = ContinueWatching.from(listOf(older, newer, neverPlayed))

    assertEquals(listOf("newer", "older"), shelf.map { it.entry.item.key })
  }

  @Test fun leavesOutFinishedTitles() {
    val finished = entry("finished", listOf(track(0, 1_000, 400)), finished = true)

    assertTrue(ContinueWatching.from(listOf(finished)).isEmpty())
  }

  @Test fun leavesOutTitlesWhoseEveryTrackIsPlayed() {
    val played = entry(
      "played",
      listOf(track(0, 1_000, completed = true), track(1, 1_000, completed = true)),
    )

    assertFalse(ContinueWatching.inProgress(played))
    assertTrue(ContinueWatching.from(listOf(played)).isEmpty())
  }

  @Test fun leavesOutTitlesThatWereNeverStarted() {
    val notStarted = entry("new", listOf(track(0, 1_000)))

    assertFalse(ContinueWatching.inProgress(notStarted))
  }

  @Test fun leavesOutTitlesThatCannotBePlayedButKeepsTheirProgress() {
    val unavailable = entry(
      "failed",
      listOf(track(0, 1_000, positionMs = 500)),
      status = DownloadStatus.FAILED,
    )

    assertFalse(ContinueWatching.inProgress(unavailable))
    assertTrue(ContinueWatching.from(listOf(unavailable)).isEmpty())
    // The history is still there, ready for when the title can be played again.
    assertEquals(500L, unavailable.listenedMs)
    assertEquals(500L, unavailable.sortedTracks.single().positionMs)
  }

  @Test fun countsAStreamWithNoKnownLengthAsProgress() {
    val stream = entry(
      "stream",
      listOf(
        track(0, 0, completed = true, remoteFileId = "file-0"),
        track(1, 0, positionMs = 2 * 60_000, remoteFileId = "file-1"),
      ),
      status = DownloadStatus.ONLINE,
      currentTrackIndex = 1,
    )

    assertTrue(ContinueWatching.inProgress(stream))
    assertEquals(50, ContinueWatching.percent(stream))
  }

  @Test fun percentUsesTimeListenedWhenEveryDurationIsKnown() {
    val movie = entry("movie", listOf(track(0, 100_000, positionMs = 25_000)))

    assertEquals(25, ContinueWatching.percent(movie))
  }

  @Test fun percentFallsBackToWholeTracksWhenDurationsAreUnknown() {
    val show = entry(
      "show",
      listOf(
        track(0, 0, completed = true),
        track(1, 0, completed = true),
        track(2, 0, positionMs = 5_000),
        track(3, 0),
      ),
      currentTrackIndex = 2,
    )

    assertEquals(50, ContinueWatching.percent(show))
  }

  @Test fun displayPercentStaysBetweenOneAndNinetyNine() {
    val barelyStarted = entry("barely", listOf(track(0, 1_000, positionMs = 1)))
    val nearlyDone = entry(
      "almost",
      listOf(track(0, 1_000, completed = true), track(1, 1_000, positionMs = 999)),
    )

    assertEquals(1, ContinueWatching.displayPercent(barelyStarted))
    assertEquals(99, ContinueWatching.displayPercent(nearlyDone))
  }

  @Test fun listenedTimeIncludesUnknownLengthStreams() {
    val stream = entry(
      "stream",
      listOf(track(0, 0, positionMs = 12_000, remoteFileId = "file")),
      status = DownloadStatus.ONLINE,
    )

    assertEquals(12_000L, stream.listenedMs)
  }
}
