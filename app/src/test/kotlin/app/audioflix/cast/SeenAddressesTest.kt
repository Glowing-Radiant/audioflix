package app.audioflix.cast

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Test

class SeenAddressesTest {
  private var stored: String? = null
  private var saves = 0
  private val seen = SeenAddresses({ stored }, { stored = it; saves++ })
  private fun add(address: String) = seen.add(InetAddress.getByName(address))

  @Test fun `the latest comes first, once`() {
    assertEquals(emptyList<String>(), seen.all())
    add("192.0.2.1"); add("192.0.2.2"); add("192.0.2.1")
    assertEquals(listOf("192.0.2.1", "192.0.2.2"), seen.all())
    add("192.0.2.1")
    assertEquals("nothing new to save", 3, saves)
  }

  @Test fun `only a few are kept, and none that can't go in a link`() {
    for (i in 1..12) add("192.0.2.$i")
    add("2001:db8::1")
    seen.add(null)
    assertEquals((12 downTo 5).map { "192.0.2.$it" }, seen.all())
  }
}
