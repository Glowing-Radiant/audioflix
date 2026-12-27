package app.audioflix.cast

/**
 * The part of a file one item of the list plays: all of it for an episode, a slice for a chapter
 * or a short. Cast devices only know whole files, so the phone keeps track of the parts.
 */
internal data class FilePart(val uri: String, val startMs: Long = 0, /** Null: to the file's end. */ val endMs: Long? = null) {
  /** How long the part is, given the file's own length (0 when unknown); null when it can't be told. */
  fun durationMs(fileDurationMs: Long): Long? {
    val end = endMs ?: fileDurationMs.takeIf { it > startMs } ?: return null
    return (end - startMs).coerceAtLeast(0)
  }

  /** Whether [next] carries on where this ends, so the device can simply play on into it. */
  fun runsInto(next: FilePart): Boolean =
    uri == next.uri && endMs != null && next.startMs in endMs - JOIN_MS..endMs + JOIN_MS

  private companion object {
    /** Chapter marks may leave a gap this small. */
    const val JOIN_MS = 500L
  }
}
