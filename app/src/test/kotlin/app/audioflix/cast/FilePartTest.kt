package app.audioflix.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilePartTest {
  @Test fun `how long a part is`() {
    assertNull(FilePart("a").durationMs(0))
    assertEquals(9_000L, FilePart("a").durationMs(9_000))
    assertEquals(3_000L, FilePart("a", 1_000, 4_000).durationMs(0))
    assertEquals("the last chapter", 2_000L, FilePart("a", 7_000).durationMs(9_000))
    assertNull(FilePart("a", 7_000).durationMs(5_000))
  }

  @Test fun `chapters that follow on play without a seek`() {
    val chapter = FilePart("a", 1_000, 4_000)
    assertTrue(chapter.runsInto(FilePart("a", 4_000, 8_000)))
    assertTrue(chapter.runsInto(FilePart("a", 4_200)))
    assertFalse(chapter.runsInto(FilePart("a", 9_000, 12_000)))
    assertFalse(chapter.runsInto(FilePart("b", 4_000, 8_000)))
    assertFalse(FilePart("a").runsInto(FilePart("a")))
  }
}
