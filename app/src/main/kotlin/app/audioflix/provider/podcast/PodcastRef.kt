package app.audioflix.provider.podcast

import java.util.Base64
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * How podcasts and their episodes are named. Each part is Base64url-encoded, so an id can also be
 * part of a directory name on the phone.
 *
 * - A podcast (a folder) is its feed address.
 * - An episode, as listed, is its podcast and the episode's guid from the feed, joined by "~". The
 *   guid stays the same when a podcast host changes the episode's audio address (tracking prefixes
 *   come and go), so a library title made of it keeps working.
 * - A file is the audio's own address, so it can be streamed and downloaded without reading the
 *   feed again.
 *
 * A library title's remote id is "feed-" plus a podcast id, or "ep-" plus an episode id.
 */
object PodcastRef {
  private const val FEED_PREFIX = "feed-"
  private const val EPISODE_PREFIX = "ep-"
  private const val SEPARATOR = '~'

  fun podcastId(feedUrl: HttpUrl): String = encode(feedUrl.toString())

  fun feedUrl(podcastId: String): HttpUrl? = decode(podcastId)?.toHttpUrlOrNull()

  fun episodeId(podcastId: String, guid: String): String = podcastId + SEPARATOR + encode(guid)

  /** The podcast and guid an episode id is made of, or null when it isn't one. */
  fun parseEpisode(episodeId: String): Pair<String, String>? {
    val podcast = episodeId.substringBefore(SEPARATOR, "")
    val guid = decode(episodeId.substringAfter(SEPARATOR, ""))
    return if (podcast.isEmpty() || guid.isNullOrEmpty()) null else podcast to guid
  }

  fun fileId(audioUrl: HttpUrl): String = encode(audioUrl.toString())

  fun audioUrl(fileId: String): HttpUrl? = decode(fileId)?.toHttpUrlOrNull()

  fun podcastRemoteId(podcastId: String) = FEED_PREFIX + podcastId

  fun episodeRemoteId(episodeId: String) = EPISODE_PREFIX + episodeId

  /** The podcast a library title is, or null when it's a single episode (or not a podcast title). */
  fun podcastOf(remoteId: String): String? = remoteId.takeIf { it.startsWith(FEED_PREFIX) }?.removePrefix(FEED_PREFIX)

  /** The episode a library title is, or null when it's a whole podcast (or not a podcast title). */
  fun episodeOf(remoteId: String): String? =
    remoteId.takeIf { it.startsWith(EPISODE_PREFIX) }?.removePrefix(EPISODE_PREFIX)

  private fun encode(text: String): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray(Charsets.UTF_8))

  private fun decode(id: String): String? =
    runCatching { String(Base64.getUrlDecoder().decode(id), Charsets.UTF_8) }.getOrNull()
}
