package app.audioflix.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.audioflix.container
import app.audioflix.data.EqBand
import app.audioflix.data.EqCurve
import app.audioflix.data.Leveling
import app.audioflix.data.SPEAKER_HIGH_PASS_HZ
import app.audioflix.data.SoundOutput
import app.audioflix.data.SoundPreset
import app.audioflix.data.shortDecibels
import app.audioflix.data.spokenDecibels
import app.audioflix.ui.DropdownSelector
import kotlin.math.roundToInt

/** Settings › Sound: the equalizer and volume leveling, for the phone speaker and for headphones. */
@Composable
fun SoundSettingsPage() {
  val output by LocalContext.current.container.audioOutput.output.collectAsStateWithLifecycle()
  Text(
    "AudioFlix uses the setting for where the sound is going, and switches by itself when you connect " +
      "or disconnect headphones. Playing through: ${output.label.lowercase()}.",
    style = MaterialTheme.typography.bodyMedium,
  )
  SoundOutput.entries.forEach { each ->
    HorizontalDivider()
    Heading(if (each == output) "${each.label}, in use" else each.label)
    SoundProfileEditor(each)
  }
  HorizontalDivider()
  Text(
    "Headphones also covers other devices you connect, such as Bluetooth speakers and car audio. " +
      "These settings only change how AudioFlix sounds, not other apps or TalkBack.",
    style = MaterialTheme.typography.bodySmall,
  )
}

@Composable
private fun SoundProfileEditor(output: SoundOutput) {
  val settings = LocalContext.current.container.settings
  val sound by settings.sound.collectAsStateWithLifecycle()
  val profile = sound[output]

  DropdownSelector(
    label = "Equalizer",
    options = SoundPreset.forOutput(output),
    selected = profile.preset,
    optionLabel = { it.label },
    onSelect = { settings.setSound(output, profile.choose(it)) },
    modifier = Modifier.fillMaxWidth(),
  )
  Text(profile.preset.description, style = MaterialTheme.typography.bodySmall)

  if (profile.preset == SoundPreset.CUSTOM) {
    EqBand.entries.forEach { band ->
      BandSlider(band, profile.customGainsDb[band.ordinal]) { settings.setSound(output, profile.withGain(band, it)) }
    }
    SwitchRow(
      title = "Cut deep bass",
      description = "Removes bass below ${SPEAKER_HIGH_PASS_HZ.toInt()} hertz. Phone speakers can't play it, " +
        "so cutting it keeps them clear when loud.",
      checked = profile.customCutsDeepBass,
      onChange = { settings.setSound(output, profile.copy(customCutsDeepBass = it)) },
    )
    OutlinedButton(
      onClick = { settings.setSound(output, profile.copy(customGainsDb = EqCurve.FLAT.gainsDb)) },
      enabled = profile.customGainsDb != EqCurve.FLAT.gainsDb,
    ) { Text("Reset all bands to flat") }
  }

  DropdownSelector(
    label = "Volume leveling",
    options = Leveling.entries,
    selected = profile.leveling,
    optionLabel = { it.label },
    onSelect = { settings.setSound(output, profile.copy(leveling = it)) },
    modifier = Modifier.fillMaxWidth(),
  )
  Text(
    profile.leveling.description +
      if (profile.leveling == Leveling.OFF) "" else " Quiet sounds such as dialogue come up, loud ones such as explosions come down.",
    style = MaterialTheme.typography.bodySmall,
  )
}

/** One band, in 1 dB steps; TalkBack reads it as "Voice, 3 kilohertz, plus 4 decibels". */
@Composable
private fun BandSlider(band: EqBand, db: Int, onChange: (Int) -> Unit) {
  Column(Modifier.fillMaxWidth()) {
    Row(Modifier.fillMaxWidth().clearAndSetSemantics { }, horizontalArrangement = Arrangement.SpaceBetween) {
      Text("${band.label}, ${band.shortFrequency}", style = MaterialTheme.typography.bodyLarge)
      Text(shortDecibels(db), style = MaterialTheme.typography.bodyLarge)
    }
    Slider(
      value = db.toFloat(),
      onValueChange = { value -> value.roundToInt().takeIf { it != db }?.let(onChange) },
      valueRange = EqBand.MIN_DB.toFloat()..EqBand.MAX_DB.toFloat(),
      steps = EqBand.MAX_DB - EqBand.MIN_DB - 1,
      modifier = Modifier.semantics {
        contentDescription = band.spokenLabel
        stateDescription = spokenDecibels(db)
      },
    )
  }
}
