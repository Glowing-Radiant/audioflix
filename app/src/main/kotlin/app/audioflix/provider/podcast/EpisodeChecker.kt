package app.audioflix.provider.podcast

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.audioflix.AudioFlixApp
import app.audioflix.MainActivity
import app.audioflix.data.FolderRefresh
import app.audioflix.data.LibraryRepository
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Checks the podcasts in the library for new episodes, as [PodcastSettings.episodeCheck] says: when
 * the app opens, every day in the background, or only when the listener asks. A background check
 * that finds new episodes says so in a notification.
 */
class EpisodeChecker(
  private val context: Context,
  private val library: LibraryRepository,
  private val provider: PodcastProvider,
  private val appScope: CoroutineScope,
) {
  private val settings = provider.settings
  private val lock = Mutex()

  private val _running = MutableStateFlow(false)

  /** True while a check is going on. */
  val running: StateFlow<Boolean> = _running.asStateFlow()

  /** Follows the setting: schedules the daily check, or cancels it. */
  fun start() {
    appScope.launch {
      settings.episodeCheck.collect { schedule(it) }
    }
  }

  /** Checks now if the setting is to check when the app opens and the last check was a while ago. */
  fun onAppOpened() {
    if (settings.episodeCheck.value != EpisodeCheck.ON_OPEN) return
    val last = settings.lastCheck.value ?: 0L
    if (System.currentTimeMillis() - last < OPEN_CHECK_GAP_MS) return
    appScope.launch { runCatching { check() } }
  }

  /** Checks every podcast in the library; one check at a time. */
  suspend fun check(): FolderRefresh = lock.withLock {
    _running.value = true
    try {
      library.refreshFolderTitles(provider, downloadNew = settings.downloadNew.value).also {
        settings.setLastCheck(System.currentTimeMillis())
      }
    } finally {
      _running.value = false
    }
  }

  private fun schedule(mode: EpisodeCheck) {
    val work = WorkManager.getInstance(context)
    if (mode != EpisodeCheck.DAILY) {
      work.cancelUniqueWork(WORK_NAME)
      return
    }
    val request = PeriodicWorkRequestBuilder<EpisodeCheckWorker>(1, TimeUnit.DAYS)
      .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
      .build()
    work.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
  }

  /** Says what a background check found, readable by TalkBack and tapping through to the app. */
  internal fun notifyFound(result: FolderRefresh) {
    if (result.newFiles == 0) return
    if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
    val manager = context.getSystemService(NotificationManager::class.java)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(CHANNEL) == null) {
      manager.createNotificationChannel(NotificationChannel(CHANNEL, "New podcast episodes", NotificationManager.IMPORTANCE_DEFAULT))
    }
    val open = PendingIntent.getActivity(
      context,
      0,
      Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
      PendingIntent.FLAG_IMMUTABLE,
    )
    val title = foundText(result)
    val text = result.titles.joinToString(", ")
    val notification = NotificationCompat.Builder(context, CHANNEL)
      .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
      .setContentTitle(title)
      .setContentText(text)
      .setStyle(NotificationCompat.BigTextStyle().bigText(text))
      .setContentIntent(open)
      .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
      .setAutoCancel(true)
      .build()
    runCatching { manager.notify(NOTIFICATION_ID, notification) }
  }

  companion object {
    private const val WORK_NAME = "podcast-episode-check"
    private const val CHANNEL = "podcast-episodes"
    private const val NOTIFICATION_ID = 0x70dca57

    /** A check when the app opens is skipped if the last one was less than this long ago. */
    private const val OPEN_CHECK_GAP_MS = 6L * 60 * 60 * 1000

    /** "3 new episodes in 2 podcasts", or "No new episodes". */
    fun foundText(result: FolderRefresh): String {
      val episodes = if (result.newFiles == 1) "1 new episode" else "${result.newFiles} new episodes"
      return when {
        result.newFiles == 0 -> "No new episodes"
        result.titles.size == 1 -> "$episodes in ${result.titles[0]}"
        else -> "$episodes in ${result.titles.size} podcasts"
      }
    }
  }
}

/** The daily background check for new podcast episodes. */
class EpisodeCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val checker = (applicationContext as AudioFlixApp).container.episodeChecker
    return try {
      checker.notifyFound(checker.check())
      Result.success()
    } catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.retry()
    }
  }
}
