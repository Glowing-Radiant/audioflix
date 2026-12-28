package app.audioflix

import android.app.Application
import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import app.audioflix.cast.CastDevices
import app.audioflix.cast.createFileRelay
import app.audioflix.chapters.ChapterReader
import app.audioflix.data.LibraryDatabase
import app.audioflix.data.LibraryRepository
import app.audioflix.data.Settings
import app.audioflix.download.DownloadQuota
import app.audioflix.net.PersistentCookieJar
import app.audioflix.net.createApiClient
import app.audioflix.net.createHttpClient
import app.audioflix.player.AudioOutputMonitor
import app.audioflix.player.PlayerConnection
import app.audioflix.player.SleepTimer
import app.audioflix.preview.PreviewMaker
import app.audioflix.provider.ProviderRegistry
import app.audioflix.shorts.ShortsEngine
import app.audioflix.provider.audiovault.AudioVaultProvider
import app.audioflix.provider.gdrive.GoogleDriveProvider
import app.audioflix.provider.local.LocalFolderProvider
import app.audioflix.provider.podcast.EpisodeChecker
import app.audioflix.provider.podcast.PodcastProvider
import app.audioflix.provider.web.WebFolderProvider
import app.audioflix.net.RangedDownloader
import app.audioflix.ui.folders.AddNotices
import app.audioflix.ui.folders.OpenedFiles
import app.audioflix.summary.SummaryRepository
import app.audioflix.summary.WikipediaClient
import app.audioflix.update.UpdateManager
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AudioFlixApp : Application() {
  lateinit var container: AppContainer
    private set

  override fun onCreate() {
    super.onCreate()
    container = AppContainer(this)
    container.appScope.launch { container.library.resumePending() }
    container.episodeChecker.start()
    container.episodeChecker.onAppOpened()
    container.updates.cleanUpDownloads()
    if (BuildConfig.CHECK_UPDATES_ON_START) container.updates.check()
  }
}

/** Hand-wired dependencies shared by the UI, the download worker and the playback service. */
class AppContainer(context: Context) {
  val appScope = CoroutineScope(SupervisorJob())

  private val prefs = context.getSharedPreferences("audioflix", Context.MODE_PRIVATE)
  private val cookieJar = PersistentCookieJar(File(context.filesDir, "cookies.txt"))
  private val httpClient = createHttpClient(cookieJar)
  private val apiClient = createApiClient()

  val settings = Settings(prefs)
  val database = LibraryDatabase.create(context)

  val podcasts = PodcastProvider(httpClient, apiClient, prefs)

  val providers = ProviderRegistry(
    listOf(
      AudioVaultProvider(httpClient, cookieJar, prefs, context.cacheDir),
      podcasts,
      GoogleDriveProvider(httpClient, prefs),
      WebFolderProvider(httpClient, prefs),
      LocalFolderProvider(context, prefs),
    ),
  )

  val library = LibraryRepository(
    context,
    database.libraryDao(),
    settings,
    DownloadQuota(prefs),
    ChapterReader(context, httpClient),
    providers,
  )

  /** Checks podcasts in the library for new episodes. */
  val episodeChecker = EpisodeChecker(context, library, podcasts, appScope)

  /** Downloads titles over several connections, for providers whose faster downloads are on. */
  val mediaDownloader = RangedDownloader(httpClient, connections = 6, chunkSize = 4L shl 20)

  /** Results of adding titles, shown wherever the user is by then. */
  val addNotices = AddNotices()

  /** Audio files and zips other apps open in AudioFlix. */
  val openedFiles = OpenedFiles(context, this)

  /** Phone speaker or headphones, for the sound settings. */
  val audioOutput = AudioOutputMonitor(context)

  val player = PlayerConnection(context, library, providers, settings, appScope)

  /** The sleep timer: set from the player, run by the playback service. */
  val sleepTimer = SleepTimer()

  /** Recently streamed audio, shared by every playback session (a cache directory has one owner). */
  @OptIn(UnstableApi::class)
  val streamCache: SimpleCache by lazy {
    SimpleCache(
      File(context.cacheDir, "streams"),
      LeastRecentlyUsedCacheEvictor(STREAM_CACHE_BYTES),
      StandaloneDatabaseProvider(context),
    )
  }

  /**
   * Opens whatever the player plays, for the player itself and for casting. Local files are read
   * directly; streams go through a disk cache. Chapters play as separate slices of one file, and
   * each slice reads the file's index (often megabytes, at the end of an audiobook), so without
   * the cache every chapter would download it again.
   */
  @get:OptIn(UnstableApi::class)
  val mediaSources: DataSource.Factory by lazy {
    val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
    val cached = CacheDataSource.Factory()
      .setCache(streamCache)
      .setUpstreamDataSourceFactory(http)
      .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    DefaultDataSource.Factory(context, cached)
  }

  /** TVs and speakers to play on. */
  val cast by lazy { CastDevices(context, createFileRelay(context) { mediaSources }) }

  /** The Shorts feed: clips of about a minute from downloaded titles. */
  val shorts = ShortsEngine(context, library, settings, player, httpClient, appScope)

  /** Trailer-style previews of titles. */
  val previews = PreviewMaker(context, library, providers, httpClient)

  val updates = UpdateManager(context, settings, apiClient, appScope)

  val summaries = SummaryRepository(File(context.filesDir, "summaries"), WikipediaClient(apiClient))
}

val Context.container: AppContainer get() = (applicationContext as AudioFlixApp).container

private const val STREAM_CACHE_BYTES = 256L * 1024 * 1024
