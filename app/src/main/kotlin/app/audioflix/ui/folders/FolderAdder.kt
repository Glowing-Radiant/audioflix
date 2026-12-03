package app.audioflix.ui.folders

import app.audioflix.AppContainer
import app.audioflix.data.StreamResult
import app.audioflix.provider.CatalogItem
import app.audioflix.provider.FolderProvider
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/**
 * What happened when adding or streaming a title, for the snackbar; [openKey] offers to open it.
 * [interim] marks a "working on it" message that the result replaces. [openPlayer] is set once a
 * streamed title is playing, so the app shows the player; the message may then be empty.
 */
data class AddOutcome(
  val message: String,
  val openKey: String? = null,
  val interim: Boolean = false,
  val openPlayer: Boolean = false,
)

/** Messages about titles being added, shown by the app wherever the user has gone meanwhile. */
class AddNotices {
  private val channel = Channel<AddOutcome>(Channel.BUFFERED)
  val flow: Flow<AddOutcome> = channel.receiveAsFlow()

  fun post(outcome: AddOutcome) {
    channel.trySend(outcome)
  }
}

/**
 * Streams folder-provider titles, or adds them to the library for streaming or downloading. The
 * work runs on the app's scope, not the screen's: reading a big folder can take a while, and
 * leaving the screen (or switching to the Library tab) must not cut it short.
 */
class FolderAdder(private val container: AppContainer, private val provider: FolderProvider) {
  /** Plays [item] straight away, without adding it to the library, and opens the player. */
  fun stream(item: CatalogItem) {
    container.appScope.launch {
      // Reading a title's files the first time can take a while; one played before starts at once.
      if (container.library.get(item.key)?.tracks.isNullOrEmpty()) {
        container.addNotices.post(AddOutcome("Getting ${item.title} ready to play…", interim = true))
      }
      container.addNotices.post(streamNow(item))
    }
  }

  /** Adds [item] to the library to stream later (or, from a phone folder, to play in place). */
  fun addToLibrary(item: CatalogItem) {
    container.appScope.launch {
      container.addNotices.post(AddOutcome("Adding ${item.title}. Reading its files…", interim = true))
      container.addNotices.post(addNow(item))
    }
  }

  fun download(item: CatalogItem) {
    container.appScope.launch { container.addNotices.post(downloadNow(item)) }
  }

  private suspend fun streamNow(item: CatalogItem): AddOutcome = try {
    when (val result = container.library.prepareStream(item, provider)) {
      is StreamResult.Ready -> if (container.player.playNow(item.key)) {
        AddOutcome(skippedText(result.skippedArchives).trim(), openPlayer = true)
      } else {
        AddOutcome("Couldn't play ${item.title}.")
      }
      is StreamResult.NothingToStream -> nothingToStream(result)
      StreamResult.NotPlayableYet -> AddOutcome("${item.title} can be played once it has downloaded.", item.key)
      // Not returned when streaming; here for completeness.
      is StreamResult.Added, StreamResult.AlreadyInLibrary -> AddOutcome("", openPlayer = container.player.playNow(item.key))
    }
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    AddOutcome(errorMessage(e))
  }

  private suspend fun addNow(item: CatalogItem): AddOutcome = try {
    when (val result = container.library.addForStreaming(item, provider)) {
      is StreamResult.Added -> {
        val tracks = if (result.trackCount == 1) "1 track" else "${result.trackCount} tracks"
        val verb = if (provider.isLocal) "Added ${item.title} to play from its folder" else "Added ${item.title} for streaming"
        AddOutcome("$verb, $tracks.${skippedText(result.skippedArchives)}", item.key)
      }
      StreamResult.AlreadyInLibrary -> AddOutcome("${item.title} is already in your library.", item.key)
      is StreamResult.NothingToStream -> nothingToStream(result)
      is StreamResult.Ready, StreamResult.NotPlayableYet -> AddOutcome("Added ${item.title}.", item.key)
    }
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    AddOutcome(errorMessage(e))
  }

  private fun skippedText(archives: Int): String = when (archives) {
    0 -> ""
    1 -> " 1 zip file was left out; download the title to get it."
    else -> " $archives zip files were left out; download the title to get them."
  }

  private fun nothingToStream(result: StreamResult.NothingToStream) = AddOutcome(
    if (result.archives > 0) "This only has zip files, which can't be played from here. ${provider.copyVerb} it instead."
    else "There are no audio files here.",
  )

  private suspend fun downloadNow(item: CatalogItem): AddOutcome = try {
    container.library.download(item, provider.dailyDownloadLimit)
    AddOutcome(if (provider.isLocal) "Copying ${item.title} into AudioFlix" else "Downloading ${item.title}", item.key)
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    AddOutcome(errorMessage(e))
  }
}

fun errorMessage(e: Exception): String = when (e) {
  is UnknownHostException -> "No internet connection."
  else -> e.message ?: "Something went wrong."
}
