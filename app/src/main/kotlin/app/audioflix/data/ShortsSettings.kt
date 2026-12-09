package app.audioflix.data

/** Which titles, and which parts of them, Shorts takes clips from. */
enum class ShortsSource(val label: String, val description: String) {
  ALL("All downloaded titles", "Clips from anything downloaded to this phone."),
  NOT_PLAYED("Titles you haven't played", "Only titles you haven't started yet, to find something new."),
  PLAYED("Titles you've played", "Only titles you've started or finished, to revisit them."),
  HEARD(
    "Only parts you've already heard",
    "Clips only from what you've listened to so far, so nothing is ever spoiled.",
  ),
}

/** Which kinds of titles Shorts takes clips from. */
enum class ShortsKinds(val label: String) {
  ALL("Movies, shows and everything else"),
  MOVIES("Movies only"),
  SHOWS("Shows only"),
}

/** How the Shorts feed is made and played. */
data class ShortsSettings(
  /** Shorts is opt-in: off, there's no Shorts tab and nothing is made. */
  val enabled: Boolean = false,
  val source: ShortsSource = ShortsSource.ALL,
  val kinds: ShortsKinds = ShortsKinds.ALL,
  val clipSeconds: Int = DEFAULT_CLIP_SECONDS,
  /** Never take clips from the last part of a title that isn't finished. */
  val avoidSpoilers: Boolean = true,
  /** Play the next short when one ends, rather than pausing. */
  val autoAdvance: Boolean = true,
  /** A whoosh at the start of each short. */
  val whoosh: Boolean = false,
  /** Show more of the titles listened to, and less of those skipped. */
  val learn: Boolean = true,
  /** The most space shorts may take; those heard are removed, oldest first, to stay under it. */
  val storageMb: Int = DEFAULT_STORAGE_MB,
) {
  /** The settings that decide which shorts are made; changing them replaces the shorts not yet played. */
  val feed: List<Any> get() = listOf(source, kinds, clipSeconds, avoidSpoilers, whoosh)

  companion object {
    const val DEFAULT_CLIP_SECONDS = 60
    val CLIP_CHOICES = listOf(30, 45, 60, 90, 120)

    const val DEFAULT_STORAGE_MB = 100
    val STORAGE_CHOICES = listOf(50, 100, 250, 500, 1000)
    const val MEGABYTE = 1_000_000L
  }
}
