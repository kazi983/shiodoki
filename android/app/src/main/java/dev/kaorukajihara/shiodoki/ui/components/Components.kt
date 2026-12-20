package dev.kaorukajihara.shiodoki.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kaorukajihara.shiodoki.R
import dev.kaorukajihara.shiodoki.data.SyncStatus
import dev.kaorukajihara.shiodoki.ui.labelRes
import dev.kaorukajihara.shiodoki.ui.theme.ShiodokiColors

/** Large screen title of a tab ("タスク", "設定") with optional content on the right. */
@Composable
fun ScreenHeader(title: String, trailing: @Composable () -> Unit = {}) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .statusBarsPadding()
      .padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 20.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Text(title, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = ShiodokiColors.TextStrong)
    trailing()
  }
}

/** Small caption above a group of rows ("アカウント"). */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
  Text(
    text,
    fontSize = 12.sp,
    fontWeight = FontWeight.Bold,
    color = ShiodokiColors.TextMuted,
    modifier = modifier.padding(horizontal = 4.dp),
  )
}

/** A colored dot followed by the sync status label; null means the first snapshot is pending. */
@Composable
fun SyncIndicator(status: SyncStatus?, dotSize: Int = 8) {
  val color = when (status) {
    SyncStatus.SYNCED -> ShiodokiColors.Synced
    SyncStatus.PENDING -> ShiodokiColors.Pending
    SyncStatus.OFFLINE, null -> ShiodokiColors.TextMuted
  }
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    Dot(color, dotSize)
    Text(stringResource(status?.labelRes ?: R.string.loading), fontSize = 12.sp, color = ShiodokiColors.TextMuted)
  }
}

@Composable
fun Dot(color: Color, size: Int) {
  Box(Modifier.size(size.dp).background(color, CircleShape))
}

enum class MainTab(@StringRes val label: Int, val icon: ImageVector) {
  TASKS(R.string.tab_tasks, Icons.AutoMirrored.Filled.List),
  ALL(R.string.tab_all, Icons.Filled.CheckCircle),
  SETTINGS(R.string.tab_settings, Icons.Filled.Settings),
}

/**
 * Bottom navigation of the design. Only the tabs whose screens exist are shown; "集計" is added
 * with P6.
 */
@Composable
fun MainBottomBar(current: MainTab, onSelect: (MainTab) -> Unit) {
  Column {
    HorizontalDivider(color = ShiodokiColors.Divider)
    NavigationBar(containerColor = ShiodokiColors.NavBar, tonalElevation = 0.dp) {
      MainTab.entries.forEach { tab ->
        val selected = tab == current
        NavigationBarItem(
          selected = selected,
          onClick = { if (!selected) onSelect(tab) },
          icon = { Icon(tab.icon, contentDescription = null, modifier = Modifier.size(20.dp)) },
          label = {
            Text(stringResource(tab.label), fontSize = 12.sp, fontWeight = if (selected) FontWeight.Bold else null)
          },
          colors = NavigationBarItemDefaults.colors(
            selectedIconColor = ShiodokiColors.Accent,
            selectedTextColor = ShiodokiColors.TextStrong,
            indicatorColor = ShiodokiColors.NavIndicator,
            unselectedIconColor = ShiodokiColors.TextMuted,
            unselectedTextColor = ShiodokiColors.TextMuted,
          ),
        )
      }
    }
  }
}

/**
 * A swipe in either direction reveals a complete button (design §5.3, §5.7); the task is completed only when that
 * button is tapped, so a scroll that drifts sideways or a stray swipe never completes anything. Pair it with
 * [showWithUndo].
 */
@Composable
fun SwipeToComplete(onComplete: () -> Unit, modifier: Modifier, content: @Composable () -> Unit) =
  SwipeAction(Icons.Filled.Check, stringResource(R.string.complete), onComplete, modifier, content)

/** Like [SwipeToComplete], for a completed task: the revealed button makes it open again (design §5.5). */
@Composable
fun SwipeToReopen(onReopen: () -> Unit, modifier: Modifier, content: @Composable () -> Unit) =
  SwipeAction(Icons.Filled.Refresh, stringResource(R.string.reopen), onReopen, modifier, content)

private val ActionWidth = 88.dp

@Composable
private fun SwipeAction(
  icon: ImageVector,
  label: String,
  onAction: () -> Unit,
  modifier: Modifier,
  content: @Composable () -> Unit,
) {
  // Not saveable on purpose: a LazyColumn keeps saved state per key, and a task restored by undo must come back
  // closed.
  val offset = remember { Animatable(0f) }
  val scope = rememberCoroutineScope()
  val widthPx = with(LocalDensity.current) { ActionWidth.toPx() }
  val controller = LocalSwipeRevealController.current
  var buttonBounds by remember { mutableStateOf<Rect?>(null) }
  val close = remember { { scope.launch { offset.animateTo(0f) }; Unit } }
  fun settle(target: Float) {
    if (target == 0f) controller.closed(close) else controller.opened(close) { buttonBounds }
    scope.launch { offset.animateTo(target) }
  }
  DisposableEffect(Unit) { onDispose { controller.closed(close) } }
  Box(modifier.height(IntrinsicSize.Min)) {
    val value = offset.value
    // The row slides off a layer of the accent color with the button on it, so the gap between the row and the
    // button is that color too. Nothing behind a closed row, so its rounded corners stay clean.
    if (value != 0f) {
      Box(
        Modifier
          .fillMaxSize()
          .clip(RoundedCornerShape(12.dp))
          .background(ShiodokiColors.Accent),
      ) {
        Box(
          Modifier
            .fillMaxHeight()
            .width(ActionWidth)
            .align(if (value > 0f) Alignment.CenterStart else Alignment.CenterEnd)
            .onGloballyPositioned { buttonBounds = it.boundsInWindow() }
            .clickable(onClickLabel = label) {
              settle(0f)
              onAction()
            },
          contentAlignment = Alignment.Center,
        ) {
          Icon(icon, contentDescription = label, tint = ShiodokiColors.OnAccent)
        }
      }
    }
    Box(
      Modifier
        .offset { IntOffset(offset.value.roundToInt(), 0) }
        .draggable(
          orientation = Orientation.Horizontal,
          state = rememberDraggableState { delta ->
            scope.launch { offset.snapTo((offset.value + delta).coerceIn(-widthPx, widthPx)) }
          },
          onDragStopped = { velocity ->
            val v = offset.value
            settle(
              when {
                v > widthPx / 2 || (v > 0f && velocity > 1000f) -> widthPx
                v < -widthPx / 2 || (v < 0f && velocity < -1000f) -> -widthPx
                else -> 0f
              },
            )
          },
        ),
    ) {
      content()
    }
  }
}

/**
 * Shows [message] ("完了しました") with [actionLabel] ("元に戻す") and returns true when undo was pressed.
 * Both come from the caller, which reads them with stringResource (this is not a composable). A visible snackbar
 * is dismissed first, so a new swipe does not wait behind it.
 */
suspend fun SnackbarHostState.showWithUndo(message: String, actionLabel: String): Boolean {
  currentSnackbarData?.dismiss()
  val result = showSnackbar(message = message, actionLabel = actionLabel, duration = SnackbarDuration.Long)
  return result == SnackbarResult.ActionPerformed
}
