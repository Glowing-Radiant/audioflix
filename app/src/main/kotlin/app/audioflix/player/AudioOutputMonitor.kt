package app.audioflix.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import app.audioflix.data.SoundOutput
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether media is playing through the phone speaker or headphones, kept up to date as devices
 * connect and disconnect. Wired, USB and Bluetooth devices all count as headphones: Android can't
 * tell Bluetooth headphones from a Bluetooth speaker without an extra permission.
 */
class AudioOutputMonitor(context: Context) {
  private val audio = context.getSystemService(AudioManager::class.java)
  private val handler = Handler(Looper.getMainLooper())

  /** Only for the delayed checks, so clearing them leaves device callbacks alone. */
  private val settle = Handler(Looper.getMainLooper())
  private val _output = MutableStateFlow(current())
  val output: StateFlow<SoundOutput> = _output.asStateFlow()

  private val callback = object : AudioDeviceCallback() {
    override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refreshSoon()
    override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refreshSoon()
  }

  init {
    audio.registerAudioDeviceCallback(callback, handler)
  }

  /** Checks the output again, e.g. when playback starts. */
  fun refresh() {
    _output.value = current()
  }

  // Media moves to a new device a moment after it connects, so look again shortly after.
  private fun refreshSoon() {
    refresh()
    settle.removeCallbacksAndMessages(null)
    ROUTE_SETTLE_DELAYS_MS.forEach { settle.postDelayed({ refresh() }, it) }
  }

  private fun current(): SoundOutput {
    val devices = routedDevices() ?: audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
    return if (devices.any { it.type in HEADPHONE_TYPES }) SoundOutput.HEADPHONES else SoundOutput.SPEAKER
  }

  /** Where media actually goes right now, on Android 13 and later; null when unknown. */
  private fun routedDevices(): List<AudioDeviceInfo>? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
    return try {
      audio.getAudioDevicesForAttributes(MEDIA).takeIf { it.isNotEmpty() }
    } catch (_: RuntimeException) {
      null
    }
  }

  private companion object {
    val MEDIA: AudioAttributes = AudioAttributes.Builder()
      .setUsage(AudioAttributes.USAGE_MEDIA)
      .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
      .build()

    val ROUTE_SETTLE_DELAYS_MS = listOf(500L, 2_000L)

    /** Everything that isn't the phone's own speaker or earpiece. */
    val HEADPHONE_TYPES = setOf(
      AudioDeviceInfo.TYPE_WIRED_HEADSET,
      AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
      AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
      AudioDeviceInfo.TYPE_USB_DEVICE,
      AudioDeviceInfo.TYPE_USB_ACCESSORY,
      AudioDeviceInfo.TYPE_USB_HEADSET,
      AudioDeviceInfo.TYPE_LINE_ANALOG,
      AudioDeviceInfo.TYPE_LINE_DIGITAL,
      AudioDeviceInfo.TYPE_AUX_LINE,
      AudioDeviceInfo.TYPE_DOCK,
      AudioDeviceInfo.TYPE_HDMI,
      AudioDeviceInfo.TYPE_HDMI_ARC,
      AudioDeviceInfo.TYPE_HEARING_AID,
      AudioDeviceInfo.TYPE_BLE_HEADSET,
      AudioDeviceInfo.TYPE_BLE_SPEAKER,
      AudioDeviceInfo.TYPE_BLE_BROADCAST,
    )
  }
}
