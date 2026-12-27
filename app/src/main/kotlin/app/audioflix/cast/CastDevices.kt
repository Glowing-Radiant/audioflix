package app.audioflix.cast

import android.content.Context
import android.net.wifi.WifiManager
import com.google.android.gms.cast.framework.CastSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** A TV or speaker on the local network. [kind] is its model or type. */
data class CastDevice(val id: String, val name: String, val kind: String)

/** Where the sound comes out. */
sealed interface CastState {
  data object Phone : CastState
  data class Connecting(val device: CastDevice) : CastState
  data class Connected(val device: CastDevice) : CastState
}

/** The device picked, connected yet or not; null on the phone. */
val CastState.device: CastDevice?
  get() = when (this) {
    CastState.Phone -> null
    is CastState.Connecting -> device
    is CastState.Connected -> device
  }

/** What the playback service should play through: a device's [output], or the phone when null. */
class CastRoute(val output: RemoteOutput?, /** Keep playing after the change. */ val carryOn: Boolean)

/** Finds the devices on the local network and connects to one at a time. Main thread only. */
class CastDevices(private val context: Context, private val relay: FileRelay) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

  private val _devices = MutableStateFlow<List<CastDevice>>(emptyList())
  val devices: StateFlow<List<CastDevice>> = _devices.asStateFlow()

  private val _onNetwork = MutableStateFlow(true)
  /** Whether the phone is on a network that could have devices. Only kept up while scanning. */
  val onNetwork: StateFlow<Boolean> = _onNetwork.asStateFlow()

  private val _state = MutableStateFlow<CastState>(CastState.Phone)
  val state: StateFlow<CastState> = _state.asStateFlow()

  private val _route = MutableStateFlow(CastRoute(null, carryOn = true))
  val route: StateFlow<CastRoute> = _route.asStateFlow()

  /** Things to tell the user, already worded. */
  private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
  val messages: SharedFlow<String> = _messages.asSharedFlow()

  private val seen = SeenAddresses(context.getSharedPreferences("cast_devices", Context.MODE_PRIVATE))
  private val finder = CastFinder(seen)
  private var scan: Job? = null
  private var connectTimeout: Job? = null

  private val google: GoogleCast by lazy {
    GoogleCast(context, object : GoogleCast.Events {
      override fun onRoutesChanged() = refresh()
      override fun onStarted(session: CastSession) = started(session)
      override fun onStartFailed() = connectFailed()
      override fun onLost() = lost()
    })
  }

  fun startScan() {
    if (scan?.isActive == true) return
    google.startScan()
    refresh()
    scan = scope.launch {
      // Wi-Fi chips drop multicast to save power unless asked not to.
      val multicast = context.getSystemService(WifiManager::class.java)?.createMulticastLock("AudioFlix:search")
      multicast?.setReferenceCounted(false)
      runCatching { multicast?.acquire() }
      try {
        finder.run { _onNetwork.value = it }
      } finally {
        runCatching { multicast?.release() }
      }
    }
  }

  fun stopScan() {
    scan?.cancel()
    scan = null
    google.stopScan()
  }

  private fun refresh() {
    // Never drop the device in use from the list, even if a new search hasn't found it yet.
    _devices.value = (google.devices() + listOfNotNull(_state.value.device)).distinctBy { it.id }
      .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, CastDevice::name))
  }

  fun connect(device: CastDevice) {
    if (_state.value.device?.id == device.id) return
    if (_state.value != CastState.Phone) toPhone(carryOn = true)
    _state.value = CastState.Connecting(device)
    _messages.tryEmit("Connecting to ${device.name}")
    if (!google.connect(device)) return connectFailed()
    connectTimeout = scope.launch {
      delay(CONNECT_TIMEOUT_MS)
      google.disconnect()
      connectFailed()
    }
  }

  private fun started(session: CastSession) {
    // Null when given up on in the meantime.
    val device = (_state.value as? CastState.Connecting)?.device ?: return google.disconnect()
    connectTimeout?.cancel()
    seen.add(session.castDevice?.inetAddress)
    _state.value = CastState.Connected(device)
    _route.value = CastRoute(
      GoogleCastOutput(session, device.name, relay, scope, onRelease = { google.disconnect(session) }),
      carryOn = true,
    )
    _messages.tryEmit("Playing on ${device.name}")
  }

  private fun connectFailed() {
    connectTimeout?.cancel()
    val device = (_state.value as? CastState.Connecting)?.device ?: return
    _state.value = CastState.Phone
    _messages.tryEmit("Couldn't connect to ${device.name}")
  }

  /** The device went away by itself. Pause: the phone suddenly playing out loud isn't welcome. */
  private fun lost() {
    val device = (_state.value as? CastState.Connected)?.device ?: return
    toPhone(carryOn = false)
    _messages.tryEmit("${device.name} disconnected. Paused on this phone.")
  }

  /** Back to the phone's own sound. */
  fun disconnect() {
    if (_state.value == CastState.Phone) return
    toPhone(carryOn = true)
    _messages.tryEmit("Playing on this phone")
  }

  /** The playback service is going away, and the list with it. */
  fun shutDown() {
    if (_state.value != CastState.Phone) toPhone(carryOn = false)
  }

  private fun toPhone(carryOn: Boolean) {
    connectTimeout?.cancel()
    _state.value = CastState.Phone
    // The service takes over from the output, position and all, and releases it, which ends the
    // session. Before that there is only the attempt to connect to end.
    if (_route.value.output != null) _route.value = CastRoute(null, carryOn) else google.disconnect()
  }

  private companion object {
    const val CONNECT_TIMEOUT_MS = 25_000L
  }
}
