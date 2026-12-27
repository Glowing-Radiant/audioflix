package app.audioflix.cast

import java.io.FileNotFoundException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class FileRelayTest {
  private val bytes = "ID3".toByteArray() + ByteArray(200_000) { (it % 251).toByte() }
  private var knowsLength = true
  private val relay = FileRelay(open = { uri, position ->
    if (uri != "file") throw FileNotFoundException(uri)
    object : FileRelay.Source {
      var at = position.toInt()
      override val length = if (knowsLength) bytes.size - position else -1L
      override fun read(buffer: ByteArray): Int {
        if (at >= bytes.size) return -1
        // In uneven pieces, as from a network.
        val n = minOf(buffer.size, bytes.size - at, 7_001)
        bytes.copyInto(buffer, 0, at, at + n)
        at += n
        return n
      }
      override fun close() = Unit
    }
  })
  private val here = InetAddress.getByName("127.0.0.1")

  private fun get(address: String, range: String? = null, method: String = "GET") =
    (URL(address).openConnection() as HttpURLConnection).apply {
      requestMethod = method
      range?.let { setRequestProperty("Range", it) }
    }

  @Test fun `the whole file, and what it is`() {
    val served = relay.serve("file", here)
    assertEquals("audio/mpeg", served.mimeType)
    val reply = get(served.address)
    assertEquals(200, reply.responseCode)
    assertEquals("audio/mpeg", reply.contentType)
    assertEquals("bytes", reply.getHeaderField("Accept-Ranges"))
    assertEquals(bytes.size, reply.contentLength)
    assertArrayEquals(bytes, reply.inputStream.readBytes())
    relay.stop(served.address)
  }

  @Test fun `a part of it, for seeking`() {
    val served = relay.serve("file", here)
    val middle = get(served.address, "bytes=1000-50999")
    assertEquals(206, middle.responseCode)
    assertEquals("bytes 1000-50999/${bytes.size}", middle.getHeaderField("Content-Range"))
    assertArrayEquals(bytes.copyOfRange(1000, 51_000), middle.inputStream.readBytes())
    val rest = get(served.address, "bytes=150000-")
    assertArrayEquals(bytes.copyOfRange(150_000, bytes.size), rest.inputStream.readBytes())
    val beyond = get(served.address, "bytes=${bytes.size}-")
    assertEquals(416, beyond.responseCode)
    assertEquals("bytes */${bytes.size}", beyond.getHeaderField("Content-Range"))
    relay.stop(served.address)
  }

  @Test fun `head has no body`() {
    val served = relay.serve("file", here)
    val reply = get(served.address, method = "HEAD")
    assertEquals(200, reply.responseCode)
    assertEquals(bytes.size, reply.contentLength)
    relay.stop(served.address)
  }

  @Test fun `a file of unknown length plays from the start`() {
    knowsLength = false
    val served = relay.serve("file", here)
    val reply = get(served.address, "bytes=0-")
    assertEquals(200, reply.responseCode)
    assertEquals("none", reply.getHeaderField("Accept-Ranges"))
    assertArrayEquals(bytes, reply.inputStream.readBytes())
    relay.stop(served.address)
  }

  @Test fun `only the current file, at its own address`() {
    val first = relay.serve("file", here)
    val second = relay.serve("file", here)
    assertEquals(404, get(first.address).responseCode)
    assertEquals(404, get(second.address.substringBeforeLast('/') + "/").responseCode)
    relay.stop(first.address)
    assertEquals("stopping the old one leaves the new one", 200, get(second.address).responseCode)
    relay.stop(second.address)
    // On Linux a closing port may take one more connection for a moment. That mustn't get the file.
    fun afterwards() = try { get(second.address).responseCode } catch (_: IOException) { null }
    val replies = generateSequence { afterwards() }.take(100).onEach { Thread.sleep(10) }.toList()
    assertEquals("nothing is served any more", emptyList<Int>(), replies.filter { it != 404 })
    assertNull("the port closes", afterwards())
  }

  @Test fun `a missing file is reported at once`() {
    assertThrows(FileNotFoundException::class.java) { relay.serve("gone", here) }
  }

  @Test fun `ranges are read`() {
    assertEquals(ByteRange(0, 100, false), ByteRange.parse(null, 100))
    assertEquals(ByteRange(0, 100, true), ByteRange.parse("bytes=0-", 100))
    assertEquals(ByteRange(10, 10, true), ByteRange.parse("bytes=10-19", 100))
    assertEquals(ByteRange(90, 10, true), ByteRange.parse("bytes=90-500", 100))
    assertEquals(ByteRange(95, 5, true), ByteRange.parse("bytes=-5", 100))
    assertEquals(ByteRange(0, 100, true), ByteRange.parse("bytes=-500", 100))
    assertNull(ByteRange.parse("bytes=100-", 100))
    assertNull(ByteRange.parse("bytes=-0", 100))
    for (odd in listOf("bytes=0-1,5-6", "lines=1-2", "bytes=-", "bytes=20-10")) {
      assertEquals(odd, ByteRange(0, 100, false), ByteRange.parse(odd, 100))
    }
  }

  @Test fun `kinds of audio are told by the first bytes, then the name`() {
    fun of(vararg start: Int, name: String = "x") = AudioKind.of(ByteArray(start.size) { start[it].toByte() }, name)
    assertEquals("audio/mpeg", of(0xFF, 0xFB, 0x90, 0))
    assertEquals("audio/aac", of(0xFF, 0xF1, 0x50, 0x80))
    assertEquals("audio/webm", of(0x1A, 0x45, 0xDF, 0xA3))
    assertEquals("audio/mp4", AudioKind.of("\u0000\u0000\u0000\u0020ftypM4B ".toByteArray(), "book.mp3"))
    assertEquals("audio/ogg", AudioKind.of("OggS".toByteArray(), "x"))
    assertEquals("audio/flac", AudioKind.of("fLaC".toByteArray(), "x"))
    assertEquals("audio/wav", AudioKind.of("RIFF1234WAVE".toByteArray(), "x"))
    assertEquals("audio/mp4", of(name = "https://example.com/a.M4B?x=1"))
    assertEquals("audio/mpeg", of(1, 2, 3))
  }
}
