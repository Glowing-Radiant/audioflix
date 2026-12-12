package app.audioflix.provider.podcast

import java.time.OffsetDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl

/**
 * A podcast a directory search found. [appleId] is Apple's id for it, when the search was Apple's:
 * it lets AudioFlix list the latest episodes from Apple when the podcast's own feed can't be read.
 */
data class FoundPodcast(
  val title: String,
  val author: String?,
  val feedUrl: HttpUrl,
  val episodeCount: Int?,
  val description: String? = null,
  val appleId: Long? = null,
)

/**
 * Reads the answers of the podcast directories AudioFlix searches. None needs a key:
 * - Apple's search (itunes.apple.com/search), the main one, which allows about 20 requests a
 *   minute. Its lookup also lists a podcast's latest 200 episodes.
 * - fyyd.de, a smaller independent directory, for when Apple's search fails.
 */
object PodcastDirectory {
  private val json = Json { ignoreUnknownKeys = true }

  /** Podcasts from Apple's search. Ones without a feed address (Apple-only shows) are left out. */
  fun parseAppleSearch(body: String): List<FoundPodcast> =
    results(body).filter { (it.string("kind") ?: "podcast") == "podcast" }.mapNotNull { r ->
      val feed = FeedParser.secureUrl(r.string("feedUrl")) ?: return@mapNotNull null
      FoundPodcast(
        title = r.string("collectionName") ?: r.string("trackName") ?: return@mapNotNull null,
        author = r.string("artistName"),
        feedUrl = feed,
        episodeCount = r.long("trackCount")?.toInt(),
        appleId = r.long("collectionId"),
      )
    }

  /** One podcast of an Apple chart: Apple's id for it, with what the chart says of it. */
  data class ChartEntry(val appleId: Long, val title: String, val summary: String?)

  /**
   * An Apple chart (itunes.apple.com/{country}/rss/toppodcasts/…/json), best first. It has no feed
   * addresses: those come from a lookup of the ids, which [parseAppleSearch] reads.
   */
  fun parseAppleChart(body: String): List<ChartEntry> {
    val feed = json.parseToJsonElement(body).jsonObject["feed"] as? JsonObject ?: return emptyList()
    // A chart of one podcast has an object here rather than a list.
    val entries = when (val entry = feed["entry"]) {
      is JsonArray -> entry.mapNotNull { it as? JsonObject }
      is JsonObject -> listOf(entry)
      else -> emptyList()
    }
    return entries.mapNotNull { e ->
      val id = ((e["id"] as? JsonObject)?.get("attributes") as? JsonObject)?.long("im:id") ?: return@mapNotNull null
      ChartEntry(
        appleId = id,
        title = (e["im:name"] as? JsonObject)?.string("label") ?: return@mapNotNull null,
        summary = FeedParser.htmlToText((e["summary"] as? JsonObject)?.string("label")),
      )
    }
  }

  /** Podcasts from fyyd's search, and from its lists of popular podcasts, which have the same shape. */
  fun parseFyydSearch(body: String): List<FoundPodcast> {
    val data = json.parseToJsonElement(body).jsonObject["data"] as? JsonArray ?: return emptyList()
    return data.mapNotNull { element ->
      val r = element as? JsonObject ?: return@mapNotNull null
      val feed = FeedParser.secureUrl(r.string("xmlURL")) ?: return@mapNotNull null
      FoundPodcast(
        title = r.string("title") ?: return@mapNotNull null,
        author = r.string("author"),
        feedUrl = feed,
        episodeCount = r.long("episode_count")?.toInt(),
        description = FeedParser.htmlToText(r.string("description")),
      )
    }
  }

  /**
   * A podcast and its latest episodes from Apple's lookup, used when the podcast's own feed can't
   * be read. Null when Apple doesn't know the podcast.
   */
  fun parseAppleEpisodes(body: String): PodcastFeed? {
    val results = results(body)
    val podcast = results.firstOrNull { it.string("kind") == "podcast" } ?: return null
    val episodes = results.filter { it.string("kind") == "podcast-episode" }.mapNotNull { r ->
      val url = FeedParser.secureUrl(r.string("episodeUrl")) ?: return@mapNotNull null
      Episode(
        guid = r.string("episodeGuid") ?: url.toString(),
        title = r.string("trackName") ?: "Episode",
        description = FeedParser.htmlToText(r.string("description") ?: r.string("shortDescription")),
        publishedAt = r.string("releaseDate")?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() },
        durationMs = r.long("trackTimeMillis") ?: 0,
        audioUrl = url,
        extension = FeedParser.audioExtension(url, r.string("episodeContentType")?.takeIf { it.contains('/') }),
      )
    }
    return PodcastFeed(
      title = podcast.string("collectionName") ?: "Podcast",
      author = podcast.string("artistName"),
      description = null,
      episodes = episodes.distinctBy { it.guid },
    )
  }

  private fun results(body: String): List<JsonObject> =
    (json.parseToJsonElement(body).jsonObject["results"]?.jsonArray ?: JsonArray(emptyList()))
      .mapNotNull { it as? JsonObject }

  private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

  private fun JsonObject.long(key: String): Long? =
    (this[key] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toDoubleOrNull()?.toLong() }
}
