package app.audioflix.provider.podcast

import app.audioflix.data.FolderRefresh
import java.time.Instant
import java.time.ZoneId
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

// Fixtures are trimmed copies of real answers from Apple's search and lookup and from fyyd.
class PodcastDirectoryTest {
  private val appleSearch = """
    {"resultCount":3,"results":[
     {"wrapperType":"track","kind":"podcast","collectionId":1535454241,"trackId":1535454241,
      "artistName":"Prisma Media","collectionName":"Yakoi en audiodescription",
      "feedUrl":"https://feeds.360.audion.fm/XexkXBGu17Hg4P5pz5nqN","trackCount":53,"trackTimeMillis":337,
      "primaryGenreName":"TV & Film"},
     {"wrapperType":"track","kind":"podcast","collectionId":42,"collectionName":"Apple only, no feed"},
     {"wrapperType":"track","kind":"podcast","collectionId":7,"collectionName":"Old show",
      "feedUrl":"http://old.example.com/rss"}
    ]}
  """.trimIndent()

  private val fyydSearch = """
    {"status":1,"msg":"ok","meta":{"paging":{"count":2,"page":0}},"data":[
     {"title":"Stuff You Missed in History Class","id":47950,
      "xmlURL":"https://www.omnycontent.com/d/playlist/e73c/podcast.rss",
      "description":"Join Holly and Tracy as they bring you the greatest and strangest Stuff You Missed In History Class.",
      "episode_count":3764,"author":"iHeartPodcasts"},
     {"title":"No feed","id":1}
    ]}
  """.trimIndent()

  private val appleLookup = """
    {"resultCount":3,"results":[
     {"wrapperType":"track","kind":"podcast","collectionId":1537788786,"artistName":"Goalhanger",
      "collectionName":"The Rest Is History","feedUrl":"https://feeds.megaphone.fm/GLT4787413333"},
     {"wrapperType":"podcastEpisode","kind":"podcast-episode","trackId":1000806257777,
      "trackName":"A Very Merry Episode","trackTimeMillis":2208000,"releaseDate":"2026-12-10T05:05:00Z",
      "episodeFileExtension":"mp3","episodeContentType":"audio","episodeGuid":"70cfacac-1",
      "description":"Festive fun.\nSecond line.",
      "episodeUrl":"https://mgln.ai/e/2/dts.podtrac.com/redirect.mp3/default.mp3?aid=rss_feed"},
     {"wrapperType":"podcastEpisode","kind":"podcast-episode","trackName":"No audio"}
    ]}
  """.trimIndent()

  @Test
  fun appleSearch() {
    val found = PodcastDirectory.parseAppleSearch(appleSearch)
    assertEquals(listOf("Yakoi en audiodescription", "Old show"), found.map { it.title })
    val first = found[0]
    assertEquals("Prisma Media", first.author)
    assertEquals(53, first.episodeCount)
    assertEquals(1535454241L, first.appleId)
    assertEquals("https://feeds.360.audion.fm/XexkXBGu17Hg4P5pz5nqN".toHttpUrl(), first.feedUrl)
    assertEquals("https://old.example.com/rss".toHttpUrl(), found[1].feedUrl)
  }

  @Test
  fun fyydSearch() {
    val found = PodcastDirectory.parseFyydSearch(fyydSearch)
    assertEquals(1, found.size)
    assertEquals("Stuff You Missed in History Class", found[0].title)
    assertEquals("iHeartPodcasts", found[0].author)
    assertEquals(3764, found[0].episodeCount)
    assertNull(found[0].appleId)
    assertNotNull(found[0].description)
  }

  @Test
  fun appleEpisodes() {
    val feed = PodcastDirectory.parseAppleEpisodes(appleLookup)!!
    assertEquals("The Rest Is History", feed.title)
    assertEquals(1, feed.episodes.size)
    val episode = feed.episodes[0]
    assertEquals("70cfacac-1", episode.guid)
    assertEquals(2208000L, episode.durationMs)
    assertEquals(Instant.parse("2026-12-10T05:05:00Z").toEpochMilli(), episode.publishedAt)
    assertEquals("Festive fun.\nSecond line.", episode.description)
    assertEquals("mp3", episode.extension)
    assertNull(PodcastDirectory.parseAppleEpisodes("""{"resultCount":0,"results":[]}"""))
  }

  // Trimmed from itunes.apple.com/in/rss/toppodcasts/limit=5/genre=1301/json.
  private val appleChart = """
    {"feed":{"author":{"name":{"label":"iTunes Store"}},"entry":[
     {"im:name":{"label":"The Stories of Mahabharata"},
      "summary":{"label":"A serialized story-telling of the ancient epic of India &amp; more."},
      "id":{"label":"https://podcasts.apple.com/in/podcast/id888135469?uo=2","attributes":{"im:id":"888135469"}},
      "im:artist":{"label":"Sudipta Bhawmik"}},
     {"im:name":{"label":"No id"}}
    ]}}
  """.trimIndent()

  @Test
  fun appleChart() {
    val entries = PodcastDirectory.parseAppleChart(appleChart)
    assertEquals(1, entries.size)
    assertEquals(888135469L, entries[0].appleId)
    assertEquals("The Stories of Mahabharata", entries[0].title)
    assertEquals("A serialized story-telling of the ancient epic of India & more.", entries[0].summary)
    // A chart with a single podcast has an object, not a list.
    val single = """{"feed":{"entry":{"im:name":{"label":"Only"},"id":{"attributes":{"im:id":"5"}}}}}"""
    assertEquals(listOf(5L), PodcastDirectory.parseAppleChart(single).map { it.appleId })
    assertEquals(emptyList<PodcastDirectory.ChartEntry>(), PodcastDirectory.parseAppleChart("""{"feed":{}}"""))
  }

  @Test
  fun foundText() {
    assertEquals("No new episodes", EpisodeChecker.foundText(FolderRefresh(0, emptyList(), 3, 0)))
    assertEquals("1 new episode in Show", EpisodeChecker.foundText(FolderRefresh(1, listOf("Show"), 3, 0)))
    assertEquals("4 new episodes in 2 podcasts", EpisodeChecker.foundText(FolderRefresh(4, listOf("A", "B"), 3, 0)))
  }

  @Test
  fun refsRoundTrip() {
    val feedUrl = "https://feeds.example.com/show?x=1".toHttpUrl()
    val podcast = PodcastRef.podcastId(feedUrl)
    assertEquals(feedUrl, PodcastRef.feedUrl(podcast))
    val episode = PodcastRef.episodeId(podcast, "tag:example.com,2026:ep~1/a b")
    assertEquals(podcast to "tag:example.com,2026:ep~1/a b", PodcastRef.parseEpisode(episode))

    assertEquals(podcast, PodcastRef.podcastOf(PodcastRef.podcastRemoteId(podcast)))
    assertNull(PodcastRef.episodeOf(PodcastRef.podcastRemoteId(podcast)))
    assertEquals(episode, PodcastRef.episodeOf(PodcastRef.episodeRemoteId(episode)))
    assertNull(PodcastRef.podcastOf(PodcastRef.episodeRemoteId(episode)))

    val audio = "https://cdn.example.com/a.mp3?t=1".toHttpUrl()
    assertEquals(audio, PodcastRef.audioUrl(PodcastRef.fileId(audio)))
  }

  @Test
  fun fileNames() {
    val publishedAt = Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()
    val date = Instant.ofEpochMilli(publishedAt).atZone(ZoneId.systemDefault()).toLocalDate().toString()
    val episode = Episode(
      guid = "1",
      title = "Ep. 5: What/Why?",
      description = null,
      publishedAt = publishedAt,
      durationMs = 0,
      audioUrl = "https://a.com/x".toHttpUrl(),
      extension = "m4a",
    )
    assertEquals("Ep. 5_ What_Why_.m4a", PodcastProvider.fileName(episode, dated = false))
    assertEquals("$date Ep. 5_ What_Why_.m4a", PodcastProvider.fileName(episode, dated = true))
  }
}
