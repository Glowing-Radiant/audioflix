package app.audioflix.ui.player

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.audioflix.cast.CastState
import app.audioflix.cast.device
import app.audioflix.container
import app.audioflix.ui.LocalSnackbar
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Opens the list of TVs and speakers to play on; its state says which one is in use. */
@Composable
fun CastButton() {
  val context = LocalContext.current
  val state by context.container.cast.state.collectAsStateWithLifecycle()
  val snackbar = LocalSnackbar.current
  val scope = rememberCoroutineScope()
  var open by remember { mutableStateOf(false) }

  val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    if (granted) {
      open = true
    } else {
      scope.launch {
        snackbar.currentSnackbarData?.dismiss()
        val result = snackbar.showSnackbar(
          "To cast, AudioFlix needs the Nearby devices permission",
          actionLabel = "Open settings",
          duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed) {
          context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
          )
        }
      }
    }
  }

  IconButton(
    onClick = { if (mayUseLocalNetwork(context)) open = true else permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) },
    modifier = Modifier.semantics {
      when (val s = state) {
        CastState.Phone -> Unit
        is CastState.Connecting -> stateDescription = "Connecting to ${s.device.name}"
        is CastState.Connected -> stateDescription = "Playing on ${s.device.name}"
      }
    },
  ) {
    Icon(if (state is CastState.Connected) Icons.Filled.CastConnected else Icons.Filled.Cast, contentDescription = "Cast")
  }
  if (open) CastDialog(onClose = { open = false })
}

/** From Android 17, reaching other devices on the Wi-Fi needs the user's permission. */
private fun mayUseLocalNetwork(context: Context): Boolean =
  Build.VERSION.SDK_INT < LOCAL_NETWORK_SDK ||
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

@Composable
private fun CastDialog(onClose: () -> Unit) {
  val cast = LocalContext.current.container.cast
  val devices by cast.devices.collectAsStateWithLifecycle()
  val state by cast.state.collectAsStateWithLifecycle()
  val onNetwork by cast.onNetwork.collectAsStateWithLifecycle()
  var searchedAWhile by remember { mutableStateOf(false) }

  DisposableEffect(Unit) {
    cast.startScan()
    onDispose { cast.stopScan() }
  }
  LaunchedEffect(onNetwork) {
    searchedAWhile = false
    delay(SEARCH_MS)
    searchedAWhile = true
  }

  AlertDialog(
    onDismissRequest = onClose,
    title = { Text("Play on") },
    text = {
      Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
        Choice("This phone", kind = null, selected = state == CastState.Phone) {
          cast.disconnect()
          onClose()
        }
        devices.forEach { device ->
          key(device.id) {
            Choice(device.name, device.kind, selected = state.device?.id == device.id) {
              cast.connect(device)
              onClose()
            }
          }
        }
        if (devices.isEmpty()) {
          Text(
            when {
              !onNetwork -> "This phone isn't on Wi-Fi"
              searchedAWhile -> "No TVs or speakers found yet"
              else -> "Searching for TVs and speakers"
            },
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
          )
        }
      }
    },
    confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
  )
}

@Composable
private fun Choice(name: String, kind: String?, selected: Boolean, onClick: () -> Unit) {
  Row(
    Modifier
      .fillMaxWidth()
      .heightIn(min = 56.dp)
      .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    RadioButton(selected = selected, onClick = null)
    Column(Modifier.padding(start = 16.dp)) {
      Text(name, style = MaterialTheme.typography.bodyLarge)
      if (kind != null && kind != name) Text(kind, style = MaterialTheme.typography.bodySmall)
    }
  }
}

private const val LOCAL_NETWORK_SDK = 37
private const val SEARCH_MS = 12_000L
