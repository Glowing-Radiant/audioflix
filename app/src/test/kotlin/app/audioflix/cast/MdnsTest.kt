package app.audioflix.cast

import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MdnsTest {
  private val question = Mdns.question("_googlecast._tcp.local")

  /** Laid out like a real TV's answer: question repeated, names shortened to pointers. */
  private fun answer(type: Int = 12, ttl: Int = 10, flags: Int = 0x84, base: ByteArray = question): ByteArray =
    ByteArrayOutputStream().apply {
      write(byteArrayOf(0, 7, flags.toByte(), 0, 0, 1, 0, 1, 0, 0, 0, 2))
      write(base, 12, base.size - 12)
      record(type, ttl, byteArrayOf(2, 'T'.code.toByte(), 'V'.code.toByte(), 0xC0.toByte(), 12))
      record(16, 4500, byteArrayOf(5) + "fn=TV".toByteArray())
      record(41, 10, byteArrayOf())
    }.toByteArray()

  private fun ByteArrayOutputStream.record(type: Int, ttl: Int, data: ByteArray) {
    write(byteArrayOf(0xC0.toByte(), 12, 0, type.toByte(), 0, 1, 0, 0, (ttl shr 8).toByte(), ttl.toByte(), 0, data.size.toByte()))
    write(data)
  }

  @Test fun `answer is kept, with a longer life only where it was short`() {
    val original = answer()
    val copy = Mdns.castAnswer(original)!!
    val first = question.size
    val expected = original.copyOf().also { it[1] = 0; it[first + 9] = 120 }
    assertArrayEquals(expected, copy)
  }

  @Test fun `a device saying goodbye is passed on as that`() {
    val copy = Mdns.castAnswer(answer(ttl = 0))!!
    assertEquals(0, copy[question.size + 9].toInt())
  }

  @Test fun `the media app's own question is understood too`() {
    assertNotNull(Mdns.castAnswer(answer(base = Mdns.question("_CC1AD845._sub._googlecast._tcp.local"))))
  }

  @Test fun `anything else is ignored`() {
    assertNull(Mdns.castAnswer(question))
    assertNull(Mdns.castAnswer(answer(flags = 0)))
    assertNull(Mdns.castAnswer(answer(type = 1)))
    assertNull(Mdns.castAnswer(answer(base = Mdns.question("_printer._tcp.local"))))
    assertNull(Mdns.castAnswer(answer(base = Mdns.question("not_googlecast._tcp.local"))))
  }

  @Test fun `an announcement is written from a device's description`() {
    val xml = """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device>
      <friendlyName>Tom &amp; Ana's TV</friendlyName><modelName>Mi TV</modelName>
      <UDN>uuid:0123ABCD-4567-89ab-cdef-0123456789ab</UDN></device></root>"""
    val id = "0123abcd456789abcdef0123456789ab"
    val device = CastDescription.parse(xml)!!
    assertEquals(CastDescription(id, "Tom & Ana's TV", "Mi TV"), device)

    val message = Mdns.announcement(device, InetAddress.getByName("192.168.1.4") as Inet4Address)
    // Reads back as a Cast answer, right to its last byte, and nothing in it needs changing.
    assertArrayEquals(message, Mdns.castAnswer(message))
    assertNull(Mdns.castAnswer(message.copyOf(message.size - 1)))
    assertEquals(id, Mdns.deviceId(message))
    assertArrayEquals(byteArrayOf(192.toByte(), 168.toByte(), 1, 4), message.copyOfRange(message.size - 4, message.size))
    val text = String(message, Charsets.UTF_8)
    for (part in listOf("Mi-TV-$id", "fn=Tom & Ana's TV", "md=Mi TV")) assertTrue(part, part in text)
  }

  @Test fun `a very long model name still gives a valid announcement`() {
    val device = CastDescription("0".repeat(32), "TV", "x".repeat(300))
    assertNotNull(Mdns.castAnswer(Mdns.announcement(device, InetAddress.getByName("10.0.0.2") as Inet4Address)))
  }

  @Test fun `only a Cast device's own description counts`() {
    fun reply(location: String) = "HTTP/1.1 200 OK\r\nLOCATION: $location\r\nST: x\r\n\r\n"
    assertTrue(Ssdp.isCastReply(reply("http://192.168.1.4:8008/ssdp/device-desc.xml"), "192.168.1.4"))
    assertFalse("another service", Ssdp.isCastReply(reply("http://192.168.1.4:56790/dd.xml"), "192.168.1.4"))
    assertFalse("another device", Ssdp.isCastReply(reply("http://192.168.1.9:8008/ssdp/device-desc.xml"), "192.168.1.4"))
    assertFalse(Ssdp.isCastReply("NOTIFY * HTTP/1.1", "192.168.1.4"))
    assertFalse(Ssdp.isCastReply("", "192.168.1.4"))
    assertNull(CastDescription.parse("<root><device><friendlyName>TV</friendlyName><UDN>uuid:other</UDN></device></root>"))
    assertNull(CastDescription.parse("not xml"))
  }

  @Test fun `a description is read from the device's reply`() {
    val xml = "<root><device><friendlyName>TV</friendlyName><UDN>uuid:${"a".repeat(32)}</UDN></device></root>"
    assertEquals(CastDescription("a".repeat(32), "TV", "Google Cast"), CastDescription.parseReply("HTTP/1.0 200 OK\r\nA: b\r\n\r\n$xml"))
    assertNull(CastDescription.parseReply("HTTP/1.0 404 Not Found\r\n\r\n$xml"))
    assertNull(CastDescription.parseReply(""))
  }

  @Test fun `a TV that only knows HTTP 1_1 and never hangs up is understood`() {
    val xml = "<root><device><friendlyName>TV</friendlyName><UDN>uuid:${"b".repeat(32)}</UDN></device></root>"
    ServerSocket(0).use { server ->
      val held = mutableListOf<Socket>()
      thread(isDaemon = true) {
        val socket = server.accept().also(held::add)
        if ("HTTP/1.1" in socket.getInputStream().bufferedReader().readLine()) {
          socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${xml.length}\r\n\r\n$xml\r\n".toByteArray())
        }
      }
      val here = InetAddress.getByName("127.0.0.1")
      assertEquals(CastDescription("b".repeat(32), "TV", "Google Cast"), CastDescription.fetch(here, server.localPort))
      held.forEach(Socket::close)
    }
  }

  @Test fun `broken messages are ignored`() {
    val whole = answer()
    for (length in 0 until whole.size) assertNull("$length bytes", Mdns.castAnswer(whole.copyOf(length)))
    // A name that points at itself must not loop.
    val loop = whole.copyOf().also { it[question.size + 1] = question.size.toByte() }
    assertNull(Mdns.castAnswer(loop))
  }

  @Test fun `an answer without an IPv4 address gets one`() {
    val address = InetAddress.getByName("192.0.2.7") as Inet4Address
    // Priority, weight, port 8009, then the host "box.local".
    val service = byteArrayOf(0, 0, 0, 0, 0x1F, 0x49, 3) + "box".toByteArray() + byteArrayOf(5) + "local".toByteArray() + byteArrayOf(0)
    val answer = answer().let { a ->
      a[11] = 3
      a + ByteArrayOutputStream().apply { record(33, 120, service) }.toByteArray()
    }
    assertFalse(Mdns.hasAddress(answer))

    val complete = Mdns.withAddress(answer, address)
    assertTrue(Mdns.hasAddress(complete))
    assertEquals(4, complete[11].toInt())
    assertArrayEquals("the rest is as it was", answer.copyOfRange(12, answer.size), complete.copyOfRange(12, answer.size))
    val added = byteArrayOf(3) + "box".toByteArray() + byteArrayOf(5) + "local".toByteArray() +
      byteArrayOf(0, 0, 1, 0, 1, 0, 0, 0, 120, 0, 4) + address.address
    assertArrayEquals(added, complete.copyOfRange(answer.size, complete.size))
    assertNotNull("still a Cast answer", Mdns.castAnswer(complete))
  }

  @Test fun `an answer that doesn't name its host is left alone`() {
    assertArrayEquals(answer(), Mdns.withAddress(answer(), InetAddress.getByName("192.0.2.7") as Inet4Address))
  }

  @Test fun `an announcement has an address`() {
    val device = CastDescription("0123456789abcdef0123456789abcdef", "TV", "Box")
    assertTrue(Mdns.hasAddress(Mdns.announcement(device, InetAddress.getByName("192.0.2.7") as Inet4Address)))
  }
}
