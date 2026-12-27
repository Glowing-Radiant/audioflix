package app.audioflix.ui.settings

import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import app.audioflix.container
import app.audioflix.data.Leveling
import app.audioflix.data.SPEAKER_HIGH_PASS_HZ
import app.audioflix.data.ShortsSource
import app.audioflix.data.SoundPreset
import app.audioflix.provider.FolderProvider

/**
 * Settings › Help: the manual. Screens keep to their controls, so what a control does, and the
 * details behind it, are explained here instead, one heading per topic so TalkBack users can jump
 * between headings.
 */
@Composable
fun HelpPage() {
  val providers = LocalContext.current.container.providers.all

  Topic("Playing and adding titles")
  Para("Stream plays a title now over the internet, without adding it to your library. It takes no space on the phone.")
  Para("Add to library keeps it in your library to stream later, with your listening progress.")
  Para("Download saves it to the phone so you can listen offline. Zip files are unpacked; they can't be streamed.")
  Para(
    "For a folder on your phone, Play plays it where it is, and Add to library keeps it in your library " +
      "while it stays in the folder: if the files are moved or deleted, AudioFlix can't play them any more. " +
      "Copy into AudioFlix keeps a copy of its own. Zip files are only included when copying.",
  )
  Para(
    "Playing a whole folder or podcast plays everything in it as one title, subfolders included; a podcast " +
      "plays oldest episode first. More options adds it to your library or downloads it. A streamed title can " +
      "be downloaded later from its page, and its page checks for new files.",
  )
  Para("Play preview makes a trailer of about a minute from a title's most dramatic moments, with effects.")

  Topic("Sources")
  providers.filterIsInstance<FolderProvider>().forEach { provider ->
    Para("${provider.displayName}: ${provider.linkHelp}")
  }
  providers.filter { it.requiresLogin }.forEach { provider ->
    Para(
      "${provider.displayName}: browsing works without an account; sign in under Settings, Sources to download. " +
        "Your password is only sent to ${provider.displayName} and is not stored on this device.",
    )
  }
  Para(
    "Faster downloads, set for each source, use several connections at once. Turn it off for a source " +
      "if its downloads keep failing.",
  )

  Topic("Podcasts")
  Para(
    "Featured lists Apple Podcasts' top podcasts in your region, overall and in each category you tick. " +
      "Fewer categories load faster. The region also decides which Apple Podcasts store search looks in " +
      "first, so local podcasts and languages come up.",
  )
  Para(
    "Popular in a language adds podcasts popular in that language, from the fyyd podcast directory. fyyd " +
      "knows English and German podcasts best; for other languages, choosing a region where the language " +
      "is spoken finds more.",
  )
  Para(
    "Checking for new episodes looks at every whole podcast in your library. A streamed one gets its new " +
      "episodes straight away. A downloaded one downloads them too, if Download new episodes is on. Every " +
      "day, in the background, sends a notification when it finds new episodes.",
  )

  Topic("Playback")
  Para(
    "Skip back and forward set how far the player's buttons move; the lock screen and headset controls " +
      "use the same amounts.",
  )
  Para(
    "Auto-rewind goes back a little when you play again after a pause, further after a long pause. It " +
      "also applies to pauses from phone calls, headphones being unplugged, and the app being closed, and " +
      "never goes back past the start of the current track.",
  )
  Para(
    "The sleep timer length is what the player's Sleep timer button starts. Touch and hold that button for " +
      "other lengths or the end of the episode. The timer only counts down while something is playing, so " +
      "pausing holds it.",
  )

  Topic("Casting")
  Para(
    "Cast, at the top of the player, plays on a TV or speaker with Google Cast on the same Wi-Fi. The first " +
      "time, Android asks to let AudioFlix find nearby devices. To come back to the phone, choose Cast, then " +
      "This phone.",
  )
  Para(
    "Everything you can play can be cast, downloaded or streamed. The TV gets the sound from your phone, so " +
      "keep the phone on the same Wi-Fi. Your place is kept, and the player, lock screen and headset " +
      "controls and the volume keys control the TV.",
  )
  Para(
    "Sound settings, the fades of the sleep timer and the sound between shorts only work on the phone. The " +
      "sleep timer still pauses the TV.",
  )

  Topic("Sound")
  Para(
    "AudioFlix uses the setting for where the sound is going, and switches by itself when you connect or " +
      "disconnect headphones. Headphones also covers other devices you connect, such as Bluetooth speakers " +
      "and car audio. These settings only change how AudioFlix sounds, not other apps or TalkBack.",
  )
  SoundPreset.entries.forEach { Para("${it.label}: ${it.description}") }
  Para(
    "On the phone speaker, every equalizer setting but Off also cuts bass below " +
      "${SPEAKER_HIGH_PASS_HZ.toInt()} hertz. The speaker can't play it, so cutting it keeps the sound clear when loud.",
  )
  Leveling.entries.forEach { Para("Volume leveling ${it.label}: ${it.description}") }
  Para("Volume leveling brings quiet sounds such as dialogue up, and loud ones such as explosions down.")

  Topic("Shorts")
  Para(
    "Shorts only use titles downloaded to this phone. Changes to Shorts settings apply to the shorts made " +
      "next; the one playing carries on.",
  )
  ShortsSource.entries.forEach { Para("Clips from ${it.label}: ${it.description}") }
  Para(
    "Forget what Shorts has learned gives every title the same chance again, and earlier spots can come back.",
  )

  Topic("App updates")
  Para(
    "To install updates, Android needs your permission for AudioFlix to install apps. Choose Allow installs, " +
      "turn on Allow from this source, then come back.",
  )
  Para(
    "More connections at once usually make updates download faster, but on a weak or patchy network fewer " +
      "can be more dependable. AudioFlix drops to fewer connections by itself when the connection keeps " +
      "dropping, and checks every update is complete and undamaged before installing it.",
  )
}

@Composable
private fun Topic(title: String) {
  HorizontalDivider()
  Heading(title)
}

@Composable
private fun Para(text: String) {
  Text(text, style = MaterialTheme.typography.bodyMedium)
}
