package app.audioflix.cast

/** A file for a cast device to play. [uri] is the phone's way to it, not the device's. */
data class RemoteFile(val uri: String, val title: String, val subtitle: String = "")

/**
 * One connected device that plays a single file at a time. The list of episodes or chapters stays
 * on the phone, in [RemotePlayer]. Everything here is called, and calls back, on the main thread;
 * callbacks never happen inside a call.
 */
interface RemoteOutput {
  var listener: Listener?

  /** Where the device is in the file. Keeps its last value once the file stops or the device is gone. */
  val positionMs: Long

  /** How long the file is, or 0 when the device hasn't said. */
  val durationMs: Long

  /** Replaces whatever is playing with [file] and starts it at [positionMs]. */
  fun load(file: RemoteFile, positionMs: Long, speed: Float)
  fun play()
  fun pause()
  fun seekTo(positionMs: Long)
  fun setSpeed(speed: Float)

  /** Silences the device but stays connected to it. */
  fun stop()

  /** Sets the device's volume, 0 to 1. */
  fun setVolume(volume: Float)

  /** Stops playing and forgets the device. */
  fun release()

  interface Listener {
    fun onPlaying()
    fun onBuffering()

    /** Paused at the device, e.g. with the TV's own remote. */
    fun onPausedRemotely()

    /** The file played to its end. */
    fun onEnded()
    fun onFailed(message: String)
    fun onVolume(volume: Float)
  }
}
