package app.audioflix.preview

import app.audioflix.audio.Pcm
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/** A stretch of the title that was listened to, by its loudness every [Pcm.ENVELOPE_MS]. */
class Candidate(
  /** Where the stretch starts in the whole title (an estimate is fine), to spread and order moments. */
  val startMs: Long,
  val envelopeDb: FloatArray,
)

/** A moment chosen for the trailer: [offsetMs] into the candidate at [candidate] in the list given. */
data class Moment(
  val candidate: Int,
  val offsetMs: Long,
  val lengthMs: Long,
  /** How dramatic it is; the highest gets the biggest effect. */
  val score: Float,
)

/**
 * Chooses a trailer's moments: busy, dramatic stretches (quiet building to loud, music swelling)
 * over near-silence, spread across the title, starting and ending in short pauses so no one is cut
 * off mid-word. They are returned in the order they happen, longest first and shortest last, so the
 * trailer quickens towards the end.
 */
object MomentPicker {
  /** Lengths of the moments, in the order they play. */
  val LENGTHS_MS = listOf(11_000L, 9_000L, 7_500L, 6_000L, 4_500L)

  private const val FRAME_MS = Pcm.ENVELOPE_MS.toLong()

  /** How far a cut may move to land in a pause. */
  private const val SNAP_MS = 900L

  /** Below this a frame counts as silence. */
  private const val SILENT_DB = -45f

  fun pick(candidates: List<Candidate>, random: Random = Random(0)): List<Moment> {
    val usable = candidates.indices.filter { candidates[it].envelopeDb.size * FRAME_MS >= LENGTHS_MS.first() + 2 * SNAP_MS }
    if (usable.isEmpty()) return emptyList()
    val typical = LENGTHS_MS[LENGTHS_MS.size / 2]
    val startOf = { i: Int -> candidates[i].startMs }

    // Rank stretches by their best moment of a typical length, with a little chance in it, so a
    // new preview can pick differently. Keep the best few, preferring ones far apart.
    val ranked = usable.map { it to (best(candidates, it, typical)?.score ?: Float.NEGATIVE_INFINITY) * (0.85f + 0.3f * random.nextFloat()) }
      .filter { it.second.isFinite() }
      .sortedByDescending { it.second }
    if (ranked.isEmpty()) return emptyList()
    val span = usable.maxOf(startOf) - usable.minOf(startOf)
    val minGapMs = span / (LENGTHS_MS.size * 3L)
    val chosen = mutableListOf<Int>()
    for ((candidate, _) in ranked) {
      if (chosen.size == LENGTHS_MS.size) break
      if (chosen.all { kotlin.math.abs(startOf(it) - startOf(candidate)) >= minGapMs }) chosen += candidate
    }
    for ((candidate, _) in ranked) {
      if (chosen.size == LENGTHS_MS.size) break
      if (candidate !in chosen) chosen += candidate
    }

    return chosen.sortedBy(startOf).mapIndexedNotNull { i, candidate -> best(candidates, candidate, LENGTHS_MS[i]) }
  }

  /** The most dramatic moment of [lengthMs] within candidate [index], with its cuts moved into pauses. */
  fun best(candidates: List<Candidate>, index: Int, lengthMs: Long): Moment? {
    val e = candidates[index].envelopeDb
    val n = (lengthMs / FRAME_MS).toInt()
    val margin = (SNAP_MS / FRAME_MS).toInt()
    if (e.size < n + 2 * margin) return null
    var bestStart = -1
    var bestScore = Float.NEGATIVE_INFINITY
    var s = margin
    while (s + n + margin <= e.size) {
      val score = score(e, s, n)
      if (score > bestScore) {
        bestScore = score
        bestStart = s
      }
      s += 2
    }
    if (bestStart < 0 || bestScore == Float.NEGATIVE_INFINITY) return null
    val start = quietest(e, bestStart - margin, bestStart + margin)
    val end = quietest(e, bestStart + n - margin, bestStart + n + margin).coerceAtLeast(start + n / 2)
    return Moment(index, start * FRAME_MS, (end - start) * FRAME_MS, bestScore)
  }

  /**
   * How dramatic frames [from] to [from] + [n] are: how far its loudest part, late in the moment,
   * rises above its usual level, plus how busy it is overall. Mostly silent moments don't count.
   */
  fun score(e: FloatArray, from: Int, n: Int): Float {
    var silent = 0
    var sum = 0f
    for (i in from until from + n) {
      if (e[i] < SILENT_DB) silent++
      sum += e[i]
    }
    if (silent > n * 0.35f) return Float.NEGATIVE_INFINITY
    val sorted = e.copyOfRange(from, from + n).also { it.sort() }
    val median = sorted[n / 2]
    var peak = Float.NEGATIVE_INFINITY
    for (i in from + n / 3 until from + n) peak = max(peak, e[i])
    val busy = (sum / n + 40f).coerceIn(-20f, 40f)
    return (peak - median) + 0.4f * busy
  }

  /** The quietest frame between [from] and [to], a pause to cut in. */
  private fun quietest(e: FloatArray, from: Int, to: Int): Int {
    val a = max(0, from)
    val b = min(e.size - 1, to)
    var best = a
    for (i in a..b) if (e[i] < e[best]) best = i
    return best
  }
}
