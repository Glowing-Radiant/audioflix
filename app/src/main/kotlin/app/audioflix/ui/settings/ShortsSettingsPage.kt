package app.audioflix.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.audioflix.container
import app.audioflix.data.ShortsKinds
import app.audioflix.data.ShortsSettings
import app.audioflix.data.ShortsSource
import app.audioflix.ui.DropdownSelector

/** Settings › Shorts: what the feed is made from, and how it plays. */
@Composable
fun ShortsSettingsPage() {
  val container = LocalContext.current.container
  val settings = container.settings
  val shorts by settings.shorts.collectAsStateWithLifecycle()
  val feed by container.shorts.state.collectAsStateWithLifecycle()
  var forgotten by remember { mutableStateOf(false) }

  SwitchRow(
    title = "Show Shorts",
    description = "Adds a Shorts tab that plays short clips from your downloaded titles, one after " +
      "another, like Reels. Off by default.",
    checked = shorts.enabled,
    onChange = { settings.setShorts(shorts.copy(enabled = it)) },
  )
  if (!shorts.enabled) return

  HorizontalDivider()
  Heading("Feed")
  DropdownSelector(
    label = "Clips from",
    options = ShortsSource.entries,
    selected = shorts.source,
    optionLabel = { it.label },
    onSelect = { settings.setShorts(shorts.copy(source = it)) },
    modifier = Modifier.fillMaxWidth(),
  )
  Text(shorts.source.description, style = MaterialTheme.typography.bodySmall)
  DropdownSelector(
    label = "Kinds of titles",
    options = ShortsKinds.entries,
    selected = shorts.kinds,
    optionLabel = { it.label },
    onSelect = { settings.setShorts(shorts.copy(kinds = it)) },
    modifier = Modifier.fillMaxWidth(),
  )
  DropdownSelector(
    label = "Length of each short",
    options = ShortsSettings.CLIP_CHOICES,
    selected = shorts.clipSeconds,
    optionLabel = ::clipLength,
    onSelect = { settings.setShorts(shorts.copy(clipSeconds = it)) },
    modifier = Modifier.fillMaxWidth(),
  )
  if (shorts.source != ShortsSource.HEARD) {
    SwitchRow(
      title = "Avoid spoilers",
      description = "Never take a short from the last part of a title you haven't finished.",
      checked = shorts.avoidSpoilers,
      onChange = { settings.setShorts(shorts.copy(avoidSpoilers = it)) },
    )
  }
  Text(
    "Shorts only use titles downloaded to this phone. Changes here apply to the shorts made next; " +
      "the one playing carries on.",
    style = MaterialTheme.typography.bodySmall,
  )

  HorizontalDivider()
  Heading("Playing")
  SwitchRow(
    title = "Play the next short by itself",
    description = "When a short ends, go straight on to the next. Off pauses at the end of each one.",
    checked = shorts.autoAdvance,
    onChange = { settings.setShorts(shorts.copy(autoAdvance = it)) },
  )
  SwitchRow(
    title = "Whoosh at the start",
    description = "Each short comes in behind a short whoosh, like a trailer.",
    checked = shorts.whoosh,
    onChange = { settings.setShorts(shorts.copy(whoosh = it)) },
  )

  HorizontalDivider()
  Heading("Storage")
  DropdownSelector(
    label = "Space for shorts",
    options = ShortsSettings.STORAGE_CHOICES,
    selected = shorts.storageMb,
    optionLabel = ::storageSize,
    onSelect = { settings.setShorts(shorts.copy(storageMb = it)) },
    modifier = Modifier.fillMaxWidth(),
  )
  Text(
    "Shorts are kept between visits. When they take more than this, the ones you've heard are " +
      "removed, oldest first. Using ${storageUsed(feed.bytes)} now.",
    style = MaterialTheme.typography.bodySmall,
  )

  HorizontalDivider()
  Heading("Learning")
  SwitchRow(
    title = "Learn what you like",
    description = "Titles whose shorts you skip in the first few seconds come up less often; ones you " +
      "listen to the end, or continue from, come up more. What's learned stays on this phone.",
    checked = shorts.learn,
    onChange = { settings.setShorts(shorts.copy(learn = it)) },
  )
  OutlinedButton(onClick = {
    container.shorts.forget()
    forgotten = true
  }) { Text("Forget what Shorts has learned") }
  if (forgotten) {
    Text(
      "Forgotten. Every title has the same chance again, and earlier spots can come back.",
      style = MaterialTheme.typography.bodyMedium,
      modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
  }
}

/** "100 MB", "1 GB". */
internal fun storageSize(mb: Int): String = if (mb >= 1000 && mb % 1000 == 0) "${mb / 1000} GB" else "$mb MB"

private fun storageUsed(bytes: Long): String {
  val mb = bytes.toDouble() / ShortsSettings.MEGABYTE
  return when {
    bytes == 0L -> "nothing"
    mb < 1 -> "under 1 MB"
    else -> "${mb.toInt()} MB"
  }
}

/** "30 seconds", "1 minute", "1 and a half minutes", "2 minutes". */
internal fun clipLength(seconds: Int): String = when {
  seconds < 60 -> "$seconds seconds"
  seconds == 60 -> "1 minute"
  seconds % 60 == 0 -> "${seconds / 60} minutes"
  seconds == 90 -> "1 and a half minutes"
  else -> "${seconds / 60} minutes ${seconds % 60} seconds"
}
