package dev.kaorukajihara.shiodoki.ui.focus

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.kaorukajihara.shiodoki.R
import dev.kaorukajihara.shiodoki.model.Priority
import dev.kaorukajihara.shiodoki.model.Task
import dev.kaorukajihara.shiodoki.model.TaskDrop
import dev.kaorukajihara.shiodoki.model.formatMinutes
import dev.kaorukajihara.shiodoki.ui.components.SwipeToComplete
import dev.kaorukajihara.shiodoki.ui.components.showWithUndo
import dev.kaorukajihara.shiodoki.ui.components.strokeIcon
import dev.kaorukajihara.shiodoki.ui.home.GroupedTaskList
import dev.kaorukajihara.shiodoki.ui.home.ListReveal
import dev.kaorukajihara.shiodoki.ui.home.rememberMoveWithUndo
import dev.kaorukajihara.shiodoki.ui.message
import dev.kaorukajihara.shiodoki.ui.rememberDateFormatter
import dev.kaorukajihara.shiodoki.ui.shortName
import dev.kaorukajihara.shiodoki.ui.theme.MonoFamily
import dev.kaorukajihara.shiodoki.ui.theme.ShiodokiColors
import dev.kaorukajihara.shiodoki.ui.theme.color
import dev.kaorukajihara.shiodoki.ui.theme.selectedFill
import dev.kaorukajihara.shiodoki.ui.theme.selectedText
import java.time.ZoneId
import kotlinx.coroutines.launch

/** Design §5.7 and the "フォーカス画面" artboard. */
@Composable
fun FocusContent(viewModel: FocusViewModel) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val snackbarHostState = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  val completed = stringResource(R.string.task_completed)
  val undo = stringResource(R.string.undo)
  val onMove = rememberMoveWithUndo(snackbarHostState, scope, viewModel::move, viewModel::undoMove)
  // Back does nothing: there is no skip (M-14). Leaving with Home brings the screen back a
  // minute later (FocusActivity.onStop). While the start confirmation is open, Back goes to the
  // dialog and chooses again.
  BackHandler {}

  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(ShiodokiColors.Background)
      // The status bar stays visible so the time and notifications can be checked.
      .statusBarsPadding()
      .navigationBarsPadding()
      .imePadding(),
  ) {
    ModeBanner(onHold = viewModel::openHoldSheet)

    Column(
      modifier = Modifier
        .weight(1f)
        .padding(start = 24.dp, end = 24.dp, top = 24.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.what_now), fontSize = 28.sp, fontWeight = FontWeight.Bold, color = ShiodokiColors.TextStrong)
        Text(stringResource(R.string.focus_subtitle), fontSize = 13.sp, color = ShiodokiColors.TextMuted)
      }

      val list = state.groups?.let { toFocusList(it, state.completed, viewModel.newTaskName, viewModel.openFolds) }
      QuickAdd(viewModel, createName = list?.createName)
      // Pinned above the list, so many matches never push it out of view (requirements §7.1).
      list?.createName?.let { CreateRow(it, viewModel.newTaskPriority, onClick = viewModel::quickAdd) }

      // The strip only shows while its task is in the list (not completed, moved elsewhere or hidden by the search).
      val sorting = list?.groups?.find { it.priority == Priority.INBOX }?.tasks?.find { it.id == viewModel.sortingId }
      Box(Modifier.weight(1f)) {
        TaskList(
          list = list,
          highlightedIds = setOfNotNull(viewModel.addedTaskId, sorting?.id),
          reveal = viewModel.reveal,
          onSelect = { viewModel.select(it.id, it.name) },
          onSort = { viewModel.toggleSorting(it.id) },
          onSelectCompleted = viewModel::selectCompleted,
          onComplete = { taskId ->
            viewModel.complete(taskId)
            scope.launch {
              if (snackbarHostState.showWithUndo(completed, undo)) viewModel.undoComplete(taskId)
            }
          },
          onMove = onMove,
          modifier = Modifier.fillMaxSize(),
        )
        SnackbarHost(snackbarHostState, Modifier.align(Alignment.BottomCenter))
      }
      sorting?.let { task ->
        SortStrip(task, onSort = { p -> viewModel.sortTo(p)?.let(onMove) }, onClose = viewModel::stopSorting)
      }
      list?.bars?.takeIf { it.isNotEmpty() }?.let { FoldBars(it, onToggle = viewModel::toggleFold) }
    }

    // Hidden while typing: the matches need the room, with the keyboard up.
    if (viewModel.newTaskName.isEmpty()) ShortcutDock(state.pcTask, state.previous, onSelect = viewModel::select)
  }

  viewModel.pendingStart?.let {
    StartConfirmDialog(it, onConfirm = viewModel::confirmStart, onDismiss = viewModel::cancelStart)
  }
  viewModel.pendingReopen?.let {
    ReopenStartDialog(it, viewModel.newTaskPriority, onConfirm = viewModel::confirmReopen, onDismiss = viewModel::cancelReopen)
  }
  viewModel.sameNamePrompt?.let {
    SameNameDialog(
      it,
      onReopen = viewModel::reopenSameName,
      onCreateNew = viewModel::createNew,
      onDismiss = viewModel::cancelSameName,
    )
  }
  if (viewModel.holdSheetOpen) HoldSheet(viewModel)
}

/**
 * The accent strip that tells this screen (tap = start) apart from the task list (tap = edit).
 * Its small stop button at the end opens the hold sheet (M-20).
 */
@Composable
private fun ModeBanner(onHold: () -> Unit) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .background(ShiodokiColors.Accent)
      .padding(start = 24.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = ShiodokiColors.OnAccent, modifier = Modifier.size(18.dp))
    Text(
      stringResource(R.string.focus_banner),
      fontSize = 13.sp,
      fontWeight = FontWeight.Bold,
      color = ShiodokiColors.OnAccent,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.weight(1f),
    )
    IconButton(onClick = onHold) {
      Icon(FocusIcons.Hold, contentDescription = stringResource(R.string.focus_hold), tint = ShiodokiColors.OnAccent)
    }
  }
}

/**
 * "PC と同じ" above "スマホで前回", fixed at the bottom within thumb reach. When both are shown,
 * only the top one is filled so the two do not compete; hidden when there is neither.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShortcutDock(pcTask: PcTask?, previous: Task?, onSelect: (taskId: String, taskName: String) -> Unit) {
  if (pcTask == null && previous == null) return
  Column(Modifier.fillMaxWidth().background(ShiodokiColors.NavBar)) {
    HorizontalDivider(color = ShiodokiColors.Outline)
    Column(
      modifier = Modifier
        // The navigation bar is hidden (FocusActivity), so navigationBarsPadding() is 0 and a
        // swipe shows the bar over the cards. Keep its height free anyway; what the screen
        // already consumed (a visible bar, the keyboard) is not padded twice.
        .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
        .padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 20.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      pcTask?.let { pc ->
        val elapsed = pc.elapsedMinutes?.let { " · " + stringResource(R.string.elapsed_minutes, it) }.orEmpty()
        ShortcutButton(
          icon = FocusIcons.Monitor,
          caption = stringResource(R.string.pc_running) + elapsed,
          name = pc.taskName,
          action = stringResource(R.string.focus_same_as_pc),
          primary = true,
          onClick = { onSelect(pc.taskId, pc.taskName) },
        )
      }
      previous?.let { task ->
        ShortcutButton(
          icon = FocusIcons.History,
          caption = stringResource(R.string.focus_last_on_phone),
          name = task.name,
          action = stringResource(R.string.focus_resume),
          primary = pcTask == null,
          onClick = { onSelect(task.id, task.name) },
        )
      }
    }
  }
}

/**
 * "「X」をはじめます" before starting (M-13, design §5.7). Back and a tap outside choose again,
 * like the dismiss button.
 */
@Composable
private fun StartConfirmDialog(pending: PendingStart, onConfirm: () -> Unit, onDismiss: () -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.focus_start_confirm, pending.taskName)) },
    confirmButton = {
      TextButton(onClick = onConfirm) { Text(stringResource(R.string.focus_start_ok)) }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(R.string.focus_choose_again)) }
    },
  )
}

/** A tap on a completed match: reopen it into the chip category and start (requirements §7.1, v0.38). */
@Composable
private fun ReopenStartDialog(task: Task, priority: Priority, onConfirm: () -> Unit, onDismiss: () -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.focus_reopen_start_confirm, task.name, priority.shortName)) },
    confirmButton = {
      TextButton(onClick = onConfirm) { Text(stringResource(R.string.focus_reopen_and_start)) }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
    },
  )
}

/** Creating a name a completed task has: reopen it, or create a second task anyway (requirements §7.1, v0.38). */
@Composable
private fun SameNameDialog(task: Task, onReopen: () -> Unit, onCreateNew: () -> Unit, onDismiss: () -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.focus_same_name_title)) },
    text = { Text(stringResource(R.string.focus_same_name_message, task.name)) },
    confirmButton = {
      TextButton(onClick = onReopen) { Text(stringResource(R.string.focus_reopen_and_start)) }
    },
    dismissButton = {
      Row {
        TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        TextButton(onClick = onCreateNew) { Text(stringResource(R.string.focus_create_new)) }
      }
    },
  )
}

/** A tap asks to start that task. [primary] is filled with the accent, otherwise outlined. */
@Composable
private fun ShortcutButton(
  icon: ImageVector,
  caption: String,
  name: String,
  action: String,
  primary: Boolean,
  onClick: () -> Unit,
) {
  val shape = RoundedCornerShape(20.dp)
  // On a short (landscape) screen two tall cards would leave the task list almost no room.
  val minHeight = if (LocalConfiguration.current.screenHeightDp < COMPACT_HEIGHT_DP) 76.dp else 114.dp
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = minHeight)
      .clip(shape)
      .background(if (primary) ShiodokiColors.Accent else ShiodokiColors.SurfaceRaised)
      .then(if (primary) Modifier else Modifier.border(1.5.dp, ShiodokiColors.Accent, shape))
      .clickable(role = Role.Button, onClick = onClick)
      .padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val captionColor = if (primary) ShiodokiColors.OnAccent else ShiodokiColors.TextMuted
        Icon(icon, contentDescription = null, tint = captionColor, modifier = Modifier.size(14.dp))
        Text(caption, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = captionColor)
      }
      Text(
        name,
        fontSize = 17.sp,
        fontWeight = FontWeight.Bold,
        color = if (primary) ShiodokiColors.OnAccent else ShiodokiColors.TextStrong,
        // The taller card has room for a second line, so long names wrap before they are cut.
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
    }
    Row(
      modifier = Modifier
        .height(48.dp)
        .background(if (primary) ShiodokiColors.OnAccent else ShiodokiColors.Accent, CircleShape)
        .padding(horizontal = 16.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      val actionColor = if (primary) ShiodokiColors.AccentLight else ShiodokiColors.OnAccent
      Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = actionColor, modifier = Modifier.size(18.dp))
      Text(action, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = actionColor)
    }
  }
}

/** Material's compact window height class (< 480dp), typically a phone in landscape. */
private const val COMPACT_HEIGHT_DP = 480

/**
 * Search or create (design §5.7, requirements §7.1 v0.36): typing filters the list, creating adds a task without
 * starting it (Q-A3).
 */
@Composable
private fun QuickAdd(viewModel: FocusViewModel, createName: String?) {
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    QuickAddField(viewModel, createName)
    CategoryChips(viewModel.newTaskPriority, onSelect = viewModel::onNewTaskPriorityChange)
  }
}

@Composable
private fun QuickAddField(viewModel: FocusViewModel, createName: String?) {
  val keyboard = LocalSoftwareKeyboardController.current
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
    OutlinedTextField(
      value = viewModel.newTaskName,
      onValueChange = viewModel::onNewTaskNameChange,
      placeholder = { Text(stringResource(R.string.focus_search_placeholder), color = ShiodokiColors.TextMuted) },
      singleLine = true,
      isError = viewModel.error != null,
      supportingText = viewModel.error?.let { { Text(it.message()) } },
      keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
      // Creates only when the create row is shown: no duplicate of an open task by accident, and never a start from
      // the keyboard. Otherwise it only hides the keyboard so the matches can be seen. The + button always creates.
      keyboardActions = KeyboardActions(onDone = { if (createName != null) viewModel.quickAdd() else keyboard?.hide() }),
      textStyle = TextStyle(fontSize = 15.sp),
      shape = RoundedCornerShape(12.dp),
      colors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = ShiodokiColors.Surface,
        unfocusedContainerColor = ShiodokiColors.Surface,
        errorContainerColor = ShiodokiColors.Surface,
        focusedTextColor = ShiodokiColors.TextStrong,
        unfocusedTextColor = ShiodokiColors.TextStrong,
        unfocusedBorderColor = ShiodokiColors.Outline,
        focusedBorderColor = ShiodokiColors.Accent,
        cursorColor = ShiodokiColors.Accent,
      ),
      modifier = Modifier.weight(1f),
    )
    FilledIconButton(
      onClick = viewModel::quickAdd,
      shape = RoundedCornerShape(12.dp),
      colors = IconButtonDefaults.filledIconButtonColors(
        containerColor = ShiodokiColors.Outline,
        contentColor = ShiodokiColors.Text,
      ),
      modifier = Modifier.padding(top = 4.dp).size(52.dp),
    ) {
      Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.focus_create_task))
    }
  }
}

/**
 * The category of the next quick add, one chip per category in a row that scrolls sideways (requirements §5.5).
 * INBOX, the default, comes first so the chosen chip is in view when the screen opens; the rest keep the list order.
 * (The desktop keeps the list order everywhere to match Alt+1..7, which a phone does not have.)
 */
@Composable
private fun CategoryChips(selected: Priority, onSelect: (Priority) -> Unit) {
  val label = stringResource(R.string.focus_new_task_category)
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .horizontalScroll(rememberScrollState())
      .selectableGroup()
      .semantics { contentDescription = label },
    horizontalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    CHIP_ORDER.forEach { p ->
      val isSelected = p == selected
      FilterChip(
        selected = isSelected,
        onClick = { onSelect(p) },
        label = { Text(p.shortName, fontSize = 12.sp, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium) },
        leadingIcon = { Box(Modifier.size(8.dp).background(p.color, RoundedCornerShape(2.dp))) },
        shape = RoundedCornerShape(16.dp),
        colors = FilterChipDefaults.filterChipColors(
          containerColor = ShiodokiColors.Surface,
          labelColor = ShiodokiColors.Text,
          selectedContainerColor = p.selectedFill,
          selectedLabelColor = p.selectedText,
        ),
        border = FilterChipDefaults.filterChipBorder(
          enabled = true,
          selected = isSelected,
          borderColor = ShiodokiColors.Outline,
          selectedBorderColor = p.color,
        ),
      )
    }
  }
}

private val CHIP_ORDER: List<Priority> = listOf(Priority.DEFAULT) + Priority.entries.filter { it != Priority.DEFAULT }

/**
 * The folded categories pinned below the list (requirements §7.1, v0.37), with their counts. Pinned, not at the end
 * of the list, so the count stays in view with a long list. Opening one adds its group to the list (see [foldGroups]).
 * Side by side in one row, not stacked as on the desktop, so they take only 48dp from the list; the action ("Open to
 * sort", "Close") is the click label for TalkBack, since half a row has no room for it.
 */
@Composable
private fun FoldBars(bars: List<FoldBar>, onToggle: (Priority) -> Unit) = Column {
  HorizontalDivider(color = ShiodokiColors.Outline)
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    bars.forEach { bar ->
      val action = when {
        bar.open -> R.string.fold_close
        bar.priority == Priority.INBOX -> R.string.fold_open_to_sort
        else -> R.string.fold_open
      }
      Row(
        modifier = Modifier
          .weight(1f)
          .heightIn(min = 48.dp)
          .clip(RoundedCornerShape(8.dp))
          .clickable(role = Role.Button, onClickLabel = stringResource(action)) { onToggle(bar.priority) }
          .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Box(Modifier.size(8.dp).background(bar.priority.color, RoundedCornerShape(2.dp)))
        Text(
          bar.priority.shortName,
          fontSize = 11.sp,
          fontWeight = FontWeight.Bold,
          letterSpacing = 0.08.em,
          color = ShiodokiColors.TextMuted,
        )
        Text(
          bar.count.toString(),
          fontFamily = MonoFamily,
          fontSize = 11.sp,
          fontWeight = FontWeight.Bold,
          color = bar.priority.selectedText,
          modifier = Modifier
            .background(bar.priority.selectedFill, RoundedCornerShape(8.dp))
            .padding(horizontal = 7.dp, vertical = 1.dp),
        )
        Spacer(Modifier.weight(1f))
        Icon(
          if (bar.open) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowUp,
          contentDescription = null,
          tint = ShiodokiColors.TextMuted,
          modifier = Modifier.size(18.dp),
        )
      }
    }
  }
}

/**
 * "移す [NOW] [ROUTINE] …" for the INBOX task chosen with its sort button, pinned below the list like the fold bars
 * (requirements §7.1, v0.41). A chip moves the task to the end of that category and the next INBOX task is chosen, so
 * the strip stays for it; × closes the strip.
 */
@Composable
private fun SortStrip(task: Task, onSort: (Priority) -> Unit, onClose: () -> Unit) = Column {
  HorizontalDivider(color = ShiodokiColors.Outline)
  Row(
    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    Text(
      stringResource(R.string.focus_sort_to),
      fontSize = 11.sp,
      fontWeight = FontWeight.Bold,
      letterSpacing = 0.08.em,
      color = ShiodokiColors.TextMuted,
    )
    Row(
      modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      SORT_TARGETS.forEach { p ->
        val label = stringResource(R.string.focus_sort_chip, task.name, p.shortName)
        AssistChip(
          onClick = { onSort(p) },
          label = { Text(p.shortName, fontSize = 12.sp, fontWeight = FontWeight.Medium) },
          leadingIcon = { Box(Modifier.size(8.dp).background(p.color, RoundedCornerShape(2.dp))) },
          shape = RoundedCornerShape(16.dp),
          colors = AssistChipDefaults.assistChipColors(
            containerColor = ShiodokiColors.Surface,
            labelColor = ShiodokiColors.Text,
          ),
          border = BorderStroke(1.dp, ShiodokiColors.Outline),
          modifier = Modifier.semantics { contentDescription = label },
        )
      }
    }
    IconButton(onClick = onClose) {
      Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.focus_sort_stop), tint = ShiodokiColors.TextMuted)
    }
  }
}

/** The categories an INBOX task can be sorted into, in the list order. */
private val SORT_TARGETS: List<Priority> = Priority.entries.filter { it != Priority.INBOX }

/** "＋「牛乳」を INBOX に作成": creates the typed name in the chip category (requirements §7.1, v0.36). */
@Composable
private fun CreateRow(name: String, priority: Priority, onClick: () -> Unit) {
  val shape = RoundedCornerShape(12.dp)
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = 48.dp)
      .clip(shape)
      .border(1.dp, ShiodokiColors.Accent, shape)
      .clickable(role = Role.Button, onClick = onClick)
      .padding(horizontal = 12.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Icon(Icons.Filled.Add, contentDescription = null, tint = ShiodokiColors.Accent, modifier = Modifier.size(18.dp))
    Box(Modifier.size(8.dp).background(priority.color, RoundedCornerShape(2.dp)))
    Text(
      stringResource(R.string.focus_create_row, name, priority.shortName),
      fontSize = 14.sp,
      color = ShiodokiColors.TextStrong,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.weight(1f),
    )
  }
}

/**
 * Swipe completes, a long press drags the row to another place or priority (design §5.7). While searching: matches
 * only, no drag, and the completed matches below them.
 */
@Composable
private fun TaskList(
  list: FocusList?,
  highlightedIds: Set<String>,
  reveal: ListReveal?,
  onSelect: (Task) -> Unit,
  onSort: (Task) -> Unit,
  onSelectCompleted: (Task) -> Unit,
  onComplete: (taskId: String) -> Unit,
  onMove: (TaskDrop) -> Boolean,
  modifier: Modifier,
) {
  when {
    list == null -> Box(modifier.fillMaxWidth(), Alignment.Center) {
      CircularProgressIndicator(color = ShiodokiColors.Accent)
    }
    // Not with every task folded (the bars still have tasks), nor while searching (the create row stands in).
    list.groups.isEmpty() && list.bars.isEmpty() && !list.searching -> Box(modifier.fillMaxWidth(), Alignment.Center) {
      Text(stringResource(R.string.no_open_tasks), color = ShiodokiColors.TextMuted)
    }
    else -> GroupedTaskList(
      groups = list.groups,
      onMove = onMove,
      dragEnabled = !list.searching,
      footer = {
        if (list.completedTotal > 0) {
          item(key = "completed-heading") { CompletedHeading(list.completedTotal, list.completed.size) }
          items(list.completed, key = { "completed:${it.id}" }) { task ->
            CompletedRow(task, onClick = { onSelectCompleted(task) })
          }
        }
      },
      modifier = modifier.fillMaxWidth(),
      contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp),
      spacing = 10.dp,
      headingGap = 12.dp,
      rowShape = RoundedCornerShape(16.dp),
      // A task added with QuickAdd goes to the end of its category, which can be below the fold, and an opened fold
      // joins the list at its usual place.
      reveal = reveal,
    ) { task ->
      SwipeToComplete(onComplete = { onComplete(task.id) }, modifier = Modifier) {
        TaskRow(
          task,
          highlighted = task.id in highlightedIds,
          onClick = { onSelect(task) },
          // Only INBOX tasks wait to be sorted.
          onSort = if (task.priority == Priority.INBOX) ({ onSort(task) }) else null,
        )
      }
    }
  }
}

/** "完了済み (7)", and "新しい 5 件を表示" when more matched than are shown. */
@Composable
private fun CompletedHeading(total: Int, shown: Int) {
  Row(
    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Text(
      stringResource(R.string.focus_completed_heading, total),
      fontSize = 11.sp,
      fontWeight = FontWeight.Bold,
      letterSpacing = 0.08.em,
      color = ShiodokiColors.TextMuted,
    )
    if (total > shown) {
      Text(stringResource(R.string.focus_completed_more, shown), fontSize = 11.sp, color = ShiodokiColors.TextMuted)
    }
  }
}

/**
 * A completed match: flat and dimmed with its completion date, no swipe or drag. A tap asks to reopen and start it.
 * The text is muted, not made transparent, so it keeps its contrast.
 */
@Composable
private fun CompletedRow(task: Task, onClick: () -> Unit) {
  val shape = RoundedCornerShape(16.dp)
  val date = task.completedAt?.atZone(ZoneId.systemDefault())?.format(rememberDateFormatter())
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = 56.dp)
      .clip(shape)
      .border(1.dp, ShiodokiColors.Outline, shape)
      .clickable(role = Role.Button, onClick = onClick)
      .padding(horizontal = 16.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Text(
      task.name,
      fontSize = 15.sp,
      color = ShiodokiColors.TextMuted,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.weight(1f),
    )
    date?.let { Text(stringResource(R.string.focus_completed_on, it), fontSize = 12.sp, color = ShiodokiColors.TextMuted) }
  }
}

/**
 * A raised card with a play button, unlike the flat rows of the task list (tap = edit there). An INBOX row also has a
 * sort button ([onSort]) for the sort strip, since a long press already drags.
 */
@Composable
private fun TaskRow(task: Task, highlighted: Boolean, onClick: () -> Unit, onSort: (() -> Unit)? = null) {
  val shape = RoundedCornerShape(16.dp)
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = 64.dp)
      .clip(shape)
      .background(ShiodokiColors.SurfaceRaised)
      .border(if (highlighted) 2.dp else 1.dp, if (highlighted) ShiodokiColors.Accent else ShiodokiColors.Outline, shape)
      .clickable(role = Role.Button, onClick = onClick)
      .padding(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Column(Modifier.weight(1f)) {
      Text(
        task.name,
        fontSize = 16.sp,
        fontWeight = FontWeight.Medium,
        color = ShiodokiColors.TextStrong,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      Text(
        formatMinutes(task.totalMinutes),
        fontFamily = MonoFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        color = ShiodokiColors.TextMuted,
      )
    }
    onSort?.let {
      IconButton(onClick = it) {
        Icon(
          FocusIcons.Sort,
          contentDescription = stringResource(R.string.focus_sort_task, task.name),
          tint = if (highlighted) ShiodokiColors.Accent else ShiodokiColors.TextMuted,
          modifier = Modifier.size(20.dp),
        )
      }
    }
    Box(
      Modifier
        .size(44.dp)
        .border(1.5.dp, ShiodokiColors.Accent, CircleShape),
      contentAlignment = Alignment.Center,
    ) {
      Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = ShiodokiColors.Accent, modifier = Modifier.size(18.dp))
    }
  }
}

/** Icons of the "フォーカス画面" artboard. */
private object FocusIcons {
  val Monitor = strokeIcon(
    "Monitor",
    "M4 5h16a1 1 0 0 1 1 1v10a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1z",
    "M8 21h8",
    "M12 17v4",
  )
  val History = strokeIcon("History", "M3.5 12a8.5 8.5 0 1 0 2.6-6.1", "M3.5 3.5v4.5H8", "M12 8v4.5l3 1.8")

  /** A tag: give the task a category. */
  val Sort = strokeIcon(
    "Sort",
    "M3 4v7.2a1 1 0 0 0 .3.7l8.8 8.8a1 1 0 0 0 1.4 0l7.2-7.2a1 1 0 0 0 0-1.4L11.9 3.3a1 1 0 0 0-.7-.3H4a1 1 0 0 0-1 1z",
    "M7.5 7.5h.01",
  )

  /** A square in a circle: "stop for a while" (design canvas, hold button). */
  val Hold = strokeIcon("Hold", "M12 2.5a9.5 9.5 0 1 0 0 19a9.5 9.5 0 1 0 0-19z", "M9.5 9.5h5v5h-5z")
}
