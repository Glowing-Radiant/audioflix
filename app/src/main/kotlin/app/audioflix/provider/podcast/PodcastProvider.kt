package app.audioflix.provider.podcast

import android.content.SharedPreferences
import app.audioflix.download.MediaInstaller
import app.audioflix.net.await
import app.audioflix.net.contentDispositionFileName
import app.audioflix.net.contentRangeStart
import app.audioflix.net.contentRangeTotal
import app.audioflix.provider.CatalogItem
import app.audioflix.provider.DownloadStream
import app.audioflix.provider.EntryNames
import app.audioflix.provider.FolderProvider
import app.audioflix.provider.FolderSection
import app.audioflix.provider.FolderUnavailableException
import app.audioflix.provider.InvalidLinkException
import app.audioflix.provider.LinkTarget
import app.audioflix.provider.MediaKind
import app.audioflix.provider.RemoteEntry
import app.audioflix.provider.RemoteFile
import app.audioflix.provider.RemoteFolder
import app.audioflix.provider.SavedFolder
import app.audioflix.provider.SavedFolderStore
import app.audioflix.provider.uniquePath
import java.io.IOException
import java.net.UnknownServiceException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Podcasts: found by name in Apple's podcast directory (or fyyd's, when Apple's fails), or opened by
 * their feed address. A podcast is browsed like a folder, with its episodes as the files, so an
 * episode, or the whole podcast as one title, can be streamed or downloaded. Episodes come from the
 * podcast's own RSS feed, which is complete and says how long each one is. No account or key.
 *
 * Only secure connections are used: http addresses in feeds are tried as https, which almost every
 * podcast host serves.
 *
 * [client] reads feeds and audio, [apiClient] asks the directories (it names AudioFlix honestly).
 */
class PodcastProvider(
  private val client: OkHttpClient,
  private val apiClient: OkHttpClient,
  private val prefs: SharedPreferences,
) : FolderProvider {
  override val id = ID
  override val displayName = "Podcasts"
  override val supportedKinds = emptyList<MediaKind>()
  override val requiresLogin = false
  override val account: StateFlow<String?> = MutableStateFlow(null)

  /** The listener's podcast choices: region, Featured, and checking for new episodes. */
  val settings = PodcastSettings(prefs)

  override val linkLabel = "Search podcasts or paste a feed address"
  override val linkHelp =
    "Search for a podcast by name, or paste the address of its feed or its Apple Podcasts page. " +
      "Open a podcast to stream or download its episodes, one at a time or all together. Nothing to sign in to."

  override val names = EntryNames(folder = "podcast", file = "episode", filesHeading = "Episodes")
  override val savedHeading = "Your podcasts"
  override val wholeFolderHelp =
    "Plays every episode as one title, oldest first. More options adds the podcast to your library or downloads every episode."

  override val searchable = true

  override val supportsFastDownloads = true
  override val fastDownloadsNote =
    "Episodes download over several connections at once, a piece of the file on each, which is usually " +
      "faster. If episodes of a podcast fail to download, turn this off."

  override suspend fun rangedDownloadUrl(fileId: String): String = audioUrl(fileId).toString()

  private val saved = SavedFolderStore(prefs, KEY_SAVED)
  override val savedFolders: StateFlow<List<SavedFolder>> = saved.folders

  override fun saveFolder(folder: SavedFolder) = saved.save(folder)

  override fun removeFolder(folderId: String) = saved.remove(folderId)

  // Feeds read lately, so opening a podcast and then adding an episode reads its feed once.
  private val feeds = object : LinkedHashMap<String, Pair<Long, PodcastFeed>>(8, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, PodcastFeed>>?) = size > FEED_CACHE_SIZE
  }

  private val json = Json { ignoreUnknownKeys = true }
  private val appleIdsSerializer = MapSerializer(String.serializer(), Long.serializer())

  /** Apple's ids of podcasts found in its search, by podcast id, for listing episodes from Apple when a feed fails. */
  private val appleIds: MutableMap<String, Long> =
    prefs.getString(KEY_APPLE_IDS, null)
      ?.let { runCatching { json.decodeFromString(appleIdsSerializer, it) }.getOrNull() }
      .orEmpty()
      .toMutableMap()

  override fun isLink(text: String): Boolean {
    val t = text.trim()
    if (t.startsWith("http://", ignoreCase = true) || t.startsWith("https://", ignoreCase = true)) return true
    return t.none(Char::isWhitespace) && '.' in t && '/' in t
  }

  override suspend fun searchFolders(query: String): List<RemoteEntry> = withContext(Dispatchers.IO) {
    val q = query.trim()
    if (q.isEmpty()) return@withContext emptyList()
    val found = try {
      searchApple(q).ifEmpty { runCatching { searchFyyd(q) }.getOrDefault(emptyList()) }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      // Apple's search refused or failed: fyyd's is smaller, but better than nothing.
      runCatching { searchFyyd(q) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: throw e
    }
    rememberAppleIds(found)
    found.distinctBy { it.feedUrl.toString() }.map { entryOf(it) }
  }

  /** A podcast as a folder entry: its title, with who makes it and how many episodes it has. */
  private fun entryOf(podcast: FoundPodcast, description: String? = podcast.description) = RemoteEntry(
    id = PodcastRef.podcastId(podcast.feedUrl),
    name = podcast.title,
    type = RemoteEntry.Type.FOLDER,
    description = description,
    detail = listOfNotNull(podcast.author, podcast.episodeCount?.let(::episodeCount)).joinToString(", ").ifEmpty { null },
  )

  override val hasFeatured = true

  // The last Featured page, and the choices it was made for.
  private var featuredCache: Triple<String, Long, List<FolderSection>>? = null

  /**
   * Apple's top podcasts in the chosen region, overall and in each chosen category, then fyyd's
   * popular podcasts in the chosen language. Kept for a few hours, or until the choices change.
   */
  override suspend fun featured(): List<FolderSection> = withContext(Dispatchers.IO) {
    val country = settings.storeCountry()
    val categories = PodcastSettings.CATEGORIES.filter { it.id in settings.categories.value }
    val language = settings.language.value
    val key = listOf(country, categories.joinToString(",") { it.id.toString() }, language).joinToString("|")
    synchronized(this@PodcastProvider) { featuredCache }
      ?.takeIf { it.first == key && System.currentTimeMillis() - it.second < FEATURED_CACHE_MS }
      ?.let { return@withContext it.third }

    var failure: Exception? = null
    val sections = coroutineScope {
      val permits = Semaphore(CHART_READS)
      val charts = (listOf<PodcastCategory?>(null) + categories).map { category ->
        async {
          permits.withPermit {
            try {
              category to appleChart(country, category?.id)
            } catch (e: CancellationException) {
              throw e
            } catch (e: Exception) {
              failure = failure ?: e
              category to emptyList<PodcastDirectory.ChartEntry>()
            }
          }
        }
      }
      val popular = language?.let { lang ->
        async {
          try {
            fyydPopular(lang)
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            failure = failure ?: e
            emptyList()
          }
        }
      }
      val read = charts.awaitAll()
      val found = try {
        appleLookup(read.flatMap { (_, entries) -> entries.map { it.appleId } }.distinct(), country)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        failure = failure ?: e
        emptyMap()
      }
      rememberAppleIds(found.values.toList())
      val region = PodcastSettings.regionName(country)
      val chartSections = read.mapNotNull { (category, entries) ->
        val podcasts = entries.mapNotNull { e -> found[e.appleId]?.let { entryOf(it, e.summary) } }
        if (podcasts.isEmpty()) null
        else FolderSection(if (category == null) "Top podcasts in $region" else "Top in ${category.name}", podcasts)
      }
      val popularSection = popular?.await()?.takeIf { it.isNotEmpty() }?.let {
        FolderSection("Popular in ${PodcastSettings.languageName(language.orEmpty())}", it.map { p -> entryOf(p) })
      }
      chartSections + listOfNotNull(popularSection)
    }
    if (sections.isEmpty()) failure?.let { throw it }
    synchronized(this@PodcastProvider) { featuredCache = Triple(key, System.currentTimeMillis(), sections) }
    sections
  }

  private suspend fun appleChart(country: String, genre: Int?): List<PodcastDirectory.ChartEntry> {
    val path = "https://itunes.apple.com/$country/rss/toppodcasts/limit=$CHART_SIZE" + (genre?.let { "/genre=$it" } ?: "") + "/json"
    val body = apiClient.newCall(Request.Builder().url(path).build()).await().use { response ->
      if (!response.isSuccessful) throw IOException("Apple's podcast charts returned HTTP ${response.code}")
      response.body?.string().orEmpty()
    }
    return PodcastDirectory.parseAppleChart(body)
  }

  /** Feed addresses and details of Apple's podcasts [ids], by id, a few lookups at most. */
  private suspend fun appleLookup(ids: List<Long>, country: String): Map<Long, FoundPodcast> {
    val found = HashMap<Long, FoundPodcast>()
    for (chunk in ids.chunked(LOOKUP_SIZE)) {
      val url = "https://itunes.apple.com/lookup".toHttpUrl().newBuilder()
        .addQueryParameter("id", chunk.joinToString(","))
        .addQueryParameter("entity", "podcast")
        .addQueryParameter("country", country)
        .build()
      val body = apiClient.newCall(Request.Builder().url(url).build()).await().use { response ->
        if (response.code == 403 || response.code == 429) {
          throw IOException("Apple's podcast directory is busy. Wait a minute and try again.")
        }
        if (!response.isSuccessful) throw IOException("Apple's podcast directory returned HTTP ${response.code}")
        response.body?.string().orEmpty()
      }
      PodcastDirectory.parseAppleSearch(body).forEach { p -> p.appleId?.let { found[it] = p } }
    }
    return found
  }

  private suspend fun fyydPopular(language: String): List<FoundPodcast> {
    val url = "https://api.fyyd.de/0.2/feature/podcast/hot".toHttpUrl().newBuilder()
      .addQueryParameter("language", language)
      .addQueryParameter("count", CHART_SIZE.toString())
      .build()
    val body = apiClient.newCall(Request.Builder().url(url).build()).await().use { response ->
      if (!response.isSuccessful) throw IOException("fyyd returned HTTP ${response.code}")
      response.body?.string().orEmpty()
    }
    return PodcastDirectory.parseFyydSearch(body)
  }

  private suspend fun searchApple(query: String): List<FoundPodcast> {
    val url = "https://itunes.apple.com/search".toHttpUrl().newBuilder()
      .addQueryParameter("media", "podcast")
      .addQueryParameter("entity", "podcast")
      .addQueryParameter("limit", SEARCH_LIMIT.toString())
      .addQueryParameter("country", settings.storeCountry())
      .addQueryParameter("term", query)
      .build()
    val body = apiClient.newCall(Request.Builder().url(url).build()).await().use { response ->
      when {
        response.code == 403 || response.code == 429 ->
          throw IOException("Apple's podcast search is busy. Wait a minute and try again.")
        !response.isSuccessful -> throw IOException("Apple's podcast search returned HTTP ${response.code}")
      }
      response.body?.string().orEmpty()
    }
    return PodcastDirectory.parseAppleSearch(body)
  }

  private suspend fun searchFyyd(query: String): List<FoundPodcast> {
    val url = "https://api.fyyd.de/0.2/search/podcast".toHttpUrl().newBuilder()
      .addQueryParameter("title", query)
      .addQueryParameter("count", SEARCH_LIMIT.toString())
      .build()
    val body = apiClient.newCall(Request.Builder().url(url).build()).await().use { response ->
      if (!response.isSuccessful) throw IOException("fyyd's podcast search returned HTTP ${response.code}")
      response.body?.string().orEmpty()
    }
    return PodcastDirectory.parseFyydSearch(body)
  }

  private fun rememberAppleIds(found: List<FoundPodcast>) {
    val added = found.mapNotNull { p -> p.appleId?.let { PodcastRef.podcastId(p.feedUrl) to it } }
    if (added.isEmpty()) return
    synchronized(appleIds) {
      added.forEach { (podcastId, appleId) -> appleIds.remove(podcastId); appleIds[podcastId] = appleId }
      // Oldest first in the map; keep the latest few hundred.
      while (appleIds.size > MAX_APPLE_IDS) appleIds.remove(appleIds.keys.first())
      prefs.edit().putString(KEY_APPLE_IDS, json.encodeToString(appleIdsSerializer, appleIds)).apply()
    }
  }

  override suspend fun listFolder(folderId: String): RemoteFolder {
    val feed = readFeed(folderId)
    val entries = feed.episodes
      .sortedByDescending { it.publishedAt ?: Long.MIN_VALUE }
      .map { episode ->
        RemoteEntry(
          id = PodcastRef.episodeId(folderId, episode.guid),
          name = fileName(episode, dated = false),
          type = if (episode.extension != null) RemoteEntry.Type.FILE else RemoteEntry.Type.OTHER,
          label = episode.title,
          description = episode.description,
          durationMs = episode.durationMs,
          publishedAt = episode.publishedAt,
        )
      }
    return RemoteFolder(folderId, feed.title, entries, description = feed.description)
  }

  /**
   * A feed address, an address without https:// in front, or an Apple Podcasts page. The feed is
   * read, so a page that isn't a podcast is turned down here rather than when it's opened.
   */
  override suspend fun resolveLink(text: String): LinkTarget {
    val trimmed = text.trim()
    val url = (trimmed.toHttpUrlOrNull() ?: "https://$trimmed".toHttpUrlOrNull())
      ?.let { FeedParser.secureUrl(it.toString()) }
      ?: throw InvalidLinkException("That doesn't look like a feed address. It should look like https://example.com/feed.xml.")
    val feedUrl = appleFeedUrl(url) ?: url
    val podcastId = PodcastRef.podcastId(feedUrl)
    readFeed(podcastId)
    return LinkTarget.Folder(podcastId)
  }

  /** The feed of an Apple Podcasts page (podcasts.apple.com/…/id123), or null when [url] isn't one. */
  private suspend fun appleFeedUrl(url: HttpUrl): HttpUrl? {
    if (url.host != "podcasts.apple.com") return null
    val appleId = url.pathSegments.firstNotNullOfOrNull { Regex("^id(\\d+)$").find(it)?.groupValues?.get(1) }
      ?: throw InvalidLinkException("That Apple Podcasts page isn't a podcast's page.")
    val lookup = "https://itunes.apple.com/lookup?id=$appleId".toHttpUrl()
    val body = withContext(Dispatchers.IO) {
      apiClient.newCall(Request.Builder().url(lookup).build()).await().use { response ->
        if (!response.isSuccessful) throw IOException("Apple Podcasts returned HTTP ${response.code}")
        response.body?.string().orEmpty()
      }
    }
    val found = PodcastDirectory.parseAppleSearch(body).firstOrNull()
      ?: throw FolderUnavailableException("Apple doesn't give the feed of this podcast, so AudioFlix can't open it.")
    rememberAppleIds(listOf(found))
    return found.feedUrl
  }

  override fun folderItem(folderId: String, title: String) = CatalogItem(
    ID,
    PodcastRef.podcastRemoteId(folderId),
    title,
    kind = null,
    description = cachedFeed(folderId)?.description,
  )

  override fun fileItem(fileId: String, name: String, description: String?) = CatalogItem(
    ID,
    PodcastRef.episodeRemoteId(fileId),
    name.substringBeforeLast('.').ifBlank { name },
    kind = null,
    description = description,
  )

  override fun folderIdOf(remoteId: String): String? = PodcastRef.podcastOf(remoteId)

  /**
   * A whole podcast is every audio episode, named with its date first so the title plays oldest
   * first and each track says when it came out. A single episode is found in its feed by guid.
   */
  override suspend fun files(remoteId: String): List<RemoteFile> {
    PodcastRef.podcastOf(remoteId)?.let { podcastId ->
      val used = HashSet<String>()
      return readFeed(podcastId).episodes.filter { it.extension != null }.map { episode ->
        RemoteFile(PodcastRef.fileId(episode.audioUrl), uniquePath(fileName(episode, dated = true), used), episode.durationMs)
      }
    }
    val (podcastId, guid) = PodcastRef.episodeOf(remoteId)?.let(PodcastRef::parseEpisode)
      ?: throw IllegalArgumentException("Not a podcast title: $remoteId")
    val episode = readFeed(podcastId).episodes.firstOrNull { it.guid == guid }
      ?: throw FolderUnavailableException("This episode isn't in the podcast's feed any more.")
    if (episode.extension == null) throw FolderUnavailableException("This episode isn't audio AudioFlix can play.")
    return listOf(RemoteFile(PodcastRef.fileId(episode.audioUrl), fileName(episode, dated = false), episode.durationMs))
  }

  override fun streamUrl(fileId: String): String? = PodcastRef.audioUrl(fileId)?.toString()

  /** From a HEAD request, so downloading a whole podcast can show progress for all of it. */
  override suspend fun fileSize(fileId: String): Long = withContext(Dispatchers.IO) {
    val url = PodcastRef.audioUrl(fileId) ?: return@withContext -1L
    runCatching {
      client.newCall(Request.Builder().url(url).head().build()).await().use { response ->
        if (response.isSuccessful) response.header("Content-Length")?.toLongOrNull() ?: -1L else -1L
      }
    }.getOrDefault(-1L)
  }

  override suspend fun openDownload(remoteId: String, resumeFrom: Long): DownloadStream {
    val url = audioUrl(remoteId)
    val request = Request.Builder()
      .url(url)
      .header("Accept", "*/*")
      .apply { if (resumeFrom > 0) header("Range", "bytes=$resumeFrom-") }
      .build()
    val response = try {
      client.newCall(request).await()
    } catch (e: UnknownServiceException) {
      throw insecure(url)
    }
    try {
      when {
        response.code == 401 || response.code == 403 ->
          throw FolderUnavailableException("${url.host} doesn't let AudioFlix download this episode.")
        response.code == 404 || response.code == 410 ->
          throw FolderUnavailableException("This episode isn't on ${url.host} any more.")
        !response.isSuccessful -> throw IOException("${url.host} returned HTTP ${response.code}")
      }
      val body = response.body ?: throw IOException("Empty response")
      val partial = response.code == 206
      val contentRange = response.header("Content-Range")
      return DownloadStream(
        input = body.byteStream(),
        offset = if (partial) contentRangeStart(contentRange) ?: 0L else 0L,
        totalBytes = if (partial) contentRangeTotal(contentRange) ?: -1L else body.contentLength(),
        fileName = contentDispositionFileName(response.header("Content-Disposition"))
          ?: url.pathSegments.lastOrNull { it.isNotEmpty() },
        contentType = response.header("Content-Type"),
        onClose = { response.close() },
        url = response.request.url.toString(),
      )
    } catch (t: Throwable) {
      response.close()
      throw t
    }
  }

  private fun audioUrl(fileId: String): HttpUrl =
    PodcastRef.audioUrl(fileId) ?: throw IllegalArgumentException("Not an episode's address: $fileId")

  private fun cachedFeed(podcastId: String): PodcastFeed? = synchronized(feeds) {
    feeds[podcastId]?.takeIf { System.currentTimeMillis() - it.first < FEED_CACHE_MS }?.second
  }

  /**
   * The feed of [podcastId], from the cache when read lately. When the feed can't be read and Apple
   * knows the podcast, its latest episodes come from Apple instead.
   */
  private suspend fun readFeed(podcastId: String): PodcastFeed {
    cachedFeed(podcastId)?.let { return it }
    val feedUrl = PodcastRef.feedUrl(podcastId) ?: throw IllegalArgumentException("Not a podcast: $podcastId")
    val feed = try {
      fetchFeed(feedUrl).let { feed ->
        // A feed that says it has moved: the new one, if it can be read.
        val moved = feed.newFeedUrl?.takeIf { it != feedUrl }
        moved?.let { runCatching { fetchFeed(it) }.getOrNull() } ?: feed
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      val appleId = synchronized(appleIds) { appleIds[podcastId] } ?: throw e
      runCatching { appleEpisodes(appleId) }.getOrNull()?.takeIf { it.episodes.isNotEmpty() } ?: throw e
    }
    synchronized(feeds) { feeds[podcastId] = System.currentTimeMillis() to feed }
    return feed
  }

  private suspend fun fetchFeed(url: HttpUrl): PodcastFeed = withContext(Dispatchers.IO) {
    val request = Request.Builder()
      .url(url)
      .header("Accept", "application/rss+xml, application/xml;q=0.9, text/xml;q=0.9, */*;q=0.8")
      .build()
    val response = try {
      client.newCall(request).await()
    } catch (e: UnknownServiceException) {
      throw insecure(url)
    }
    response.use {
      when {
        it.code == 401 || it.code == 403 ->
          throw FolderUnavailableException("${url.host} doesn't let AudioFlix read this podcast's feed.")
        it.code == 404 || it.code == 410 ->
          throw FolderUnavailableException("This podcast's feed isn't at its address any more.")
        !it.isSuccessful -> throw IOException("${url.host} returned HTTP ${it.code}")
      }
      val body = it.body ?: throw IOException("Empty response")
      val source = body.source()
      if (source.request(MAX_FEED_BYTES + 1)) {
        throw FolderUnavailableException("This podcast's feed is too big for AudioFlix to read.")
      }
      val charset = body.contentType()?.charset() ?: Charsets.UTF_8
      FeedParser.parse(source.buffer.readString(charset))
    }
  }

  private suspend fun appleEpisodes(appleId: Long): PodcastFeed? = withContext(Dispatchers.IO) {
    val url = "https://itunes.apple.com/lookup".toHttpUrl().newBuilder()
      .addQueryParameter("id", appleId.toString())
      .addQueryParameter("entity", "podcastEpisode")
      .addQueryParameter("limit", "200")
      .build()
    apiClient.newCall(Request.Builder().url(url).build()).await().use { response ->
      if (!response.isSuccessful) return@withContext null
      PodcastDirectory.parseAppleEpisodes(response.body?.string().orEmpty())
    }
  }

  /** Said when a podcast host sends AudioFlix on to a plain http address, which it doesn't use. */
  private fun insecure(url: HttpUrl) = FolderUnavailableException(
    "${url.host} offers this only over an insecure connection, which AudioFlix doesn't use.",
  )

  companion object {
    const val ID = "podcast"
    private const val KEY_SAVED = "podcast.savedFolders"
    private const val KEY_APPLE_IDS = "podcast.appleIds"
    private const val SEARCH_LIMIT = 50
    private const val MAX_APPLE_IDS = 500
    private const val FEED_CACHE_SIZE = 6
    private const val FEED_CACHE_MS = 10L * 60 * 1000
    private const val FEATURED_CACHE_MS = 3L * 60 * 60 * 1000
    private const val CHART_SIZE = 20

    /** Charts read at once, and ids per lookup, to stay well inside Apple's rate limit. */
    private const val CHART_READS = 3
    private const val LOOKUP_SIZE = 150
    private const val MAX_FEED_BYTES = 16L * 1024 * 1024

    private val dateForName = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)

    /**
     * What an episode's file is called. [dated] puts its date first ("2026-12-10 Title.mp3"), for
     * the tracks of a whole podcast, so they sort oldest first.
     */
    fun fileName(episode: Episode, dated: Boolean): String {
      val date = episode.publishedAt?.takeIf { dated }
        ?.let { dateForName.format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())) + " " }
        .orEmpty()
      return MediaInstaller.sanitizeFileName(date + episode.title) + "." + (episode.extension ?: "mp3")
    }

    private fun episodeCount(n: Int) = if (n == 1) "1 episode" else "$n episodes"
  }
}
