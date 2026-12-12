package app.audioflix.provider.podcast

import app.audioflix.provider.FolderUnavailableException
import java.time.Instant
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

// The fixture mirrors the shape of real podcast feeds, including the ways they bend the rules.
class FeedParserTest {
  private val feed = """
    <?xml version="1.0" encoding="UTF-8"?>
    <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"
         xmlns:content="http://purl.org/rss/1.0/modules/content/">
      <channel>
        <title>The Example Show</title>
        <itunes:author>Example Media</itunes:author>
        <itunes:new-feed-url>http://feeds.example.com/new</itunes:new-feed-url>
        <description><![CDATA[<p>A show about <b>examples</b>.</p><p>Second paragraph.</p>]]></description>
        <image><title>The Example Show</title><url>https://example.com/art.jpg</url></image>
        <item>
          <title>Episode 2: The Sequel</title>
          <guid isPermaLink="false">ep-2</guid>
          <pubDate>Tue, 10 Dec 2026 05:05:00 GMT</pubDate>
          <itunes:duration>1:02:03</itunes:duration>
          <description>Short notes</description>
          <content:encoded><![CDATA[<p>Full notes,<br>on two lines.</p>]]></content:encoded>
          <enclosure url="http://dts.podtrac.com/redirect.mp3/cdn.example.com/ep2.mp3?x=1&amp;y=2" length="1234" type="audio/mpeg"/>
        </item>
        <item>
          <title>Episode 1</title>
          <guid>ep-1</guid>
          <pubDate>3 Dec 2026 09:00 EST</pubDate>
          <itunes:duration>2307</itunes:duration>
          <description>&lt;p&gt;Escaped &amp;amp; HTML&lt;/p&gt;</description>
          <enclosure url="https://cdn.example.com/media/abc" type="audio/x-m4a"/>
        </item>
        <item>
          <title>Episode 1 again</title>
          <guid>ep-1</guid>
          <enclosure url="https://cdn.example.com/ep1-copy.mp3" type="audio/mpeg"/>
        </item>
        <item>
          <title>A video</title>
          <enclosure url="https://cdn.example.com/video.mp4" type="video/mp4"/>
        </item>
        <item>
          <title>No audio, just a post</title>
        </item>
      </channel>
    </rss>
  """.trimIndent()

  @Test
  fun readsChannel() {
    val parsed = FeedParser.parse(feed)
    assertEquals("The Example Show", parsed.title)
    assertEquals("Example Media", parsed.author)
    assertEquals("A show about examples.\n\nSecond paragraph.", parsed.description)
    assertEquals("https://feeds.example.com/new".toHttpUrl(), parsed.newFeedUrl)
  }

  @Test
  fun readsEpisodesWithEnclosuresOnceEach() {
    val episodes = FeedParser.parse(feed).episodes
    assertEquals(listOf("ep-2", "ep-1", "https://cdn.example.com/video.mp4"), episodes.map { it.guid })

    val second = episodes[0]
    assertEquals("Episode 2: The Sequel", second.title)
    assertEquals("Full notes,\non two lines.", second.description)
    assertEquals(Instant.parse("2026-12-10T05:05:00Z").toEpochMilli(), second.publishedAt)
    assertEquals((3600 + 2 * 60 + 3) * 1000L, second.durationMs)
    // Tried over https, tracking prefix and query kept.
    assertEquals("https://dts.podtrac.com/redirect.mp3/cdn.example.com/ep2.mp3?x=1&y=2", second.audioUrl.toString())
    assertEquals("mp3", second.extension)

    val first = episodes[1]
    assertEquals("Escaped & HTML", first.description)
    assertEquals(Instant.parse("2026-12-03T14:00:00Z").toEpochMilli(), first.publishedAt)
    assertEquals(2307_000L, first.durationMs)
    assertEquals("m4a", first.extension)

    assertNull(episodes[2].extension)
  }

  @Test
  fun notAFeed() {
    assertThrows(FolderUnavailableException::class.java) { FeedParser.parse("<html><body>Hello</body></html>") }
  }

  @Test
  fun durations() {
    assertEquals(45_000L, FeedParser.parseDuration("45"))
    assertEquals(38 * 60_000L + 27_000L, FeedParser.parseDuration(" 38:27 "))
    assertEquals(3_723_500L, FeedParser.parseDuration("1:02:03.5"))
    assertEquals(0L, FeedParser.parseDuration(""))
    assertEquals(0L, FeedParser.parseDuration(null))
    assertEquals(0L, FeedParser.parseDuration("45 min"))
    assertEquals(0L, FeedParser.parseDuration("1:2:3:4"))
  }

  @Test
  fun dates() {
    val expected = Instant.parse("2026-12-10T05:05:00Z").toEpochMilli()
    assertEquals(expected, FeedParser.parseDate("Thu, 10 Dec 2026 05:05:00 +0000"))
    assertEquals(expected, FeedParser.parseDate("10 Dec 2026 05:05:00 GMT"))
    assertEquals(expected, FeedParser.parseDate("Thu, 10 Dec 2026 05:05 +00:00"))
    assertEquals(expected, FeedParser.parseDate("Thu, 10 Dec 2026 05:05:00"))
    assertEquals(expected, FeedParser.parseDate("Thu, 10 December 2026 00:05:00 EST"))
    assertEquals(expected, FeedParser.parseDate("Thu, 10 DEC 2026 05:05:00 UT"))
    assertEquals(expected, FeedParser.parseDate("2026-12-10T05:05:00Z"))
    assertEquals(
      Instant.parse("2026-09-01T05:05:00Z").toEpochMilli(),
      FeedParser.parseDate("Tue, 1 Sept 2026 05:05:00 GMT"),
    )
    assertNull(FeedParser.parseDate("sometime last week"))
    assertNull(FeedParser.parseDate(""))
  }

  @Test
  fun descriptionsAsText() {
    assertEquals("Line one\nLine two", FeedParser.htmlToText("Line one\nLine two"))
    assertEquals("One\n\nTwo", FeedParser.htmlToText("<p>One</p>\n   <p>Two</p>"))
    assertEquals("Wrapped source text", FeedParser.htmlToText("<p>Wrapped\n source text</p>"))
    assertEquals("A\n\nB", FeedParser.htmlToText("<ul><li>A</li><li>B</li></ul>"))
    assertEquals("Fish & chips", FeedParser.htmlToText("Fish &amp; chips"))
    assertNull(FeedParser.htmlToText("  <p> </p> "))
    assertNull(FeedParser.htmlToText(null))
  }

  @Test
  fun audioExtensions() {
    assertEquals("mp3", FeedParser.audioExtension("https://a.com/x.MP3".toHttpUrl(), "audio/mpeg"))
    assertEquals("m4a", FeedParser.audioExtension("https://a.com/x".toHttpUrl(), "audio/mp4"))
    assertEquals("mp3", FeedParser.audioExtension("https://a.com/x".toHttpUrl(), null))
    assertEquals("opus", FeedParser.audioExtension("https://a.com/x".toHttpUrl(), "audio/opus; codecs=opus"))
    assertNull(FeedParser.audioExtension("https://a.com/x.mp4".toHttpUrl(), "video/mp4"))
    assertNull(FeedParser.audioExtension("https://a.com/x".toHttpUrl(), "application/pdf"))
  }

  @Test
  fun secureUrls() {
    assertEquals("https://example.com/a", FeedParser.secureUrl("http://example.com/a").toString())
    assertEquals("https://example.com:8443/a", FeedParser.secureUrl("https://example.com:8443/a").toString())
    assertNull(FeedParser.secureUrl("not a url"))
  }
}
