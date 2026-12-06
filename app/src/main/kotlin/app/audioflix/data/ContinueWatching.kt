package app.audioflix.data

import kotlin.math.roundToInt

/** A title to carry on with, and how far the user got, as a whole percentage. */
data class ContinueEntry(
  val entry: LibraryItemWithTracks,
  /** 1 to 99: content at 100% is finished and leaves the shelf. */
  val percent: Int,
)

/**
 * "Continue watching": the titles the user has started but not finished, worked out from the
 * progress the player already saves on every track. Nothing extra is stored, so progress survives
 * restarts as it always has.
 *
 * A title that can't be played right now (a download that failed, or files that are gone) isn't
 * offered, but its progress is kept: it comes back if the title does. Content that is finished, or
 * whose every track was marked played, drops off by itself.
 */
object ContinueWatching {
  /** Titles to carry on with, most recently played first. */
  fun from(items: List<LibraryItemWithTracks>): List<ContinueEntry> = items
    .filter(::inProgress)
    .sortedByDescending { it.item.lastPlayedAt ?: it.item.addedAt }
    .map { ContinueEntry(it, displayPercent(it)) }

  fun inProgress(entry: LibraryItemWithTracks): Boolean {
    val item = entry.item
    if (!item.inLibrary || item.finished || !entry.playable) return false
    if (entry.tracks.isEmpty()) return false
    val started = entry.listenedMs > 0 || item.currentTrackIndex > 0 || entry.tracks.any { it.completed }
    // Every track marked played counts as finished even when the title itself wasn't.
    return started && entry.tracks.any { !it.completed }
  }

  /**
   * How far through the title the user is, as a whole percentage. When every duration is known
   * it's time listened over total length; otherwise (a streamed episode is often timed only once
   * it's played) it's the share of tracks behind the user, so the number still moves.
   */
  fun percent(entry: LibraryItemWithTracks): Int {
    val tracks = entry.sortedTracks
    if (tracks.isEmpty()) return 0
    val total = entry.totalDurationMs
    val percent = if (total > 0 && tracks.all { it.durationMs > 0 }) {
      entry.listenedMs.toDouble() / total * 100
    } else {
      val done = tracks.count { it.completed }
      val current = tracks.getOrNull(entry.item.currentTrackIndex)
      val inTrack = if (current != null && !current.completed && current.durationMs > 0) {
        current.positionMs.toDouble() / current.durationMs
      } else {
        0.0
      }
      (done + inTrack.coerceIn(0.0, 1.0)) / tracks.size * 100
    }
    return percent.roundToInt().coerceIn(0, 100)
  }

  /** The percentage shown on the shelf: started, but never a finished-looking 100%. */
  fun displayPercent(entry: LibraryItemWithTracks): Int = percent(entry).coerceIn(1, 99)
}
