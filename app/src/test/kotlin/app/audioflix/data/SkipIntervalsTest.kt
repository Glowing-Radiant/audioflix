package app.audioflix.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SkipIntervalsTest {
  @Test fun defaultsKeepTheLongStandingButtons() {
    val skip = SkipIntervals()

    assertEquals(10, skip.backSeconds)
    assertEquals(30, skip.forwardSeconds)
    assertEquals(10_000L, skip.backMs)
    assertEquals(30_000L, skip.forwardMs)
  }

  @Test fun convertsChosenSecondsToMilliseconds() {
    val skip = SkipIntervals(backSeconds = 5, forwardSeconds = 30)

    assertEquals(5_000L, skip.backMs)
    assertEquals(30_000L, skip.forwardMs)
  }

  @Test fun keepsChoicesThePlayerOffers() {
    assertEquals(SkipIntervals(5, 30), SkipIntervals.of(5, 30))
  }

  @Test fun fallsBackToDefaultsForValuesThePlayerDoesNotOffer() {
    assertEquals(SkipIntervals(), SkipIntervals.of(7, 90))
  }
}
