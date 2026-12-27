package app.audioflix.cast

import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.io.StringReader
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import org.xml.sax.InputSource

/** Networks devices can be found on: not the phone itself, and not VPNs or mobile data. */
internal fun localNetworks(): List<NetworkInterface> =
  runCatching { NetworkInterface.getNetworkInterfaces().toList() }.getOrDefault(emptyList())
    .filter { runCatching { it.isUp && !it.isLoopback && !it.isPointToPoint && it.supportsMulticast() }.getOrDefault(false) }

/**
 * Helps Play services find Google Cast devices on Wi-Fi that loses their announcements.
 *
 * Play services does the finding, by multicast DNS, and offers no way to add a device by hand.
 * Some routers don't pass those messages on between Wi-Fi devices over IPv4. So this asks as well,
 * over IPv6 too and in a way that devices answer straight to this phone, and then repeats their
 * answers on the phone itself, where Play services is listening.
 *
 * A device that doesn't answer even that may still answer an SSDP search, which is a different
 * message. Its description then has all that's needed to write the announcement for it.
 *
 * And when no search gets through at all, devices found before are asked at the address they had.
 *
 * Play services ignores devices without an IPv4 address, and some TVs leave it out of their
 * answers. The last two ways then tell which address belongs there.
 */
internal class CastFinder(private val seen: SeenAddresses) {
  /** A network as it is now: after a drop it may come back as another. */
  private data class Place(val name: String, val index: Int, val own: Inet4Address)

  /**
   * Keeps asking on every local network until cancelled, also on those that come, or come back,
   * later on. Tells [onNetwork] whether there is any.
   */
  suspend fun run(onNetwork: (Boolean) -> Unit) = withContext(Dispatchers.IO) {
    coroutineScope {
      val searches = HashMap<Place, Job>()
      while (isActive) {
        val places = HashMap<Place, NetworkInterface>()
        for (net in localNetworks()) {
          val own = net.inetAddresses.asSequence().filterIsInstance<Inet4Address>().firstOrNull() ?: continue
          places[Place(net.name, net.index, own)] = net
        }
        onNetwork(places.isNotEmpty())
        for (gone in searches.keys - places.keys) searches.remove(gone)?.cancel()
        for ((place, net) in places) {
          if (searches[place]?.isActive == true) continue
          searches[place] = launch {
            try {
              searchOn(net, place.own)
            } catch (e: IOException) {
              // Tried again on the next round, if the network is still there.
              Log.w(TAG, "Can't search ${net.name}", e)
            }
          }
        }
        delay(NETWORK_CHECK_MS)
      }
    }
  }

  private suspend fun searchOn(net: NetworkInterface, own: Inet4Address) = coroutineScope {
    val speaksV6 = net.inetAddresses.asSequence().any { it is Inet6Address }
    val groups = listOfNotNull(Mdns.GROUP_V4, Mdns.GROUP_V6.takeIf { speaksV6 })
      .map { InetSocketAddress(InetAddress.getByName(it), Mdns.PORT) }
    // Not on the mDNS port: that is what makes devices answer straight to this socket.
    MulticastSocket(0).use { ask ->
      ask.networkInterface = net
      ask.soTimeout = 500
      MulticastSocket(InetSocketAddress(own, 0)).use { repeat ->
        repeat.networkInterface = net
        // Never leaves the phone.
        repeat.timeToLive = 0
        fun announce(message: ByteArray) = repeat.send(DatagramPacket(message, message.size, groups.first()))
        val search = Ssdp.SEARCH.toByteArray()
        val searchGroup = InetSocketAddress(Ssdp.ADDRESS, Ssdp.PORT)
        /** Devices whose own, complete answer came through, by id. */
        val answered: MutableSet<String> = ConcurrentHashMap.newKeySet()
        /** Answers that lack an IPv4 address, by device id. */
        val incomplete = ConcurrentHashMap<String, ByteArray>()
        val addresses = ConcurrentHashMap<String, Inet4Address>()
        /** What devices say about themselves, by their address. */
        val described = ConcurrentHashMap<Inet4Address, CastDescription>()
        /** Repeats what the device at [address] says about itself, unless it has spoken. */
        fun announceFor(address: Inet4Address) {
          val device = described[address] ?: CastDescription.fetch(address)?.also { described[address] = it } ?: return
          seen.add(address)
          addresses[device.id] = address
          if (device.id in answered) return
          val own = incomplete[device.id]?.let { Mdns.withAddress(it, address) }
          announce(own ?: Mdns.announcement(device, address))
        }
        val failed = HashSet<String>()
        fun send(what: String, packet: DatagramPacket) {
          runCatching { ask.send(packet) }.onFailure {
            if (failed.add("$what ${packet.address}")) Log.w(TAG, "Can't send $what to ${packet.address}: $it")
          }
        }
        val buffer = ByteArray(9_000)
        val startedAt = System.nanoTime() / 1_000_000
        var nextAt = startedAt
        while (isActive) {
          val now = System.nanoTime() / 1_000_000
          if (now >= nextAt) {
            send("SSDP", DatagramPacket(search, search.size, searchGroup))
            for (group in groups) for (question in Mdns.CAST_QUESTIONS) {
              // One kind of address failing mustn't stop the other.
              send("mDNS", DatagramPacket(question, question.size, group))
            }
            if (now - startedAt >= PATIENCE_MS || incomplete.isNotEmpty()) for (address in seen.all()) launch {
              // Apart from the rest: one that is off keeps us waiting. By now the
              // search may be over and the socket closed.
              runCatching {
                announceFor(InetAddress.getByName(address) as Inet4Address)
              }
            }
            nextAt = now + 3_000
          }
          val packet = DatagramPacket(buffer, buffer.size)
          try { ask.receive(packet) } catch (_: SocketTimeoutException) { continue }
          val message = buffer.copyOf(packet.length)
          val copy = Mdns.castAnswer(message)
          if (copy != null) {
            val id = Mdns.deviceId(copy)
            seen.add(packet.address)
            if (id == null || Mdns.hasAddress(copy)) {
              id?.let(answered::add)
              announce(copy)
            } else {
              incomplete[id] = copy
              announce(addresses[id]?.let { Mdns.withAddress(copy, it) } ?: copy)
            }
            continue
          }
          // Devices speak best for themselves, so give them time to.
          if (now - startedAt < PATIENCE_MS && incomplete.isEmpty()) continue
          val sender = packet.address as? Inet4Address ?: continue
          if (!Ssdp.isCastReply(String(message), sender.hostAddress.orEmpty())) continue
          announceFor(sender)
        }
      }
    }
  }

  private companion object {
    const val TAG = "CastFinder"
    const val PATIENCE_MS = 4_000
    const val NETWORK_CHECK_MS = 2_000L
  }
}

/** The search TVs answer when they don't answer [Mdns]: a "DIAL" one, which Cast devices know. */
internal object Ssdp {
  const val ADDRESS = "239.255.255.250"
  const val PORT = 1900
  const val SEARCH = "M-SEARCH * HTTP/1.1\r\nHOST: $ADDRESS:$PORT\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\n" +
    "ST: urn:dial-multiscreen-org:service:dial:1\r\n\r\n"

  /**
   * Whether [reply] is a Cast device's. Its description must be on the device that sent the
   * reply, so nothing on the network can point the app at some other address.
   */
  fun isCastReply(reply: String, sender: String): Boolean {
    val lines = reply.lines()
    if ("200" !in lines.first()) return false
    val location = lines.firstOrNull { it.startsWith("location:", ignoreCase = true) }?.substringAfter(':')?.trim()
    val uri = runCatching { URI(location.orEmpty()) }.getOrNull() ?: return false
    return uri.scheme.equals("http", ignoreCase = true) && uri.host == sender && uri.port == CastDescription.PORT
  }
}

/** What a Cast device says about itself in its description. [id] is 32 hex digits. */
internal data class CastDescription(val id: String, val name: String, val model: String) {
  companion object {
    /** Cast devices serve their description here; TVs may have others for other services. */
    const val PORT = 8008
    const val PATH = "/ssdp/device-desc.xml"

    private const val TIMEOUT_MS = 3_000
    private const val MAX_REPLY_BYTES = 512 * 1024
    private const val END = "</root>"

    /**
     * Asks the device at [address] for its description; null if it has none. By hand, because
     * it's plain http, which the app otherwise doesn't allow anywhere.
     */
    fun fetch(address: InetAddress, port: Int = PORT): CastDescription? = try {
      Socket().use { socket ->
        socket.soTimeout = TIMEOUT_MS
        socket.connect(InetSocketAddress(address, port), TIMEOUT_MS)
        // Some TVs don't answer HTTP/1.0 at all.
        val request = "GET $PATH HTTP/1.1\r\nHost: ${address.hostAddress}:$port\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().write(request.toByteArray())
        val reply = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        // Nor do they all hang up when they're done, so stop at the end of the description.
        while (reply.size() < MAX_REPLY_BYTES && END !in reply.toString("UTF-8")) {
          val n = socket.getInputStream().read(buffer)
          if (n < 0) break
          reply.write(buffer, 0, n)
        }
        parseReply(reply.toString("UTF-8"))
      }
    } catch (_: IOException) {
      null
    }

    /** From an HTTP reply, headers included. */
    fun parseReply(reply: String): CastDescription? {
      if (" 200" !in reply.lineSequence().first()) return null
      return parse(reply.substringAfter("\r\n\r\n", "").substringBeforeLast(END) + END)
    }

    fun parse(xml: String): CastDescription? {
      // Descriptions have no use for document types, which can pull in other files.
      if ("<!DOCTYPE" in xml) return null
      val root = runCatching {
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(InputSource(StringReader(xml.trim()))).documentElement
      }.getOrNull() ?: return null
      fun value(tag: String): String {
        val all = root.getElementsByTagName("*")
        return (0 until all.length).asSequence().map(all::item).filterIsInstance<Element>()
          .firstOrNull { it.nodeName.substringAfter(':') == tag }?.textContent?.trim().orEmpty()
      }
      val id = value("UDN").removePrefix("uuid:").replace("-", "").lowercase()
      val name = value("friendlyName")
      if (name.isBlank() || !id.matches(Regex("[0-9a-f]{32}"))) return null
      return CastDescription(id, name, value("modelName").ifBlank { "Google Cast" })
    }
  }
}

/** The little of multicast DNS (RFC 6762) that [CastFinder] needs. */
internal object Mdns {
  const val PORT = 5353
  const val GROUP_V4 = "224.0.0.251"
  const val GROUP_V6 = "ff02::fb"

  private const val CAST = "_googlecast._tcp.local"
  private const val MEDIA_APP = "_CC1AD845._sub.$CAST"
  private const val CAST_PORT = 8009
  private const val TYPE_A = 1
  private const val TYPE_PTR = 12
  private const val TYPE_TXT = 16
  private const val TYPE_SRV = 33
  private const val TYPE_OPT = 41
  private const val HEADER = 12
  private const val LIFETIME_S = 120

  /** Any Cast device, and those that can run the standard media app this app uses. */
  val CAST_QUESTIONS: List<ByteArray> = listOf(question(CAST), question(MEDIA_APP))

  fun question(name: String): ByteArray = ByteArrayOutputStream().apply {
    write(byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
    write(encode(name.split('.')))
    write(byteArrayOf(0, TYPE_PTR.toByte(), 0, 1))
  }.toByteArray()

  /** The announcement [device], at [address], would make itself. */
  fun announcement(device: CastDescription, address: Inet4Address): ByteArray {
    val type = CAST.split('.')
    val instance = encode(listOf(fit("${device.model.replace(' ', '-')}-${device.id}", device.id)) + type)
    val host = encode(listOf(device.id, "local"))
    val text = ByteArrayOutputStream().apply {
      // ca=5: plays sound and video.
      for (entry in listOf("id=${device.id}", "ve=05", "md=${device.model}", "fn=${device.name}", "ca=5", "st=0")) {
        val bytes = entry.toByteArray()
        // Rather no entry than half a letter; the ones that matter are always short.
        if (bytes.size > 255) continue
        write(bytes.size)
        write(bytes)
      }
    }.toByteArray()
    val port = byteArrayOf(0, 0, 0, 0, (CAST_PORT shr 8).toByte(), CAST_PORT.toByte())
    return ByteArrayOutputStream().apply {
      write(byteArrayOf(0, 0, 0x84.toByte(), 0, 0, 0, 0, 5, 0, 0, 0, 0))
      record(encode(type), TYPE_PTR, instance)
      record(encode(MEDIA_APP.split('.')), TYPE_PTR, instance)
      record(instance, TYPE_SRV, port + host)
      record(instance, TYPE_TXT, text)
      record(host, TYPE_A, address.address)
    }.toByteArray()
  }

  private fun ByteArrayOutputStream.record(name: ByteArray, type: Int, data: ByteArray) {
    write(name)
    write(byteArrayOf(0, type.toByte(), 0, 1, 0, 0, 0, LIFETIME_S.toByte(), (data.size shr 8).toByte(), data.size.toByte()))
    write(data)
  }

  /** One part of a name can have 63 bytes. */
  private fun fit(label: String, otherwise: String) = if (label.toByteArray().size <= 63) label else otherwise

  private fun encode(labels: List<String>): ByteArray = ByteArrayOutputStream().apply {
    for (label in labels) {
      val bytes = label.toByteArray()
      write(bytes.size)
      write(bytes)
    }
    write(0)
  }.toByteArray()

  /** The id in a Cast device's answer. The entry has 35 bytes, and "#" is that length. */
  fun deviceId(message: ByteArray): String? =
    Regex("#id=([0-9a-fA-F]{32})").find(String(message, Charsets.ISO_8859_1))?.groupValues?.get(1)?.lowercase()

  /**
   * [message] made ready to repeat, or null if it isn't a Cast device's answer. Answers sent
   * straight to one asker may be marked to be forgotten within 10 seconds, too short to connect
   * in; this gives them the usual two minutes.
   */
  fun castAnswer(message: ByteArray): ByteArray? = try {
    val out = message.copyOf()
    val isAnswer = message.u16(2) and 0x800F == 0x8000
    var cast = false
    if (isAnswer) message.forEachRecord { name, type, end ->
      if (type == TYPE_PTR && (name.equals(CAST, true) || name.endsWith(".$CAST", true))) cast = true
      val lifetime = (message.u16(end + 4) shl 16) or message.u16(end + 6)
      // Zero means the device is leaving.
      if (type != TYPE_OPT && lifetime in 1 until LIFETIME_S) {
        out[end + 4] = 0; out[end + 5] = 0; out[end + 6] = 0; out[end + 7] = LIFETIME_S.toByte()
      }
    }
    out[0] = 0; out[1] = 0
    out.takeIf { cast }
  } catch (_: IndexOutOfBoundsException) {
    null
  }

  /** Whether the [answer] of a device says what its IPv4 address is. */
  fun hasAddress(answer: ByteArray): Boolean {
    var found = false
    answer.forEachRecord { _, type, _ -> if (type == TYPE_A) found = true }
    return found
  }

  /** [answer] with the device's IPv4 [address] added; unchanged if it doesn't name its host. */
  fun withAddress(answer: ByteArray, address: Inet4Address): ByteArray {
    var host: String? = null
    // Priority, weight and port come before the host's name.
    answer.forEachRecord { _, type, end -> if (type == TYPE_SRV) host = answer.name(end + 10 + 6).first }
    val name = host ?: return answer
    return ByteArrayOutputStream().apply {
      write(answer)
      record(encode(name.split('.')), TYPE_A, address.address)
    }.toByteArray().also {
      val count = answer.u16(10) + 1
      it[10] = (count shr 8).toByte()
      it[11] = count.toByte()
    }
  }

  /** Calls [action] with each record's name, type, and where its name ends and its type begins. */
  private inline fun ByteArray.forEachRecord(action: (name: String, type: Int, end: Int) -> Unit) {
    var at = HEADER
    repeat(u16(4)) { at = name(at).second + 4 }
    repeat(u16(6) + u16(8) + u16(10)) {
      val (name, end) = name(at)
      at = end + 10 + u16(end + 8)
      if (at > size) throw IndexOutOfBoundsException()
      action(name, u16(end), end)
    }
  }

  private fun ByteArray.u8(at: Int) = this[at].toInt() and 0xFF
  private fun ByteArray.u16(at: Int) = (u8(at) shl 8) or u8(at + 1)

  /** The name at [start], and where what follows it begins. */
  private fun ByteArray.name(start: Int): Pair<String, Int> {
    val labels = mutableListOf<String>()
    var at = start
    var end = -1
    while (true) {
      val length = u8(at)
      when {
        length == 0 -> return labels.joinToString(".") to (if (end < 0) at + 1 else end)
        length >= 0xC0 -> {
          // The rest of the name was already written earlier. Only ever go back, so this ends.
          val target = u16(at) and 0x3FFF
          if (target >= at) throw IndexOutOfBoundsException()
          if (end < 0) end = at + 2
          at = target
        }
        else -> {
          if (at + 1 + length > size || labels.size > 127) throw IndexOutOfBoundsException()
          labels += String(this, at + 1, length)
          at += 1 + length
        }
      }
    }
  }
}
