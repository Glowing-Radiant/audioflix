package app.audioflix.cast

import java.io.Closeable
import java.io.IOException
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Passes audio on to a cast device from the phone. Downloaded files are only here, and streams may
 * need things only the phone's player knows how to do, so everything cast goes through this.
 *
 * A tiny HTTP server that only ever serves the current file, at an unguessable address, and only
 * listens while a file needs it. It answers byte ranges, which devices use to seek.
 */
class FileRelay(
  /** Opens a file from a byte position; throws [IOException] if it can't. */
  private val open: (uri: String, position: Long) -> Source,
  /** Told whether something is being played from here, to keep the phone awake. */
  val keepAwake: (Boolean) -> Unit = {},
) {
  /** An open file. */
  interface Source : Closeable {
    /** Bytes from here to the end, or -1 when unknown. */
    val length: Long

    /** Reads some bytes into [buffer], returning how many, or -1 at the end. */
    fun read(buffer: ByteArray): Int
  }

  /** Where the device can fetch a file, and what kind it is. */
  data class Served(val address: String, val mimeType: String)

  private class File(val uri: String, val path: String, val served: Served, /** -1 when unknown. */ val size: Long)

  private val threads = Executors.newCachedThreadPool { Thread(it, "cast-relay").apply { isDaemon = true } }
  private val clients = ConcurrentHashMap<Socket, Future<*>>()
  private val lock = Any()
  private var server: ServerSocket? = null
  @Volatile private var current: File? = null

  /**
   * Starts serving [uri], instead of whatever was served before, to [device]. Blocks while it
   * looks at the file; throws [IOException] if that can't be opened.
   */
  fun serve(uri: String, device: InetAddress): Served {
    val start = ByteArray(SNIFF_BYTES)
    var filled = 0
    val size = open(uri, 0).use { source ->
      val buffer = ByteArray(SNIFF_BYTES)
      while (filled < SNIFF_BYTES) {
        val n = source.read(buffer)
        if (n < 0) break
        val used = n.coerceAtMost(SNIFF_BYTES - filled)
        buffer.copyInto(start, filled, 0, used)
        filled += used
      }
      source.length
    }
    val mimeType = AudioKind.of(start.copyOf(filled), uri)
    val host = addressFacing(device).hostAddress
    return synchronized(lock) {
      dropClients()
      val port = (server ?: ServerSocket(0).also { server = it; accept(it) }).localPort
      val path = "/${UUID.randomUUID()}"
      Served("http://$host:$port$path", mimeType).also { current = File(uri, path, it, size) }
    }
  }

  /** Stops serving at [address], unless something newer has replaced it already. */
  fun stop(address: String) = synchronized(lock) {
    if (current?.served?.address != address) return@synchronized
    current = null
    runCatching { server?.close() }
    server = null
    dropClients()
  }

  private fun dropClients() {
    for ((socket, job) in clients.entries.toList()) {
      clients.remove(socket)
      runCatching { socket.close() }
      job.cancel(true)
    }
  }

  private fun accept(server: ServerSocket) {
    threads.execute {
      while (!server.isClosed) {
        val socket = try { server.accept() } catch (_: IOException) { break }
        clients[socket] = threads.submit {
          try {
            socket.use(::answer)
          } catch (_: IOException) {
            // The device hung up, as it does on every seek, or the file couldn't be read any
            // further; the device then asks for the rest again.
          } finally {
            clients.remove(socket)
          }
        }
        // It may have finished before it was filed.
        if (socket.isClosed) clients.remove(socket)
      }
    }
  }

  private fun answer(socket: Socket) {
    socket.soTimeout = REQUEST_TIMEOUT_MS
    val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
    val request = input.readLine()?.split(' ') ?: return
    var range: String? = null
    while (true) {
      val line = input.readLine()
      if (line.isNullOrEmpty()) break
      if (line.startsWith("range:", ignoreCase = true)) range = line.substringAfter(':').trim()
    }

    val out = socket.getOutputStream()
    fun head(status: String, vararg headers: String) = out.write(
      buildString {
        append("HTTP/1.1 ").append(status).append("\r\n")
        headers.forEach { append(it).append("\r\n") }
        // The device's player is a web page, which may only read what allows it to.
        append("Access-Control-Allow-Origin: *\r\n")
        append("Access-Control-Allow-Headers: Content-Type, Accept-Encoding, Range\r\n")
        append("Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n")
        append("Cache-Control: no-store\r\nConnection: close\r\n\r\n")
      }.toByteArray(Charsets.ISO_8859_1),
    )

    val method = request.first()
    val file = current
    if (file == null || request.getOrNull(1) != file.path) return head("404 Not Found", "Content-Length: 0")
    if (method == "OPTIONS") return head("204 No Content", "Access-Control-Allow-Methods: GET, HEAD, OPTIONS")
    if (method != "GET" && method != "HEAD") return head("405 Method Not Allowed", "Content-Length: 0")

    val type = "Content-Type: ${file.served.mimeType}"
    if (file.size < 0) {
      // Not known how long it is, so it can only be played through.
      if (method == "HEAD") return head("200 OK", type, "Accept-Ranges: none")
      val source = try { open(file.uri, 0) } catch (_: IOException) { return head("502 Bad Gateway", "Content-Length: 0") }
      source.use {
        head("200 OK", type, "Accept-Ranges: none")
        copy(file, it, Long.MAX_VALUE, out::write)
      }
      return
    }

    val wanted = ByteRange.parse(range, file.size)
      ?: return head("416 Range Not Satisfiable", "Content-Range: bytes */${file.size}", "Content-Length: 0")
    val headers = arrayOf(type, "Accept-Ranges: bytes", "Content-Length: ${wanted.length}")
    fun start() = if (wanted.partial) {
      head("206 Partial Content", *headers, "Content-Range: bytes ${wanted.first}-${wanted.first + wanted.length - 1}/${file.size}")
    } else {
      head("200 OK", *headers)
    }
    if (method == "HEAD" || wanted.length == 0L) return start()
    val source = try { open(file.uri, wanted.first) } catch (_: IOException) { return head("502 Bad Gateway", "Content-Length: 0") }
    source.use {
      start()
      copy(file, it, wanted.length, out::write)
    }
  }

  private fun copy(file: File, source: Source, length: Long, write: (ByteArray, Int, Int) -> Unit) {
    val buffer = ByteArray(32 * 1024)
    var left = length
    while (left > 0 && current === file) {
      val n = source.read(buffer)
      if (n < 0) break
      val used = minOf(n.toLong(), left).toInt()
      write(buffer, 0, used)
      left -= used
    }
  }

  companion object {
    private const val REQUEST_TIMEOUT_MS = 10_000
    private const val SNIFF_BYTES = 64

    /** The phone's own IPv4 address on the network [device] is on. Sends nothing. */
    fun addressFacing(device: InetAddress): InetAddress {
      // A device known by its IPv6 address can still use the other kind, which fits in a URL.
      if (device !is Inet4Address) {
        localNetworks().flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address }?.let { return it }
      }
      return DatagramSocket().use { it.connect(device, 9); it.localAddress }
    }
  }
}

/** The part of a file a request asks for. [partial] is false when it's all of it, unasked. */
internal data class ByteRange(val first: Long, val length: Long, val partial: Boolean) {
  companion object {
    private val FORM = Regex("""bytes=(\d*)-(\d*)""")

    /** Reads a Range [header] for a file of [size] bytes; null when it asks for what isn't there. */
    fun parse(header: String?, size: Long): ByteRange? {
      val whole = ByteRange(0, size, partial = false)
      // A header that makes no sense, or asks for several parts, may be answered with the whole file.
      val (from, to) = FORM.matchEntire(header ?: return whole)?.destructured ?: return whole
      val first: Long
      val last: Long
      if (from.isEmpty()) {
        // The last so many bytes.
        val count = to.toLongOrNull() ?: return whole
        if (count == 0L) return null
        first = (size - count).coerceAtLeast(0)
        last = size - 1
      } else {
        first = from.toLongOrNull() ?: return null
        last = if (to.isEmpty()) size - 1 else minOf(to.toLongOrNull() ?: return whole, size - 1)
        if (to.isNotEmpty() && to.toLong() < first) return whole
      }
      if (first >= size) return null
      return ByteRange(first, last - first + 1, partial = true)
    }
  }
}

/** What kind of audio a file is, which cast devices want to be told. */
internal object AudioKind {
  /** By the file's first bytes: names can be missing (Google Drive) or wrong. [name] is second best. */
  fun of(start: ByteArray, name: String): String {
    fun has(text: String, at: Int = 0) =
      start.size >= at + text.length && text.indices.all { start[at + it] == text[it].code.toByte() }
    fun byte(at: Int) = start.getOrElse(at) { 0 }.toInt() and 0xFF
    return when {
      has("ID3") -> MP3
      has("ftyp", at = 4) -> MP4
      has("OggS") -> "audio/ogg"
      has("fLaC") -> "audio/flac"
      has("RIFF") && has("WAVE", at = 8) -> "audio/wav"
      byte(0) == 0x1A && byte(1) == 0x45 && byte(2) == 0xDF && byte(3) == 0xA3 -> "audio/webm"
      // Both start with a run of ones; the layer bits are never zero in an MP3.
      byte(0) == 0xFF && byte(1) and 0xF6 == 0xF0 -> "audio/aac"
      byte(0) == 0xFF && byte(1) and 0xE0 == 0xE0 -> MP3
      else -> when (name.substringBefore('?').substringAfterLast('.').lowercase()) {
        "m4a", "m4b", "mp4" -> MP4
        "aac" -> "audio/aac"
        "ogg", "oga", "opus" -> "audio/ogg"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        "mka" -> "audio/webm"
        else -> MP3
      }
    }
  }

  private const val MP3 = "audio/mpeg"
  private const val MP4 = "audio/mp4"
}
