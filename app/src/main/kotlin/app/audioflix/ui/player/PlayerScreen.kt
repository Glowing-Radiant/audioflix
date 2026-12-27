package app.audioflix.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Forward5
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Replay5
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Replay30
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.audioflix.R
import app.audioflix.cast.CastState
import app.audioflix.container
import app.audioflix.data.Leveling
import app.audioflix.data.SoundPreset
import app.audioflix.data.SoundProfile
import app.audioflix.ui.LocalSnackbar
import kotlinx.coroutines.launch
import app.audioflix.player.PlayerUiState
import app.audioflix.ui.formatDuration
import app.audioflix.ui.library.addedText
import app.audioflix.ui.spokenDuration

private val speeds = listOf(0.75f, 1f, 1.1f, 1.25f, 1.5f, 1.75f, 2f)

private fun speedLabel(speed: Float) = if (speed % 1f == 0f) "${speed.toInt()}x" else "${speed}x"

/** The icon that matches how far the skip button moves. */
private fun skipBackIcon(seconds: Int) = when (seconds) {
  5 -> Icons.Filled.Replay5
  10 -> Icons.Filled.Replay10
  30 -> Icons.Filled.Replay30
  else -> Icons.Filled.Replay
}

private fun skipForwardIcon(seconds: Int) = when (seconds) {
  5 -> Icons.Filled.Forward5
  10 -> Icons.Filled.Forward10
  30 -> Icons.Filled.Forward30
  else -> Icons.AutoMirrored.Filled.Forward
}

/** A skip button's icon, with custom art for the 15-second interval Material doesn't ship. */
@Composable
private fun SkipIcon(seconds: Int, forward: Boolean) {
  val painter = when {
    seconds == 15 && forward -> painterResource(R.drawable.ic_forward_15)
    seconds == 15 -> painterResource(R.drawable.ic_replay_15)
    forward -> rememberVectorPainter(skipForwardIcon(seconds))
    else -> rememberVectorPainter(skipBackIcon(seconds))
  }
  Icon(
    painter = painter,
    contentDescription = if (forward) "Forward $seconds seconds" else "Back $seconds seconds",
  )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PlayerScreen(onBack: () -> Unit, onOpenItem: (String) -> Unit, onOpenSoundSettings: () -> Unit) {
  val container = LocalContext.current.container
  val player = container.player
  val state by player.state.collectAsStateWithLifecycle()
  val skip by container.settings.skipIntervals.collectAsStateWithLifecycle()
  val cast by container.cast.state.collectAsStateWithLifecycle()

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text("Now playing") },
        navigationIcon = {
          IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
        },
        actions = { CastButton() },
      )
    },
  ) { padding ->
    if (!state.hasMedia) {
      Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
        Text("Nothing is playing", style = MaterialTheme.typography.bodyLarge)
      }
      return@Scaffold
    }
    Column(
      Modifier.padding(padding).fillMaxSize().padding(24.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      Spacer(Modifier.weight(1f))
      Text(
        state.itemTitle,
        style = MaterialTheme.typography.headlineSmall,
        textAlign = TextAlign.Center,
        modifier = Modifier.semantics { heading() },
      )
      val noun = state.trackNoun
      if (state.trackCount > 1) {
        if (state.partTitle.isNotEmpty()) {
          Text(state.partTitle, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
        }
        Text(state.trackTitle, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(
          "${noun.replaceFirstChar(Char::uppercase)} ${state.trackIndex + 1} of ${state.trackCount}",
          style = MaterialTheme.typography.labelLarge,
        )
      }
      // Announced as soon as playback fails, e.g. when a stream can't be loaded.
      Box(Modifier.semantics { liveRegion = LiveRegionMode.Assertive }) {
        state.error?.let {
          Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        }
      }
      Spacer(Modifier.weight(1f))

      SeekBar(state, onSeek = player::seekTo)

      Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(onClick = player::previous, modifier = Modifier.size(56.dp)) {
          Icon(Icons.Filled.SkipPrevious, contentDescription = if (state.trackCount > 1) "Previous $noun" else "Restart")
        }
        IconButton(onClick = player::seekBack, modifier = Modifier.size(56.dp)) {
          SkipIcon(skip.backSeconds, forward = false)
        }
        FilledIconButton(onClick = player::togglePlayPause, modifier = Modifier.size(80.dp)) {
          Icon(
            if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
            contentDescription = if (state.isPlaying) "Pause" else "Play",
            modifier = Modifier.size(40.dp),
          )
        }
        IconButton(onClick = player::seekForward, modifier = Modifier.size(56.dp)) {
          SkipIcon(skip.forwardSeconds, forward = true)
        }
        IconButton(
          onClick = player::next,
          enabled = state.trackIndex < state.trackCount - 1,
          modifier = Modifier.size(56.dp),
        ) {
          Icon(Icons.Filled.SkipNext, contentDescription = "Next $noun")
        }
      }

      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        SpeedButton(state.speed, onSelect = player::setSpeed)
        // The equalizer and leveling work on the phone's own sound; a cast device gets the file as it is.
        if (cast !is CastState.Connected) SoundButton(onOpenSoundSettings)
        SleepTimerButton(noun = noun, severalTracks = state.trackCount > 1)
        state.itemKey?.let { key -> OutlinedButton(onClick = { onOpenItem(key) }) { Text("${noun.replaceFirstChar(Char::uppercase)}s and details") } }
      }
      state.itemKey?.let { AddToLibraryButton(it, state.itemTitle) }
      state.previewOf?.let { key ->
        Button(onClick = { player.play(key) }) { Text("Play the full title") }
      }
      Spacer(Modifier.height(8.dp))
    }
  }
}

/** Shown while the title playing was only streamed, so it can be kept in the library. */
@Composable
private fun AddToLibraryButton(itemKey: String, title: String) {
  val library = LocalContext.current.container.library
  val snackbar = LocalSnackbar.current
  val scope = rememberCoroutineScope()
  val entry by remember(itemKey) { library.observe(itemKey) }.collectAsStateWithLifecycle(null)
  if (entry?.item?.inLibrary != false) return
  OutlinedButton(onClick = {
    scope.launch {
      val copying = library.addToLibrary(itemKey)
      snackbar.showSnackbar(addedText(title, copying))
    }
  }) { Text("Add to library") }
}

@Composable
private fun SeekBar(state: PlayerUiState, onSeek: (Long) -> Unit) {
  // While dragging, show the drag position instead of the live one.
  var dragging by remember { mutableStateOf<Float?>(null) }
  val duration = state.durationMs.coerceAtLeast(1)
  val fraction = dragging ?: (state.positionMs.toFloat() / duration).coerceIn(0f, 1f)
  val shownPosition = (fraction * duration).toLong()

  Column(Modifier.fillMaxWidth()) {
    Slider(
      value = fraction,
      onValueChange = { dragging = it },
      onValueChangeFinished = {
        dragging?.let { onSeek((it * duration).toLong()) }
        dragging = null
      },
      enabled = state.durationMs > 0,
      modifier = Modifier.semantics {
        contentDescription = "Playback position"
        stateDescription = "${spokenDuration(shownPosition)} of ${spokenDuration(state.durationMs)}"
      },
    )
    Row(Modifier.fillMaxWidth().clearAndSetSemantics { }, horizontalArrangement = Arrangement.SpaceBetween) {
      Text(formatDuration(shownPosition), style = MaterialTheme.typography.labelMedium)
      Text("-" + formatDuration(state.durationMs - shownPosition), style = MaterialTheme.typography.labelMedium)
    }
  }
}

@Composable
private fun SpeedButton(speed: Float, onSelect: (Float) -> Unit) {
  var open by remember { mutableStateOf(false) }
  Box {
    TextButton(
      onClick = { open = true },
      modifier = Modifier.semantics { contentDescription = "Playback speed ${speedLabel(speed)}" },
    ) { Text(speedLabel(speed)) }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
      speeds.forEach { s ->
        DropdownMenuItem(
          text = { Text(speedLabel(s)) },
          leadingIcon = if (s == speed) ({ Icon(Icons.Filled.Check, contentDescription = null) }) else null,
          onClick = {
            onSelect(s)
            open = false
          },
          modifier = if (s == speed) Modifier.semantics { stateDescription = "Current" } else Modifier,
        )
      }
    }
  }
}

/** The sound for the output in use (phone speaker or headphones), changeable without leaving the player. */
@Composable
private fun SoundButton(onOpenSettings: () -> Unit) {
  val container = LocalContext.current.container
  val output by container.audioOutput.output.collectAsStateWithLifecycle()
  val sound by container.settings.sound.collectAsStateWithLifecycle()
  val profile = sound[output]
  var open by remember { mutableStateOf(false) }

  fun update(changed: SoundProfile) {
    container.settings.setSound(output, changed)
    open = false
  }

  @Composable
  fun Choice(label: String, selected: Boolean, onClick: () -> Unit) = DropdownMenuItem(
    text = { Text(label) },
    leadingIcon = if (selected) ({ Icon(Icons.Filled.Check, contentDescription = null) }) else null,
    onClick = onClick,
    modifier = if (selected) Modifier.semantics { stateDescription = "Current" } else Modifier,
  )

  Box {
    TextButton(
      onClick = { open = true },
      modifier = Modifier.semantics {
        contentDescription = "Sound for ${output.label.lowercase()}: ${profile.summary}"
      },
    ) { Text("Sound") }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
      SoundPreset.entries.forEach { preset ->
        Choice(preset.label, preset == profile.preset) { update(profile.choose(preset)) }
      }
      HorizontalDivider()
      Leveling.entries.forEach { leveling ->
        val label = if (leveling == Leveling.OFF) "Volume leveling off" else "${leveling.label} volume leveling"
        Choice(label, leveling == profile.leveling) { update(profile.copy(leveling = leveling)) }
      }
      HorizontalDivider()
      DropdownMenuItem(
        text = { Text("Sound settings") },
        onClick = {
          open = false
          onOpenSettings()
        },
      )
    }
  }
}

@Composable
fun MiniPlayer(state: PlayerUiState, onTogglePlay: () -> Unit, onOpen: () -> Unit) {
  Surface(tonalElevation = 3.dp) {
    Row(
      Modifier
        .fillMaxWidth()
        .clickable(onClickLabel = "Open player", onClick = onOpen)
        .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(Modifier.weight(1f)) {
        Text(state.itemTitle, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val sub = if (state.trackCount > 1) state.trackTitle else formatDuration(state.positionMs) + " / " + formatDuration(state.durationMs)
        Text(
          sub,
          style = MaterialTheme.typography.bodySmall,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = if (state.trackCount > 1) Modifier else Modifier.clearAndSetSemantics { },
        )
      }
      IconButton(onClick = onTogglePlay) {
        Icon(
          if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
          contentDescription = if (state.isPlaying) "Pause" else "Play",
        )
      }
    }
  }
}
