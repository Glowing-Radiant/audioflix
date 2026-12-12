package app.audioflix.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.audioflix.container
import app.audioflix.data.FolderRefresh
import app.audioflix.provider.podcast.EpisodeCheck
import app.audioflix.provider.podcast.EpisodeChecker
import app.audioflix.provider.podcast.PodcastProvider
import app.audioflix.provider.podcast.PodcastSettings
import app.audioflix.ui.DropdownSelector
import app.audioflix.ui.folders.errorMessage
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** The Podcasts page's own settings: region and Featured, and checking for new episodes. */
@Composable
internal fun PodcastSettingsSection(provider: PodcastProvider) {
  val container = LocalContext.current.container
  val settings = provider.settings
  val region by settings.region.collectAsStateWithLifecycle()
  val language by settings.language.collectAsStateWithLifecycle()
  val categories by settings.categories.collectAsStateWithLifecycle()
  val check by settings.episodeCheck.collectAsStateWithLifecycle()
  val downloadNew by settings.downloadNew.collectAsStateWithLifecycle()
  val lastCheck by settings.lastCheck.collectAsStateWithLifecycle()
  val checking by container.episodeChecker.running.collectAsStateWithLifecycle()
  var outcome by remember { mutableStateOf<String?>(null) }

  HorizontalDivider()
  Heading("Featured and search")
  val phoneRegion = PodcastSettings.phoneCountry()?.let(PodcastSettings::regionName) ?: "United States"
  DropdownSelector(
    label = "Region",
    options = listOf<String?>(null) + PodcastSettings.REGIONS.sortedBy(PodcastSettings::regionName),
    selected = region,
    optionLabel = { it?.let(PodcastSettings::regionName) ?: "Phone's region, $phoneRegion" },
    onSelect = settings::setRegion,
    modifier = Modifier.fillMaxWidth(),
  )
  Text(
    "Featured lists Apple Podcasts' top podcasts in this region, and search looks in its Apple Podcasts " +
      "store first, so local podcasts and languages come up.",
    style = MaterialTheme.typography.bodySmall,
  )
  DropdownSelector(
    label = "Popular in a language",
    options = listOf<String?>(null) + PodcastSettings.LANGUAGES.sortedBy(PodcastSettings::languageName),
    selected = language,
    optionLabel = { it?.let(PodcastSettings::languageName) ?: "None" },
    onSelect = settings::setLanguage,
    modifier = Modifier.fillMaxWidth(),
  )
  Text(
    "Adds a section of podcasts popular in this language, from the fyyd podcast directory. fyyd knows " +
      "English and German podcasts best; for other languages, choosing a region where the language is " +
      "spoken finds more.",
    style = MaterialTheme.typography.bodySmall,
  )
  Heading("Categories in Featured")
  Column {
    PodcastSettings.CATEGORIES.forEach { category ->
      CheckboxRow(category.name, checked = category.id in categories) { settings.setCategory(category.id, it) }
    }
  }
  Text(
    "Each category you tick adds its top podcasts in your region to Featured. Fewer categories load faster.",
    style = MaterialTheme.typography.bodySmall,
  )

  HorizontalDivider()
  Heading("New episodes")
  DropdownSelector(
    label = "Check podcasts in your library",
    options = EpisodeCheck.entries,
    selected = check,
    optionLabel = { it.label },
    onSelect = settings::setEpisodeCheck,
    modifier = Modifier.fillMaxWidth(),
  )
  Text(
    "Whole podcasts in your library are checked. A streamed one gets its new episodes straight away. " +
      "Every day, in the background, sends a notification when it finds new episodes.",
    style = MaterialTheme.typography.bodySmall,
  )
  SwitchRow(
    title = "Download new episodes of downloaded podcasts",
    description = "When a podcast you downloaded has new episodes, download them too, so they're ready " +
      "offline. They follow the Wi-Fi only setting under Downloads.",
    checked = downloadNew,
    onChange = settings::setDownloadNew,
  )
  Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
    Button(
      onClick = {
        outcome = null
        container.appScope.launch {
          outcome = try {
            outcomeText(container.episodeChecker.check())
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            "Couldn't check. ${errorMessage(e)}"
          }
        }
      },
      enabled = !checking,
    ) { Text("Check now") }
  }
  // Said when a check finishes, since the button stays where it is.
  Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
    when {
      checking -> Text("Checking your podcasts…")
      outcome != null -> Text(outcome!!)
    }
  }
  Text(
    lastCheck?.let { "Last checked ${dateTime(it)}." } ?: "Not checked yet.",
    style = MaterialTheme.typography.bodySmall,
  )
}

/** A choice that's ticked or not: the whole row is one checkbox for TalkBack. */
@Composable
private fun CheckboxRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
  Row(
    Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange).padding(vertical = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Checkbox(checked = checked, onCheckedChange = null)
    Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 12.dp))
  }
}

private fun outcomeText(result: FolderRefresh): String {
  if (result.checked == 0) return "There are no whole podcasts in your library to check. Add one from its page in Browse."
  val found = EpisodeChecker.foundText(result) + "."
  val failed = when (result.failed) {
    0 -> ""
    1 -> " 1 podcast couldn't be read."
    else -> " ${result.failed} podcasts couldn't be read."
  }
  return found + failed
}

private fun dateTime(at: Long): String =
  DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
    .format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))
