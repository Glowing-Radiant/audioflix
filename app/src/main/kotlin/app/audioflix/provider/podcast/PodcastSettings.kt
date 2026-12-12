package app.audioflix.provider.podcast

import android.content.SharedPreferences
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How often podcasts in the library are checked for new episodes. */
enum class EpisodeCheck(val label: String) {
  OFF("Never, only when I ask"),
  ON_OPEN("When AudioFlix opens"),
  DAILY("Every day, in the background"),
}

/** One of Apple's podcast categories, by its genre id. */
data class PodcastCategory(val id: Int, val name: String)

/**
 * The listener's choices for podcasts: where Featured and search look, what Featured shows, and how
 * podcasts in the library get new episodes. Kept in [prefs].
 */
class PodcastSettings(private val prefs: SharedPreferences) {
  private val _region = MutableStateFlow(prefs.getString(KEY_REGION, null))

  /** An Apple store country code ("in"), or null for the phone's own region. */
  val region: StateFlow<String?> = _region.asStateFlow()

  fun setRegion(value: String?) {
    prefs.edit().apply { if (value == null) remove(KEY_REGION) else putString(KEY_REGION, value) }.apply()
    _region.value = value
  }

  private val _language = MutableStateFlow(prefs.getString(KEY_LANGUAGE, null))

  /** A language code ("hi") whose popular podcasts Featured adds, or null for none. */
  val language: StateFlow<String?> = _language.asStateFlow()

  fun setLanguage(value: String?) {
    prefs.edit().apply { if (value == null) remove(KEY_LANGUAGE) else putString(KEY_LANGUAGE, value) }.apply()
    _language.value = value
  }

  private val _categories = MutableStateFlow(
    prefs.getString(KEY_CATEGORIES, null)
      ?.split(',')?.mapNotNull { it.trim().toIntOrNull() }?.filter { id -> CATEGORIES.any { it.id == id } }
      ?.toSet()
      ?: DEFAULT_CATEGORIES,
  )

  /** Apple genre ids that each get a section of top podcasts in Featured. */
  val categories: StateFlow<Set<Int>> = _categories.asStateFlow()

  fun setCategory(id: Int, shown: Boolean) {
    val next = if (shown) _categories.value + id else _categories.value - id
    prefs.edit().putString(KEY_CATEGORIES, next.joinToString(",")).apply()
    _categories.value = next
  }

  private val _episodeCheck = MutableStateFlow(
    prefs.getString(KEY_CHECK, null)?.let { runCatching { EpisodeCheck.valueOf(it) }.getOrNull() } ?: EpisodeCheck.ON_OPEN,
  )

  /** How often podcasts in the library are checked for new episodes. */
  val episodeCheck: StateFlow<EpisodeCheck> = _episodeCheck.asStateFlow()

  fun setEpisodeCheck(value: EpisodeCheck) {
    prefs.edit().putString(KEY_CHECK, value.name).apply()
    _episodeCheck.value = value
  }

  private val _downloadNew = MutableStateFlow(prefs.getBoolean(KEY_DOWNLOAD_NEW, true))

  /** Whether new episodes of a downloaded podcast are downloaded too when found. */
  val downloadNew: StateFlow<Boolean> = _downloadNew.asStateFlow()

  fun setDownloadNew(value: Boolean) {
    prefs.edit().putBoolean(KEY_DOWNLOAD_NEW, value).apply()
    _downloadNew.value = value
  }

  private val _lastCheck = MutableStateFlow(prefs.getLong(KEY_LAST_CHECK, 0L).takeIf { it > 0 })

  /** When podcasts in the library were last checked for new episodes, or null if never. */
  val lastCheck: StateFlow<Long?> = _lastCheck.asStateFlow()

  fun setLastCheck(at: Long) {
    prefs.edit().putLong(KEY_LAST_CHECK, at).apply()
    _lastCheck.value = at
  }

  /** The store country Featured and search use: the chosen one, else the phone's, else the US. */
  fun storeCountry(): String = region.value ?: phoneCountry() ?: "us"

  companion object {
    private const val KEY_REGION = "podcast.region"
    private const val KEY_LANGUAGE = "podcast.language"
    private const val KEY_CATEGORIES = "podcast.categories"
    private const val KEY_CHECK = "podcast.episodeCheck"
    private const val KEY_DOWNLOAD_NEW = "podcast.downloadNew"
    private const val KEY_LAST_CHECK = "podcast.lastCheck"

    /** Apple's podcast categories. */
    val CATEGORIES = listOf(
      PodcastCategory(1301, "Arts"),
      PodcastCategory(1321, "Business"),
      PodcastCategory(1303, "Comedy"),
      PodcastCategory(1304, "Education"),
      PodcastCategory(1483, "Fiction"),
      PodcastCategory(1511, "Government"),
      PodcastCategory(1512, "Health and Fitness"),
      PodcastCategory(1487, "History"),
      PodcastCategory(1305, "Kids and Family"),
      PodcastCategory(1502, "Leisure"),
      PodcastCategory(1310, "Music"),
      PodcastCategory(1489, "News"),
      PodcastCategory(1314, "Religion and Spirituality"),
      PodcastCategory(1533, "Science"),
      PodcastCategory(1324, "Society and Culture"),
      PodcastCategory(1545, "Sports"),
      PodcastCategory(1318, "Technology"),
      PodcastCategory(1488, "True Crime"),
      PodcastCategory(1309, "TV and Film"),
    )

    /** Shown until the listener picks their own: stories, laughs, and shows about film and TV. */
    val DEFAULT_CATEGORIES = setOf(1309, 1483, 1303)

    /** Countries with an Apple Podcasts store, to pick the region from. */
    val REGIONS = listOf(
      "ae", "ar", "at", "au", "bd", "be", "bg", "br", "ca", "ch", "cl", "co", "cz", "de", "dk", "eg", "es",
      "fi", "fr", "gb", "gr", "hk", "hu", "id", "ie", "il", "in", "it", "jp", "ke", "kr", "lk", "mx", "my",
      "ng", "nl", "no", "np", "nz", "pe", "ph", "pk", "pl", "pt", "ro", "sa", "se", "sg", "sk", "th", "tr",
      "tw", "ua", "us", "vn", "za",
    )

    /** Languages to pick for the Popular section, by ISO 639-1 code. */
    val LANGUAGES = listOf(
      "ar", "bn", "da", "de", "en", "es", "fi", "fr", "gu", "he", "hi", "it", "ja", "kn", "ko", "ml", "mr",
      "nl", "no", "pa", "pl", "pt", "ru", "sv", "ta", "te", "tr", "uk", "ur", "zh",
    )

    fun regionName(code: String): String =
      Locale("", code.uppercase()).getDisplayCountry(Locale.getDefault()).ifBlank { code.uppercase() }

    fun languageName(code: String): String =
      Locale(code).getDisplayLanguage(Locale.getDefault()).replaceFirstChar { it.titlecase(Locale.getDefault()) }.ifBlank { code }

    fun phoneCountry(): String? =
      Locale.getDefault().country.takeIf { it.length == 2 && it.all(Char::isLetter) }?.lowercase()
  }
}
