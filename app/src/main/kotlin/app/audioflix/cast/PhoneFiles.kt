package app.audioflix.cast

import android.content.Context
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.PowerManager
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException

/**
 * A relay that reads files the way the player does, with [sources], and keeps the phone and its
 * Wi-Fi awake while a device plays from it.
 */
@OptIn(UnstableApi::class)
fun createFileRelay(context: Context, sources: () -> DataSource.Factory): FileRelay {
  val wake = context.getSystemService(PowerManager::class.java)
    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AudioFlix:cast").apply { setReferenceCounted(false) }
  @Suppress("DEPRECATION") // Its replacement only works with the screen on.
  val wifi = context.getSystemService(WifiManager::class.java)
    .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "AudioFlix:cast").apply { setReferenceCounted(false) }
  return FileRelay(
    open = { uri, position -> PlayerSource(sources().createDataSource(), uri, position) },
    keepAwake = { awake ->
      if (awake) {
        @Suppress("WakelockTimeout") // Titles can be hours long; let go when the device stops or pauses.
        wake.acquire()
        wifi.acquire()
      } else {
        if (wifi.isHeld) wifi.release()
        if (wake.isHeld) wake.release()
      }
    },
  )
}

@OptIn(UnstableApi::class)
private class PlayerSource(private val source: DataSource, uri: String, position: Long) : FileRelay.Source {
  override val length: Long = try {
    source.open(DataSpec.Builder().setUri(Uri.parse(uri)).setPosition(position).build())
      .let { if (it == C.LENGTH_UNSET.toLong()) -1 else it }
  } catch (e: IOException) {
    close()
    throw e
  } catch (e: RuntimeException) {
    // Such as another app's file that it no longer shares.
    close()
    throw IOException(e)
  }

  override fun read(buffer: ByteArray): Int =
    source.read(buffer, 0, buffer.size).let { if (it == C.RESULT_END_OF_INPUT) -1 else it }

  override fun close() {
    runCatching { source.close() }
  }
}
