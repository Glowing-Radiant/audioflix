package app.audioflix.cast

import android.content.SharedPreferences
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Where Google Cast devices were found before, latest first. Kept on this phone only. A router
 * may stop passing searches on at any time, but a device can still be asked at its address.
 */
internal class SeenAddresses(private val load: () -> String?, private val save: (String) -> Unit) {
  constructor(prefs: SharedPreferences) : this(
    load = { prefs.getString(KEY, null) },
    save = { prefs.edit().putString(KEY, it).apply() },
  )

  @Synchronized
  fun all(): List<String> = load().orEmpty().split(',').filter { it.isNotEmpty() }

  @Synchronized
  fun add(address: InetAddress?) {
    val text = (address as? Inet4Address)?.hostAddress ?: return
    val before = all()
    val after = (listOf(text) + (before - text)).take(MAX)
    if (after != before) save(after.joinToString(","))
  }

  private companion object {
    const val KEY = "addresses"
    const val MAX = 8
  }
}
