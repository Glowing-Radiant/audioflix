package app.audioflix.shorts

import app.audioflix.audio.Pcm
import app.audioflix.data.ShortsKinds
import app.audioflix.data.ShortsSettings
import app.audioflix.data.ShortsSource
import app.audioflix.provider.MediaKind
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortsPlannerTest {
  private val hour = 3_600_000L
  private val minute = 60_000L

  private val fresh = ShortsTitle("fresh", MediaKind.MOVIE, finished = false, tracks = listOf(ShortsTrack(0, hour)))
  private val started = ShortsTitle(
    "started", MediaKind.SHOW, finished = false,
    tracks = listOf(ShortsTrack(0, hour, completed = true), ShortsTrack(1, hour, positionMs = 20 * minute), ShortsTrack(2, hour)),
  )
  private val done = ShortsTitle("done", MediaKind.MOVIE, finished = true, tracks = listOf(ShortsTrack(0, hour)))

  @Test
  fun sourcesPickTheRightTitles() {
    val all = listOf(fresh, started, done)
    fun keys(settings: ShortsSettings) = ShortsPlanner.eligible(all, settings).map { it.key }
    assertEquals(listOf("fresh", "started", "done"), keys(ShortsSettings()))
    assertEquals(listOf("fresh"), keys(ShortsSettings(source = ShortsSource.NOT_PLAYED)))
    assertEquals(listOf("started", "done"), keys(ShortsSettings(source = ShortsSource.PLAYED)))
    assertEquals(listOf("started", "done"), keys(ShortsSettings(source = ShortsSource.HEARD)))
    assertEquals(listOf("fresh", "done"), keys(ShortsSettings(kinds = ShortsKinds.MOVIES)))
    assertEquals(listOf("started"), keys(ShortsSettings(kinds = ShortsKinds.SHOWS)))
  }

  @Test
  fun spoilersAreLeftOut() {
    val ranges = ShortsPlanner.ranges(fresh, ShortsSettings(), minute)
    assertEquals(1, ranges.size)
    assertEquals((hour * 0.05).toLong(), ranges[0].fromMs)
    assertEquals((hour * 0.85).toLong(), ranges[0].toMs)

    // Without spoiler avoidance, only the closing credits are left out.
    val open = ShortsPlanner.ranges(fresh, ShortsSettings(avoidSpoilers = false), minute)
    assertEquals((hour * 0.93).toLong(), open[0].toMs)

    // A finished title has nothing left to spoil.
    assertEquals((hour * 0.93).toLong(), ShortsPlanner.ranges(done, ShortsSettings(), minute)[0].toMs)
  }

  @Test
  fun spoilerCutCountsAcrossTracks() {
    // Three hours: the last 15% is the last 27 minutes, all in the third track.
    val ranges = ShortsPlanner.ranges(started, ShortsSettings(), minute)
    assertEquals(listOf(0, 1, 2), ranges.map { it.track })
    assertEquals((hour * 0.93).toLong(), ranges[1].toMs)
    assertEquals((3 * hour * 0.85).toLong() - 2 * hour, ranges[2].toMs)
  }

  @Test
  fun heardOnlyComesFromWhatWasHeard() {
    val ranges = ShortsPlanner.ranges(started, ShortsSettings(source = ShortsSource.HEARD), minute)
    // Track 0 was heard through, track 1 up to 20 minutes, and track 2 not at all.
    assertEquals(listOf(0, 1), ranges.map { it.track })
    assertEquals((hour * 0.93).toLong(), ranges[0].toMs)
    assertEquals(20 * minute, ranges[1].toMs)
  }

  @Test
  fun tracksTooShortOrOfUnknownLengthAreLeftOut() {
    val title = ShortsTitle(
      "t", MediaKind.SHOW, finished = false,
      tracks = listOf(ShortsTrack(0, 0), ShortsTrack(1, 30_000), ShortsTrack(2, hour)),
    )
    assertEquals(listOf(2), ShortsPlanner.ranges(title, ShortsSettings(avoidSpoilers = false), minute).map { it.track })
  }

  @Test
  fun stretchesFitInsideTheirRange() {
    val ranges = listOf(Range(0, 1_000, 200_000), Range(3, 50_000, 120_000))
    val random = Random(7)
    val seen = mutableSetOf<Int>()
    repeat(500) {
      val (track, start) = ShortsPlanner.stretch(ranges, minute, random)!!
      val range = ranges.first { it.track == track }
      assertTrue(start >= range.fromMs && start + minute <= range.toMs)
      seen += track
    }
    assertEquals(setOf(0, 3), seen)
    assertNull(ShortsPlanner.stretch(emptyList(), minute, random))
  }

  @Test
  fun recentTitlesAndDislikedOnesComeUpLess() {
    val titles = listOf(fresh, started, done)
    val random = Random(1)
    val counts = mutableMapOf<String, Int>()
    repeat(3_000) {
      val title = ShortsPlanner.chooseTitle(titles, mapOf("done" to 0.2f), recent = listOf("fresh"), random)!!
      counts.merge(title.key, 1, Int::plus)
    }
    val justPlayed = counts["fresh"] ?: 0
    val disliked = counts["done"] ?: 0
    val other = counts["started"] ?: 0
    assertTrue("just played: $justPlayed", justPlayed < other / 10)
    assertTrue("disliked: $disliked", disliked < other / 2)

    // The only title is chosen even if it was just played.
    assertEquals("fresh", ShortsPlanner.chooseTitle(listOf(fresh), emptyMap(), listOf("fresh"), random)!!.key)
  }

  @Test
  fun sceneAvoidsSilenceAndCutsInPauses() {
    val frame = Pcm.ENVELOPE_MS
    val lengthMs = 20_000L
    // 40 seconds: silence for the first 12, then speech with a short pause every 1.5 seconds.
    val envelope = FloatArray((40_000 / frame)) { i ->
      val ms = i * frame
      when {
        ms < 12_000 -> -70f
        ms % 1_500 < 200 -> -50f
        else -> -20f
      }
    }
    val scene = ShortsPlanner.scene(envelope, lengthMs)!!
    // It starts where the speech does, not seconds into the silence, and both cuts fall in a pause.
    assertTrue("starts at ${scene.offsetMs}", scene.offsetMs in 11_000L..12_000L)
    assertTrue(envelope[(scene.offsetMs / frame).toInt()] < -40f)
    assertTrue(envelope[((scene.offsetMs + scene.lengthMs) / frame).toInt()] < -40f)
    assertTrue(scene.lengthMs in (lengthMs - 2 * ShortsPlanner.SNAP_MS)..(lengthMs + 2 * ShortsPlanner.SNAP_MS))
  }

  @Test
  fun aStretchALittleShortStillHasAScene() {
    // Decoders can return a frame or two less than asked for: 20 s plus room, less 2 frames.
    val frames = ((20_000 + 2 * ShortsPlanner.SNAP_MS) / Pcm.ENVELOPE_MS).toInt() - 2
    val envelope = FloatArray(frames) { i -> if (i % 30 < 4) -50f else -20f }
    val scene = ShortsPlanner.scene(envelope, 20_000)!!
    assertTrue(scene.offsetMs + scene.lengthMs <= frames * Pcm.ENVELOPE_MS)
  }

  @Test
  fun aSilentStretchHasNoScene() {
    assertNull(ShortsPlanner.scene(FloatArray(800) { -70f }, 20_000))
    // Too short for the scene and the room around it.
    assertNull(ShortsPlanner.scene(FloatArray(100) { -20f }, 20_000))
  }
}
