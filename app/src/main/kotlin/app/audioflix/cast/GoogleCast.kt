package app.audioflix.cast

import android.content.Context
import android.util.Log
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.Cast
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.CastStatusCodes
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.api.PendingResult
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val RECEIVER = CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID

/** Read by the Cast framework (named in the manifest). */
class CastOptionsProvider : OptionsProvider {
  override fun getCastOptions(context: Context): CastOptions = CastOptions.Builder()
    .setReceiverApplicationId(RECEIVER)
    // The app's own media session already provides the notification and lock screen controls.
    .setCastMediaOptions(CastMediaOptions.Builder().setMediaSessionEnabled(false).setNotificationOptions(null).build())
    // Casting ends with the app: only it has the files.
    .setStopReceiverApplicationWhenEndingSession(true)
    .setResumeSavedSession(false)
    .setEnableReconnectionService(false)
    .build()

  override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}

/**
 * Chromecast, Google TV, Nest speakers and others with Google Cast built in. Needs Google Play
 * services; on phones without it this finds nothing. Main thread only.
 */
internal class GoogleCast(private val context: Context, private val events: Events) {
  interface Events {
    fun onRoutesChanged()
    fun onStarted(session: CastSession)
    fun onStartFailed()
    /** A session this app didn't end has ended. */
    fun onLost()
  }

  private val router = MediaRouter.getInstance(context)
  private val selector = MediaRouteSelector.Builder()
    .addControlCategory(CastMediaControlIntent.categoryForCast(RECEIVER))
    .build()
  private var cast: CastContext? = null
  private var starting = false
  private var scanning = false
  private var current: CastSession? = null
  /** A session we ended is still closing; [next] waits for that, or it would be closed too. */
  private var ending = false
  private var next: CastDevice? = null

  private val routes = object : MediaRouter.Callback() {
    override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = events.onRoutesChanged()
    override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = events.onRoutesChanged()
    override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = events.onRoutesChanged()
  }

  private val sessions = object : SessionManagerListener<CastSession> {
    override fun onSessionStarted(session: CastSession, sessionId: String) {
      current = session
      events.onStarted(session)
    }
    override fun onSessionStartFailed(session: CastSession, error: Int) = events.onStartFailed()
    override fun onSessionEnded(session: CastSession, error: Int) {
      ending = false
      if (session === current) {
        current = null
        events.onLost()
      }
      val waiting = next ?: return
      next = null
      if (!select(waiting)) events.onStartFailed()
    }
    // A short Wi-Fi drop: the framework reconnects by itself, or ends the session.
    override fun onSessionSuspended(session: CastSession, reason: Int) = Unit
    override fun onSessionResuming(session: CastSession, sessionId: String) = Unit
    override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) = Unit
    override fun onSessionResumeFailed(session: CastSession, error: Int) = Unit
    override fun onSessionStarting(session: CastSession) = Unit
    override fun onSessionEnding(session: CastSession) = Unit
  }

  fun startScan() {
    scanning = true
    if (cast != null) listen() else initialize()
  }

  private fun initialize() {
    if (starting) return
    starting = true
    // Throws or fails without (up to date) Play services.
    runCatching {
      CastContext.getSharedInstance(context, Executors.newSingleThreadExecutor()).addOnCompleteListener { task ->
        starting = false
        val ready = if (task.isSuccessful) task.result else null
        if (ready != null && cast == null) {
          cast = ready
          ready.sessionManager.addSessionManagerListener(sessions, CastSession::class.java)
          if (scanning) listen()
        } else if (ready == null) {
          Log.w(TAG, "Google Cast isn't available", task.exception)
        }
      }
    }.onFailure {
      starting = false
      Log.w(TAG, "Google Cast isn't available", it)
    }
  }

  private fun listen() {
    router.addCallback(
      selector, routes,
      MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY or MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN,
    )
    events.onRoutesChanged()
  }

  fun stopScan() {
    scanning = false
    // Keep watching without searching; a connected route must stay known.
    if (cast != null) router.addCallback(selector, routes, 0)
  }

  fun devices(): List<CastDevice> = if (cast == null) emptyList() else router.routes
    .filter { !it.isDefault && it.isEnabled && it.matchesSelector(selector) }
    .map { CastDevice(it.id, it.name, it.description?.takeIf(String::isNotBlank) ?: "Google Cast") }

  /** Starts connecting; false if the device is gone. */
  fun connect(device: CastDevice): Boolean {
    if (!ending) return select(device)
    next = device
    return true
  }

  private fun select(device: CastDevice): Boolean {
    val route = router.routes.firstOrNull { it.id == device.id } ?: return false
    router.selectRoute(route)
    return true
  }

  /** Ends the connection, or only [session] if given and still current. */
  fun disconnect(session: CastSession? = null) {
    if (session != null && session !== current) return
    next = null
    ending = current != null
    current = null
    cast?.sessionManager?.endCurrentSession(true)
  }

  private companion object {
    const val TAG = "GoogleCast"
  }
}

/** Plays through a connected Google Cast device's standard media app. */
internal class GoogleCastOutput(
  private val session: CastSession,
  private val deviceName: String,
  private val relay: FileRelay,
  private val scope: CoroutineScope,
  private val onRelease: () -> Unit,
) : RemoteOutput {
  override var listener: RemoteOutput.Listener? = null
    set(value) {
      field = value
      if (value != null) scope.launch { reportVolume() }
    }

  private val client: RemoteMediaClient? get() = session.remoteMediaClient
  private var registeredWith: RemoteMediaClient? = null
  private var loading: Job? = null
  /** Gives up on a file that never starts; the device itself would wait forever. */
  private var startLimit: Job? = null
  /** Address of the file the device should be playing; news about any other is old. */
  private var current: String? = null
  /** Address the relay serves the current file at. */
  private var served: String? = null

  /** Play, pause and seek commands the device hasn't confirmed; until then its news is about before. */
  private var unconfirmed = 0
  /** Where an unconfirmed seek is going. */
  private var seekingTo: Long? = null
  private var lastPositionMs = 0L
  private var last: RemoteFile? = null
  private var speed = 1f

  private val mediaStatus: MediaStatus?
    get() = client?.mediaStatus?.takeIf { current != null && it.mediaInfo?.contentId == current }

  override val positionMs: Long
    get() {
      seekingTo?.let { return it }
      val state = mediaStatus?.playerState
      val known = state == MediaStatus.PLAYER_STATE_PLAYING || state == MediaStatus.PLAYER_STATE_PAUSED ||
        state == MediaStatus.PLAYER_STATE_BUFFERING
      // While the connection is down the client only guesses, so stay with the last known place.
      if (known && session.isConnected) client?.approximateStreamPosition?.let { lastPositionMs = it }
      return lastPositionMs
    }

  override val durationMs: Long
    get() = mediaStatus?.mediaInfo?.streamDuration?.coerceAtLeast(0) ?: 0

  private val status = object : RemoteMediaClient.Callback() {
    override fun onStatusUpdated() = report()
  }

  private fun report() {
    val s = mediaStatus ?: return
    if (unconfirmed > 0 && s.playerState != MediaStatus.PLAYER_STATE_IDLE) return
    when (s.playerState) {
      MediaStatus.PLAYER_STATE_PLAYING -> {
        startLimit?.cancel()
        relay.keepAwake(true)
        listener?.onPlaying()
      }
      MediaStatus.PLAYER_STATE_BUFFERING, MediaStatus.PLAYER_STATE_LOADING -> listener?.onBuffering()
      MediaStatus.PLAYER_STATE_PAUSED -> {
        relay.keepAwake(false)
        listener?.onPausedRemotely()
      }
      MediaStatus.PLAYER_STATE_IDLE -> when (s.idleReason) {
        MediaStatus.IDLE_REASON_ERROR -> fail()
        MediaStatus.IDLE_REASON_FINISHED -> {
          finish()
          listener?.onEnded()
        }
        // Stopped at the device.
        MediaStatus.IDLE_REASON_CANCELED -> listener?.onPausedRemotely()
      }
    }
  }

  private val volumeListener = object : Cast.Listener() {
    override fun onVolumeChanged() = reportVolume()
  }

  init {
    session.addCastListener(volumeListener)
  }

  private fun reportVolume() {
    if (session.isConnected) listener?.onVolume(session.volume.toFloat())
  }

  private fun fail(message: String = "$deviceName couldn't play this file.") {
    finish()
    listener?.onFailed(message)
  }

  /** The device is done with the current file. */
  private fun finish() {
    startLimit?.cancel()
    current = null
    seekingTo = null
    unconfirmed = 0
    relay.keepAwake(false)
    val address = served ?: return
    served = null
    scope.launch(Dispatchers.IO) { relay.stop(address) }
  }

  override fun load(file: RemoteFile, positionMs: Long, speed: Float) {
    last = file
    this.speed = speed
    loading?.cancel()
    finish()
    lastPositionMs = positionMs
    relay.keepAwake(true)
    loading = scope.launch {
      val media = try {
        val device = session.castDevice?.inetAddress ?: throw IOException("No address")
        withContext(Dispatchers.IO) { relay.serve(file.uri, device) }
      } catch (_: FileNotFoundException) {
        return@launch fail("The audio file is missing from the phone. Try downloading it again.")
      } catch (e: IOException) {
        Log.w(TAG, "Can't open the file to cast", e)
        return@launch fail("Couldn't open this file. Check your connection and press play to try again.")
      }
      served = media.address
      send(file, media)
    }
  }

  /** Starts at [lastPositionMs], which a seek may have changed since the file was asked for. */
  private fun send(file: RemoteFile, media: FileRelay.Served) {
    val client = client ?: return fail()
    if (registeredWith !== client) {
      registeredWith?.unregisterCallback(status)
      client.registerCallback(status)
      registeredWith = client
    }
    val address = media.address
    current = address
    val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MUSIC_TRACK).apply {
      putString(MediaMetadata.KEY_TITLE, file.title)
      if (file.subtitle.isNotEmpty()) putString(MediaMetadata.KEY_ARTIST, file.subtitle)
    }
    val info = MediaInfo.Builder(address)
      .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
      .setContentType(media.mimeType)
      .setMetadata(metadata)
      .build()
    val request = MediaLoadRequestData.Builder()
      .setMediaInfo(info)
      .setAutoplay(true)
      .setCurrentTime(lastPositionMs)
      .setPlaybackRate(speed.toDouble())
      .build()
    client.load(request).setResultCallback { result ->
      val code = result.status.statusCode
      if (current == address && !result.status.isSuccess && code != CastStatusCodes.REPLACED) {
        Log.w(TAG, "The device refused ${media.mimeType}: ${result.status}")
        fail()
      }
    }
    startLimit = scope.launch {
      delay(START_TIMEOUT_MS)
      if (current != address) return@launch
      Log.w(TAG, "The device didn't start ${media.mimeType} in time")
      this@GoogleCastOutput.client?.stop()
      fail()
    }
  }

  /** Sends a command and holds back the device's news until it has confirmed it. */
  private fun command(send: RemoteMediaClient.() -> PendingResult<RemoteMediaClient.MediaChannelResult>, confirmed: () -> Unit = {}) {
    val address = current ?: return
    val client = client ?: return
    unconfirmed++
    client.send().setResultCallback {
      if (current != address) return@setResultCallback
      unconfirmed--
      confirmed()
      report()
    }
  }

  override fun play() {
    val state = mediaStatus?.playerState
    if (state == null || state == MediaStatus.PLAYER_STATE_IDLE) {
      // Stopped at the TV: there's nothing left to resume, so send the file again.
      last?.let { load(it, lastPositionMs, speed) }
    } else {
      relay.keepAwake(true)
      command({ play() })
    }
  }

  override fun pause() {
    relay.keepAwake(false)
    command({ pause() })
  }

  override fun seekTo(positionMs: Long) {
    lastPositionMs = positionMs
    // Not sent yet: it will start there.
    if (current == null) return
    seekingTo = positionMs
    command({ seek(MediaSeekOptions.Builder().setPosition(positionMs).build()) }) {
      // Unless another seek has followed it.
      if (seekingTo == positionMs) seekingTo = null
    }
  }

  override fun setSpeed(speed: Float) {
    this.speed = speed
    if (current != null) client?.setPlaybackRate(speed.toDouble())
  }

  override fun stop() {
    loading?.cancel()
    if (current != null) client?.stop()
    finish()
  }

  override fun setVolume(volume: Float) {
    // Throws when the connection has just dropped; the session listener reports that.
    runCatching { session.volume = volume.toDouble() }
  }

  override fun release() {
    listener = null
    registeredWith?.unregisterCallback(status)
    registeredWith = null
    session.removeCastListener(volumeListener)
    stop()
    onRelease()
  }

  private companion object {
    const val TAG = "GoogleCast"
    /** Long, as the index of a big audiobook has to be read first, perhaps over the internet. */
    const val START_TIMEOUT_MS = 30_000L
  }
}
