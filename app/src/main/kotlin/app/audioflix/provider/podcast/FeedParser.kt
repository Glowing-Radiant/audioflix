package app.audioflix.provider.podcast

import app.audioflix.download.MediaInstaller
import app.audioflix.provider.FolderUnavailableException
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser

/** A podcast as its feed describes it. [newFeedUrl] is set when the feed says it has moved. */
data class PodcastFeed(
  val title: String,
  val author: String?,
  val description: String?,
  val episodes: List<Episode>,
  val newFeedUrl: HttpUrl? = null,
)

/**
 * One episode. [audioUrl] is always https. [durationMs] is 0 and [publishedAt] null when the feed
 * doesn't say. [extension] is the kind of audio file it is ("mp3"), or null when it isn't audio
 * AudioFlix plays (a video, say).
 */
data class Episode(
  val guid: String,
  val title: String,
  val description: String?,
  val publishedAt: Long?,
  val durationMs: Long,
  val audioUrl: HttpUrl,
  val extension: String?,
)

/** Reads podcast RSS feeds: the channel, and each item with an enclosure. */
object FeedParser {
  fun parse(xml: String): PodcastFeed {
    val doc = Jsoup.parse(xml, "", Parser.xmlParser())
    val channel = doc.getElementsByTag("channel").firstOrNull()
      ?: throw FolderUnavailableException("That address isn't a podcast feed.")
    val seen = HashSet<String>()
    val episodes = channel.getElementsByTag("item").mapNotNull(::parseItem).filter { seen.add(it.guid) }
    return PodcastFeed(
      title = channel.childText("title") ?: "Podcast",
      author = channel.childText("itunes:author") ?: channel.childText("author"),
      description = htmlToText(channel.childText("description") ?: channel.childText("itunes:summary")),
      episodes = episodes,
      newFeedUrl = channel.childText("itunes:new-feed-url")?.let(::secureUrl),
    )
  }

  private fun parseItem(item: Element): Episode? {
    val enclosure = item.children().firstOrNull { it.normalName() == "enclosure" } ?: return null
    val url = secureUrl(enclosure.attr("url")) ?: return null
    val title = item.childText("title") ?: item.childText("itunes:title") ?: "Episode"
    // The fullest description first: content:encoded is usually the show notes in full.
    val description = htmlToText(
      item.childText("content:encoded") ?: item.childText("description") ?: item.childText("itunes:summary"),
    )
    return Episode(
      guid = item.childText("guid") ?: url.toString(),
      title = title,
      description = description,
      publishedAt = parseDate(item.childText("pubDate")),
      durationMs = parseDuration(item.childText("itunes:duration")),
      audioUrl = url,
      extension = audioExtension(url, enclosure.attr("type")),
    )
  }

  /** The trimmed text of the first direct child called [tag], or null when there's none or it's empty. */
  private fun Element.childText(tag: String): String? =
    children().firstOrNull { it.normalName() == tag.lowercase() }?.wholeText()?.trim()?.takeIf { it.isNotEmpty() }

  /**
   * [text] as an https address. Feeds often still list http addresses; AudioFlix uses only secure
   * connections, and almost every podcast host serves the same file over https.
   */
  fun secureUrl(text: String?): HttpUrl? {
    val url = text?.trim()?.toHttpUrlOrNull() ?: return null
    return if (url.scheme == "https") url else url.newBuilder().scheme("https").build()
  }

  /**
   * The audio file extension for an episode: from its address when that names one, else from its
   * MIME type. Null for videos and anything else that isn't audio.
   */
  fun audioExtension(url: HttpUrl, mimeType: String?): String? {
    val type = mimeType?.trim()?.lowercase().orEmpty()
    if (type.startsWith("video/")) return null
    val fromName = url.pathSegments.lastOrNull { it.isNotEmpty() }?.takeIf(MediaInstaller::isAudioName)
      ?.substringAfterLast('.')?.lowercase()
    if (fromName != null) return fromName
    return when (type.substringBefore(';')) {
      "audio/mpeg", "audio/mp3", "audio/mpeg3", "audio/x-mpeg" -> "mp3"
      "audio/mp4", "audio/x-m4a", "audio/m4a" -> "m4a"
      "audio/x-m4b" -> "m4b"
      "audio/aac", "audio/aacp", "audio/x-aac" -> "aac"
      "audio/ogg", "audio/vorbis" -> "ogg"
      "audio/opus" -> "opus"
      "audio/flac", "audio/x-flac" -> "flac"
      "audio/wav", "audio/x-wav" -> "wav"
      // Unnamed and untyped: most podcasts are mp3, and the player reads what it really is.
      "" -> "mp3"
      else -> if (type.startsWith("audio/")) "mp3" else null
    }
  }

  /**
   * `itunes:duration` in milliseconds. Feeds write it as seconds ("2307"), "MM:SS", "HH:MM:SS",
   * sometimes with fractions of a second. 0 when it's missing or can't be read.
   */
  fun parseDuration(text: String?): Long {
    val parts = text?.trim()?.takeIf { it.isNotEmpty() }?.split(':') ?: return 0
    if (parts.size > 3) return 0
    var seconds = 0.0
    for (part in parts) {
      val value = part.trim().toDoubleOrNull()?.takeIf { it >= 0 } ?: return 0
      seconds = seconds * 60 + value
    }
    return (seconds * 1000).toLong()
  }

  // Zone names feeds use instead of offsets, which the RFC 822 parser doesn't all know.
  private val zoneOffsets = mapOf(
    "UT" to "+0000", "UTC" to "+0000", "GMT" to "+0000", "Z" to "+0000",
    "EST" to "-0500", "EDT" to "-0400", "CST" to "-0600", "CDT" to "-0500",
    "MST" to "-0700", "MDT" to "-0600", "PST" to "-0800", "PDT" to "-0700",
    "BST" to "+0100", "CET" to "+0100", "CEST" to "+0200", "IST" to "+0530",
    "AEST" to "+1000", "AEDT" to "+1100", "JST" to "+0900",
  )

  private val rfc822Formats = listOf("d MMM yyyy H:mm[:ss] Z", "d MMMM yyyy H:mm[:ss] Z").map { pattern ->
    DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern).toFormatter(Locale.ENGLISH)
  }

  /**
   * A `pubDate` in milliseconds since 1970. Feeds should write RFC 822 ("Tue, 10 Dec 2026 05:05:00
   * GMT") but often don't quite: no day name, a zone name instead of an offset, no zone, no
   * seconds, a full month name, or ISO 8601. Null when it can't be read.
   */
  fun parseDate(text: String?): Long? {
    val raw = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    runCatching { return OffsetDateTime.parse(raw).toInstant().toEpochMilli() }
    runCatching { return ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }
    val parts = raw.substringAfter(',').trim().split(Regex("\\s+")).toMutableList()
    if (parts.size == 4) parts += "+0000"
    if (parts.size != 5) return null
    val zone = parts[4]
    parts[4] = zoneOffsets[zone.uppercase()] ?: zone.replace(":", "")
    parts[1] = parts[1].removeSuffix(".").let { if (it.equals("Sept", ignoreCase = true)) "Sep" else it }
    val normalized = parts.joinToString(" ")
    for (format in rfc822Formats) {
      runCatching { return ZonedDateTime.parse(normalized, format).toInstant().toEpochMilli() }
    }
    return null
  }

  /**
   * A description as plain text with its paragraphs and line breaks kept, for reading out. Feeds
   * send HTML, or plain text with its own line breaks. Null when there's nothing in it.
   */
  fun htmlToText(html: String?): String? {
    if (html.isNullOrBlank()) return null
    val text = if (!Regex("<[a-zA-Z/!]").containsMatchIn(html)) {
      Parser.unescapeEntities(html, false)
    } else {
      // Line breaks in HTML source mean nothing; tags say where lines and paragraphs end.
      val body = Jsoup.parseBodyFragment(html.replace(Regex("\\s*\\n\\s*"), " ")).body()
      // Replaced rather than followed by a newline: wholeText() already counts a <br> as one.
      body.select("br").forEach { it.replaceWith(TextNode("\n")) }
      body.select("p, div, li, h1, h2, h3, h4, h5, h6, blockquote, tr, ul, ol").forEach { it.after(TextNode("\n\n")) }
      body.wholeText()
    }
    return text.lines()
      .joinToString("\n") { it.replace(Regex("[ \\t\\u00a0]+"), " ").trim() }
      .replace(Regex("\n{3,}"), "\n\n")
      .trim()
      .takeIf { it.isNotEmpty() }
  }
}
