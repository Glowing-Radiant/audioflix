package app.audioflix.ui.shorts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.verticalScrollAxisRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.audioflix.container
import app.audioflix.player.PlayerUiState
import app.audioflix.shorts.ShortClip
import app.audioflix.shorts.ShortsEngine
import app.audioflix.shorts.ShortsProblem
import app.audioflix.shorts.ShortsState
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * Shorts: one short fills the screen, and a swipe up or down moves to the next or previous one,
 * like Reels or YouTube Shorts. With TalkBack, the same is a two-finger swipe, or the Next and
 * Previous actions on the short; headset buttons work too.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShortsScreen(onOpenTitle: (String) -> Unit, onOpenPlayer: () -> Unit, onOpenSettings: () -> Unit) {
  val container = LocalContext.current.container
  val engine = container.shorts
  val feed by engine.state.collectAsStateWithLifecycle()
  val player by container.player.state.collectAsStateWithLifecycle()

  LaunchedEffect(Unit) { engine.prepare() }

  // The short comes first for screen readers, then its buttons, and the top bar after them,
  // though the top bar is drawn above.
  Column(
    Modifier.fillMaxSize().semantics {
      paneTitle = "Shorts"
      isTraversalGroup = true
    },
  ) {
    TopAppBar(
      modifier = Modifier.semantics {
        isTraversalGroup = true
        traversalIndex = 1f
      },
      title = { Text("Shorts") },
      actions = {
        IconButton(onClick = onOpenSettings) { Icon(Icons.Filled.Tune, contentDescription = "Shorts settings") }
      },
    )
    Box(Modifier.weight(1f).fillMaxWidth()) {
      val problem = feed.problem
      when {
        feed.shorts.isEmpty() -> Waiting(problem, focusToken = 0, onRetry = engine::prepare, onOpenSettings)
        // Shorts heard long ago were removed from the front: start the pager afresh.
        else -> key(feed.shorts.first().id) {
          ShortsPager(
            feed, player, engine, container.player::togglePlayPause, onOpenTitle, onOpenPlayer, onOpenSettings,
          )
        }
      }
    }
  }
}

@Composable
private fun ShortsPager(
  feed: ShortsState,
  player: PlayerUiState,
  engine: ShortsEngine,
  onTogglePlayPause: () -> Unit,
  onOpenTitle: (String) -> Unit,
  onOpenPlayer: () -> Unit,
  onOpenSettings: () -> Unit,
) {
  val playing = if (player.shortId != null) player.trackIndex else null
  // One more page past the last short while another is coming (or couldn't be made).
  val pages = feed.shorts.size + if (feed.canGrow || feed.problem != null) 1 else 0
  // Opens on the short playing, or else the first one not heard yet.
  val pagerState = rememberPagerState(initialPage = playing ?: feed.resumeAt) { pages }
  val scope = rememberCoroutineScope()

  // The page that takes focus, so TalkBack lands on the short (its number, title and play or
  // pause) after every swipe. A new token each time, so the same page can take it again.
  var focusPage by remember { mutableStateOf(pagerState.currentPage) }
  var focusToken by remember { mutableStateOf(0) }

  // A swipe plays the short it lands on; drop(1): the first value is only the starting page.
  LaunchedEffect(pagerState) {
    snapshotFlow { pagerState.settledPage }.drop(1).collect { page ->
      focusPage = page
      focusToken++
      engine.play(page)
    }
  }
  // The player moving on (the next short by itself, headset buttons) moves the pager.
  LaunchedEffect(playing) {
    if (playing != null && pagerState.currentPage != playing && !pagerState.isScrollInProgress) {
      pagerState.animateScrollToPage(playing)
    }
  }

  VerticalPager(
    state = pagerState,
    key = { page -> feed.shorts.getOrNull(page)?.id ?: "next" },
    beyondViewportPageCount = 1,
    // A short, quick swipe is enough to turn the page: it should feel like flipping, not scrolling.
    flingBehavior = PagerDefaults.flingBehavior(state = pagerState, snapPositionalThreshold = 0.15f),
    modifier = Modifier.fillMaxSize().semantics {
      // Hide the pager's scroll range from screen readers, so moving past the last button of a
      // short doesn't scroll to the next one. Shorts still change by two-finger swipe, the Next
      // and Previous actions, and headset buttons.
      verticalScrollAxisRange = ScrollAxisRange(value = { 0f }, maxValue = { 0f })
    },
  ) { page ->
    val short = feed.shorts.getOrNull(page)
    val focus = focusToken.takeIf { page == focusPage }
    if (short == null) {
      Waiting(feed.problem, focus, onRetry = engine::prepare, onOpenSettings)
      return@VerticalPager
    }
    val isCurrent = page == playing
    ShortPage(
      short = short,
      number = page + 1,
      focusToken = focus,
      status = when {
        !isCurrent -> Status.NOT_PLAYING
        player.error != null -> Status.FAILED
        player.isPlaying -> Status.PLAYING
        player.isBuffering -> Status.LOADING
        else -> Status.PAUSED
      },
      onTogglePlay = { if (isCurrent) onTogglePlayPause() else engine.play(page) },
      // Turning the page plays its short, as a swipe would.
      onNext = { scope.launch { pagerState.animateScrollToPage(page + 1) } },
      onPrevious = if (page > 0) ({ scope.launch { pagerState.animateScrollToPage(page - 1) } }) else null,
      onContinue = {
        engine.continueFromHere(short)
        onOpenPlayer()
      },
      onOpenTitle = { onOpenTitle(short.itemKey) },
    )
  }
}

private enum class Status(val spoken: String) {
  PLAYING("Playing"),
  PAUSED("Paused"),
  LOADING("Loading"),
  FAILED("Couldn't play"),
  NOT_PLAYING("Not playing"),
}

@Composable
private fun ShortPage(
  short: ShortClip,
  number: Int,
  /** Not null on the page that should take focus; a new value takes it again. */
  focusToken: Int?,
  status: Status,
  onTogglePlay: () -> Unit,
  onNext: () -> Unit,
  onPrevious: (() -> Unit)?,
  onContinue: () -> Unit,
  onOpenTitle: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val focus = remember { FocusRequester() }
  TakeFocus(focus, focusToken)
  Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
    // The short itself: one TalkBack stop that says what it is and whether it's playing, plays or
    // pauses on a double tap, and offers every action, so nothing needs hunting for. It comes
    // first, and takes focus when the short comes on screen.
    Column(
      Modifier
        .weight(1f)
        .fillMaxWidth()
        .focusRequester(focus)
        .focusable()
        .clickable(
          onClickLabel = if (status == Status.PLAYING) "Pause" else "Play",
          role = Role.Button,
          onClick = onTogglePlay,
        )
        .semantics(mergeDescendants = true) {
          stateDescription = status.spoken
          customActions = listOfNotNull(
            CustomAccessibilityAction("Next short") { onNext(); true },
            onPrevious?.let { CustomAccessibilityAction("Previous short") { it(); true } },
            CustomAccessibilityAction("Continue from here") { onContinue(); true },
            CustomAccessibilityAction("Open title") { onOpenTitle(); true },
          )
        },
      verticalArrangement = Arrangement.Center,
    ) {
      Text("Short $number", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
      Spacer(Modifier.height(8.dp))
      Text(
        short.title,
        style = MaterialTheme.typography.displaySmall,
        fontWeight = FontWeight.Bold,
        maxLines = 4,
        overflow = TextOverflow.Ellipsis,
      )
      Spacer(Modifier.height(12.dp))
      Text(short.fromText, style = MaterialTheme.typography.titleMedium, color = colors.onSurfaceVariant)
      Spacer(Modifier.height(40.dp))
      Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) {
        when (status) {
          Status.LOADING -> CircularProgressIndicator()
          Status.PLAYING -> Icon(Icons.Filled.Pause, null, Modifier.size(64.dp))
          Status.FAILED -> Text("Couldn't play", color = colors.error, textAlign = TextAlign.Center)
          else -> Icon(Icons.Filled.PlayArrow, null, Modifier.size(64.dp))
        }
      }
    }
    Row(
      Modifier.fillMaxWidth().padding(bottom = 16.dp),
      horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
    ) {
      Button(onClick = onContinue) { Text("Continue from here") }
      OutlinedButton(onClick = onOpenTitle) { Text("Open title") }
    }
  }
}

/** Moves focus, and with it TalkBack, to [focus] each time [token] is new; null leaves it. */
@Composable
private fun TakeFocus(focus: FocusRequester, token: Int?) {
  if (token == null) return
  LaunchedEffect(token) {
    // After the page is laid out and the swipe has come to rest.
    withFrameNanos { }
    runCatching { focus.requestFocus() }
  }
}

/** Before the first short, or past the last: being made, or why it can't be. */
@Composable
private fun Waiting(problem: ShortsProblem?, focusToken: Int?, onRetry: () -> Unit, onOpenSettings: () -> Unit) {
  val focus = remember { FocusRequester() }
  TakeFocus(focus, focusToken)
  Column(
    Modifier.fillMaxSize().padding(32.dp),
    verticalArrangement = Arrangement.Center,
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    if (problem == null) {
      CircularProgressIndicator(Modifier.clearAndSetSemantics { })
      Spacer(Modifier.height(24.dp))
    }
    Text(
      problem?.message ?: "Making a short…",
      style = MaterialTheme.typography.titleMedium,
      textAlign = TextAlign.Center,
      modifier = Modifier.focusRequester(focus).focusable().semantics { liveRegion = LiveRegionMode.Polite },
    )
    when (problem) {
      null -> {}
      ShortsProblem.NOTHING_MATCHES -> {
        Spacer(Modifier.height(24.dp))
        Button(onClick = onOpenSettings) { Text("Shorts settings") }
      }
      else -> {
        Spacer(Modifier.height(24.dp))
        Button(onClick = onRetry) { Text("Try again") }
      }
    }
  }
}
