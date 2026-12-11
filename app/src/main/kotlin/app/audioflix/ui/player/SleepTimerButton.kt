package app.audioflix.ui.player

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.audioflix.container
import app.audioflix.data.SleepTimerSettings
import app.audioflix.player.SleepTimerState
import app.audioflix.ui.LocalSnackbar
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The sleep timer on the player. A tap turns it on at the default length, or off when it's running.
 * A long press (or TalkBack's actions) opens the other choices: another length, the end of this
 * episode, or more time.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SleepTimerButton(noun: String, severalTracks: Boolean) {
  val container = LocalContext.current.container
  val timer = container.sleepTimer
  // The countdown changes several times a second; the button only needs whole minutes.
  val state by remember(timer) {
    timer.state.map { it.shown() }.distinctUntilChanged()
  }.collectAsStateWithLifecycle(Shown.Off)
  val settings by container.settings.sleepTimer.collectAsStateWithLifecycle()
  val snackbar = LocalSnackbar.current
  val scope = rememberCoroutineScope()
  var open by remember { mutableStateOf(false) }
  val endTarget = if (severalTracks) "this $noun" else "this title"

  fun say(text: String) {
    scope.launch {
      snackbar.currentSnackbarData?.dismiss()
      snackbar.showSnackbar(text)
    }
  }

  val spoken = when (val s = state) {
    Shown.Off -> "Off"
    Shown.EndOfTrack -> "At the end of $endTarget"
    is Shown.MinutesLeft -> "${sleepMinutes(s.minutes)} left"
  }
  val shown = when (val s = state) {
    Shown.Off -> "Sleep timer"
    Shown.EndOfTrack -> "Sleep: end of ${if (severalTracks) noun else "title"}"
    is Shown.MinutesLeft -> "Sleep: ${s.minutes} min"
  }

  Box {
    Box(
      Modifier
        .minimumInteractiveComponentSize()
        .clip(RoundedCornerShape(20.dp))
        .combinedClickable(
          onClickLabel = if (state == Shown.Off) "turn on for ${sleepMinutes(settings.defaultMinutes)}" else "turn off",
          onLongClickLabel = "choose a length",
          onLongClick = { open = true },
          onClick = {
            if (timer.toggle(settings.defaultMinutes)) {
              say("Sleep timer on, ${sleepMinutes(settings.defaultMinutes)}")
            } else {
              say("Sleep timer off")
            }
          },
        )
        .semantics {
          role = Role.Button
          contentDescription = "Sleep timer"
          stateDescription = spoken
          customActions = listOf(CustomAccessibilityAction("Sleep timer options") { open = true; true })
        }
        .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
      Text(shown, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
      fun choose(text: String, action: () -> Unit) {
        action()
        open = false
        say(text)
      }
      if (state != Shown.Off) {
        DropdownMenuItem(text = { Text("Turn off") }, onClick = { choose("Sleep timer off") { timer.stop() } })
      }
      if (state is Shown.MinutesLeft) {
        DropdownMenuItem(
          text = { Text("Add $ADD_MINUTES minutes") },
          onClick = {
            choose("Sleep timer, ${sleepMinutes((state as Shown.MinutesLeft).minutes + ADD_MINUTES)} left") { timer.add(ADD_MINUTES) }
          },
        )
      }
      if (state != Shown.Off) HorizontalDivider()
      SleepTimerSettings.MINUTE_CHOICES.forEach { minutes ->
        val isDefault = minutes == settings.defaultMinutes
        DropdownMenuItem(
          text = { Text(if (isDefault) "${sleepMinutes(minutes)} (default)" else sleepMinutes(minutes)) },
          onClick = { choose("Sleep timer on, ${sleepMinutes(minutes)}") { timer.start(minutes) } },
        )
      }
      DropdownMenuItem(
        text = { Text("End of $endTarget") },
        leadingIcon = if (state == Shown.EndOfTrack) ({ Icon(Icons.Filled.Check, contentDescription = null) }) else null,
        onClick = { choose("Sleep timer on, until the end of $endTarget") { timer.startEndOfTrack() } },
        modifier = if (state == Shown.EndOfTrack) Modifier.semantics { stateDescription = "Current" } else Modifier,
      )
    }
  }
}

/** The timer as the button shows it: a countdown only in whole minutes, so it changes once a minute. */
private sealed interface Shown {
  data object Off : Shown
  data object EndOfTrack : Shown
  data class MinutesLeft(val minutes: Int) : Shown
}

private fun SleepTimerState.shown(): Shown = when (this) {
  SleepTimerState.Off -> Shown.Off
  SleepTimerState.EndOfTrack -> Shown.EndOfTrack
  is SleepTimerState.Counting -> Shown.MinutesLeft(minutesLeft)
}

private const val ADD_MINUTES = 10

/** "5 minutes", "1 hour", "90 minutes". */
fun sleepMinutes(n: Int) = when {
  n % 60 == 0 && n >= 60 -> if (n == 60) "1 hour" else "${n / 60} hours"
  n == 1 -> "1 minute"
  else -> "$n minutes"
}
