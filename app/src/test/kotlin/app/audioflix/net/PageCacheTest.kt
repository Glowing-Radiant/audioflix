package app.audioflix.net

import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PageCacheTest {
  @get:Rule val folder = TemporaryFolder()

  private var now = 1_800_000_000_000L
  private var requests = 0
  private var site: () -> String = { "page 1" }

  // A new one each time, as after the app is closed and opened again.
  private fun open(): String? = runBlocking {
    PageCache(File(folder.root, "pages/home.html"), DAY) { now }.get(
      fetch = {
        requests++
        site()
      },
      parse = { it.takeIf { page -> page.startsWith("page") } },
    )
  }

  @Test fun asksTheSiteOnceADay() {
    assertEquals("page 1", open())
    site = { "page 2" }
    now += DAY - 1000
    assertEquals("page 1", open())
    assertEquals(1, requests)

    now += 1000
    assertEquals("page 2", open())
    assertEquals("page 2", open())
    assertEquals(2, requests)
  }

  @Test fun usesTheOldPageWhenTheSiteCannotBeReached() {
    open()
    now += 3 * DAY
    site = { throw IOException("offline") }
    assertEquals("page 1", open())

    // The old page doesn't count as new: the site is asked again next time.
    site = { "page 2" }
    assertEquals("page 2", open())
  }

  @Test fun failsWithoutASavedPage() {
    site = { throw IOException("offline") }
    assertThrows(IOException::class.java) { open() }
  }

  @Test fun doesNotSaveAPageWithoutTheContent() {
    site = { "down for maintenance" }
    assertNull(open())
    site = { "page 1" }
    assertEquals("page 1", open())

    now += DAY
    site = { "down for maintenance" }
    assertEquals("page 1", open())
    assertEquals(3, requests)
  }

  @Test fun asksAgainWhenTheClockWentBack() {
    open()
    now -= 2 * DAY
    site = { "page 2" }
    assertEquals("page 2", open())
  }

  private companion object {
    const val DAY = 24 * 60 * 60 * 1000L
  }
}
