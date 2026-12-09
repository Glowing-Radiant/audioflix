package app.audioflix.shorts

import app.audioflix.audio.Pcm
import app.audioflix.data.ShortsKinds
import app.audioflix.data.ShortsSettings
import app.audioflix.data.ShortsSource
import app.audioflix.provider.MediaKind
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/** A downloaded title, as Shorts sees it. */
data class ShortsTitle(
  val key: String,
  val kind: MediaKind?,
  val finished: Boolean,
  val tracks: List<ShortsTrack>,
) {
  val played: Boolean get() = finished || tracks.any { it.heardMs > 0 || it.completed }
}

/** One track of a title; times are within the track. */
data class ShortsTrack(
  val index: Int,
  /** 0 when not known yet. */
  val durationMs: Long,
  /** How far the listener got, or the whole track once [completed]. */
  val positionMs: Long = 0,
  val completed: Boolean = false,
) {
  val heardMs: Long get() = if (completed) durationMs else positionMs
}

/** Part of a track clips may come from, [fromMs] to [toMs] within track [track]. */
data class Range(val track: Int, val fromMs: Long, val toMs: Long) {
  val lengthMs: Long get() = toMs - fromMs
}

/** A minute (or whatever length) found in a stretch: [offsetMs] into it, [lengthMs] long. */
data class Scene(val offsetMs: Long, val lengthMs: Long, val score: Float)

/**
 * Decides what Shorts plays: which titles qualify under the settings, which parts of them clips may
 * come from, which title is next (by what's been learned and what played lately), and the best
 * scene in a stretch that was listened to.
 */
object ShortsPlanner {
  /** Skipped at the start and end of each track: intros and closing credits. */
  private const val TRACK_START = 0.05
  private const val TRACK_END = 0.93

  /** The part of an unfinished title left out when avoiding spoilers. */
  const val SPOILER_SHARE = 0.15

  /** Room around a clip for moving its cuts into pauses. */
  const val SNAP_MS = 3_000L

  fun eligible(titles: List<ShortsTitle>, settings: ShortsSettings): List<ShortsTitle> = titles.filter { title ->
    val kindOk = when (settings.kinds) {
      ShortsKinds.ALL -> true
      ShortsKinds.MOVIES -> title.kind == MediaKind.MOVIE
      ShortsKinds.SHOWS -> title.kind == MediaKind.SHOW
    }
    val sourceOk = when (settings.source) {
      ShortsSource.ALL -> true
      ShortsSource.NOT_PLAYED -> !title.played
      ShortsSource.PLAYED, ShortsSource.HEARD -> title.played
    }
    kindOk && sourceOk && title.tracks.isNotEmpty()
  }

  /**
   * Where in [title] a clip of [windowMs] (the clip with room around it) may start and end. Tracks
   * of unknown length are left out; find their lengths first.
   */
  fun ranges(title: ShortsTitle, settings: ShortsSettings, windowMs: Long): List<Range> {
    val known = title.tracks.filter { it.durationMs > 0 }
    if (known.isEmpty()) return emptyList()
    // The end of the part spoilers allow, counted across the whole title.
    val total = known.sumOf { it.durationMs }
    val spoilerCut = if (settings.avoidSpoilers && !title.finished && settings.source != ShortsSource.HEARD) {
      (total * (1 - SPOILER_SHARE)).toLong()
    } else {
      Long.MAX_VALUE
    }
    var trackStart = 0L
    return known.mapNotNull { track ->
      val from = (track.durationMs * TRACK_START).toLong()
      var to = (track.durationMs * TRACK_END).toLong()
      to = min(to, spoilerCut - trackStart)
      if (settings.source == ShortsSource.HEARD && !title.finished) to = min(to, track.heardMs)
      trackStart += track.durationMs
      Range(track.index, from, to).takeIf { it.lengthMs >= windowMs }
    }
  }

  /** A stretch of [windowMs] to listen to, somewhere in [ranges], favouring longer ones. */
  fun stretch(ranges: List<Range>, windowMs: Long, random: Random): Pair<Int, Long>? {
    if (ranges.isEmpty()) return null
    var pick = random.nextLong(ranges.sumOf { it.lengthMs - windowMs + 1 })
    for (range in ranges) {
      val room = range.lengthMs - windowMs + 1
      if (pick < room) return range.track to range.fromMs + pick
      pick -= room
    }
    return ranges.last().let { it.track to it.fromMs }
  }

  /**
   * The next title: random, weighted by what's been learned ([weights], 1 when nothing has), and
   * much less likely when it was in [recent] shorts (most recent last).
   */
  fun chooseTitle(titles: List<ShortsTitle>, weights: Map<String, Float>, recent: List<String>, random: Random): ShortsTitle? {
    if (titles.isEmpty()) return null
    val chances = titles.map { title ->
      val lastSeen = recent.lastIndexOf(title.key).let { if (it < 0) Int.MAX_VALUE else recent.size - 1 - it }
      val recency = when {
        titles.size == 1 -> 1f
        lastSeen < 2 -> 0.03f
        lastSeen < 8 -> 0.35f
        else -> 1f
      }
      (weights[title.key] ?: 1f) * recency
    }
    var pick = random.nextDouble() * chances.sum()
    titles.forEachIndexed { i, title ->
      pick -= chances[i]
      if (pick <= 0) return title
    }
    return titles.last()
  }

  /**
   * The best scene of [lengthMs] in a stretch, from its loudness [envelope]: steady activity
   * (dialogue, action, music) with little silence, beginning and ending in a pause.
   */
  fun scene(envelope: FloatArray, lengthMs: Long): Scene? {
    val frame = Pcm.ENVELOPE_MS.toLong()
    val n = (lengthMs / frame).toInt()
    // Room to move the cuts, up to SNAP_MS each side: decoders can give back a little less audio
    // than asked for, and that mustn't throw the whole stretch away.
    val margin = min((SNAP_MS / frame).toInt(), (envelope.size - n) / 2)
    if (margin < MIN_MARGIN) return null
    var bestStart = -1
    var bestScore = Float.NEGATIVE_INFINITY
    var s = margin
    while (s + n + margin <= envelope.size) {
      val score = sceneScore(envelope, s, n)
      if (score > bestScore) {
        bestScore = score
        bestStart = s
      }
      s += 10
    }
    if (bestStart < 0 || !bestScore.isFinite()) return null
    val start = pause(envelope, bestStart - margin, bestStart + margin)
    val end = pause(envelope, bestStart + n - margin, bestStart + n + margin).coerceAtLeast(start + n / 2)
    return Scene(start * frame, (end - start) * frame, bestScore)
  }

  /** How good frames [from] to [from] + [n] are as a scene; mostly silent ones don't count. */
  fun sceneScore(e: FloatArray, from: Int, n: Int): Float {
    var silent = 0
    var sum = 0f
    for (i in from until from + n) {
      if (e[i] < SILENT_DB) silent++
      sum += e[i]
    }
    if (silent > n * 0.25f) return Float.NEGATIVE_INFINITY
    val sorted = e.copyOfRange(from, from + n).also { it.sort() }
    val lively = sorted[(n * 0.9).toInt()] - sorted[n / 2]
    val busy = (sum / n + 40f).coerceIn(-20f, 40f)
    return busy + 0.5f * lively.coerceAtMost(20f) - 30f * silent / n
  }

  /**
   * The middle of the quietest moment (about a third of a second) between [from] and [to]. Below
   * [PAUSE_DB] all quiet counts the same, and the moment nearest the middle wins, so a cut into a
   * long silence lands next to the sound rather than seconds into the silence.
   */
  private fun pause(e: FloatArray, from: Int, to: Int): Int {
    val width = 3
    val a = max(width, from)
    val b = min(e.size - 1 - width, to)
    if (a > b) return from.coerceIn(0, e.size - 1)
    val middle = (from + to) / 2
    var best = a
    var bestLevel = Float.POSITIVE_INFINITY
    for (i in a..b) {
      var level = 0.01f * kotlin.math.abs(i - middle)
      for (j in i - width..i + width) level += max(e[j], PAUSE_DB)
      if (level < bestLevel) {
        bestLevel = level
        best = i
      }
    }
    return best
  }

  private const val SILENT_DB = -45f
  private const val PAUSE_DB = -50f

  /** The least room, in envelope frames, to move a cut into a pause. */
  private const val MIN_MARGIN = 10
}
