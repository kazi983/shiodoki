package dev.kaorukajihara.shiodoki.ui.focus

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.kaorukajihara.shiodoki.data.DesktopStateRepository
import dev.kaorukajihara.shiodoki.data.TaskMove
import dev.kaorukajihara.shiodoki.data.TaskRepository
import dev.kaorukajihara.shiodoki.data.TasksSnapshot
import dev.kaorukajihara.shiodoki.data.moveTask
import dev.kaorukajihara.shiodoki.data.undoMove
import dev.kaorukajihara.shiodoki.focus.MAX_HOLD_HALF_HOURS
import dev.kaorukajihara.shiodoki.focus.isValidHoldReason
import dev.kaorukajihara.shiodoki.model.DesktopState
import dev.kaorukajihara.shiodoki.model.Priority
import dev.kaorukajihara.shiodoki.model.Task
import dev.kaorukajihara.shiodoki.model.TaskDrop
import dev.kaorukajihara.shiodoki.model.TaskInput
import dev.kaorukajihara.shiodoki.model.TaskInputError
import dev.kaorukajihara.shiodoki.model.TaskInputException
import dev.kaorukajihara.shiodoki.model.TaskPatch
import dev.kaorukajihara.shiodoki.model.COMPLETED_MATCH_LIMIT
import dev.kaorukajihara.shiodoki.model.completedMatches
import dev.kaorukajihara.shiodoki.model.matchingName
import dev.kaorukajihara.shiodoki.model.normalizeTaskInput
import dev.kaorukajihara.shiodoki.model.offersCreate
import dev.kaorukajihara.shiodoki.model.sameName
import dev.kaorukajihara.shiodoki.model.searchKey
import dev.kaorukajihara.shiodoki.model.withEndSortOrder
import dev.kaorukajihara.shiodoki.ui.components.TaskListEntry
import dev.kaorukajihara.shiodoki.ui.home.ListReveal
import dev.kaorukajihara.shiodoki.ui.home.PcStatus
import dev.kaorukajihara.shiodoki.ui.home.PriorityGroup
import dev.kaorukajihara.shiodoki.ui.home.toHomeUiState
import dev.kaorukajihara.shiodoki.ui.home.toPcStatus
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** The task the PC is working on, offered as "PC と同じ" (design §5.7). */
data class PcTask(val taskId: String, val taskName: String, val elapsedMinutes: Long?)

data class FocusUiState(
  /** null until the first snapshot arrives. */
  val groups: List<PriorityGroup>?,
  val pcTask: PcTask?,
  /** The phone's previous choice, only while it is still incomplete. */
  val previous: Task?,
  /** Completed, not deleted tasks, newest completion first: searched for completed matches (v0.38). */
  val completed: List<Task> = emptyList(),
)

/**
 * "PC と同じ" only while the PC runs a task and its heartbeat is fresh: the same check as the
 * home card ([toPcStatus]), so an offline PC is never offered.
 */
fun toPcTask(state: DesktopState?, now: Instant): PcTask? {
  val running = toPcStatus(state, now) as? PcStatus.Running ?: return null
  val taskId = state?.currentTaskId ?: return null
  return PcTask(taskId, running.taskName, running.elapsedMinutes)
}

fun toFocusUiState(snapshot: TasksSnapshot?, desktop: DesktopState?, lastSelectedTaskId: String?, now: Instant) =
  FocusUiState(
    groups = toHomeUiState(snapshot).groups,
    pcTask = toPcTask(desktop, now),
    previous = snapshot?.tasks?.find { it.id == lastSelectedTaskId && !it.completed && !it.deleted },
    completed = snapshot?.tasks.orEmpty().filter { it.completed && !it.deleted }.sortedByDescending { it.completedAt },
  )

/**
 * Categories folded into bars pinned below the focus screen list, top to bottom (requirements §7.1, v0.37): INBOX
 * waits to be sorted and ROUTINE is rarely what comes next, so neither should push the other tasks out of view.
 */
val FOLDED: List<Priority> = listOf(Priority.INBOX, Priority.ROUTINE)

/** The bar of a folded category: its task count, and whether its group is in the list. */
data class FoldBar(val priority: Priority, val count: Int, val open: Boolean)

data class FoldedGroups(val groups: List<PriorityGroup>, val bars: List<FoldBar>)

/**
 * The list shows the groups outside [FOLDED] and the folded ones that are [open], at their usual place: one list,
 * so a drag still moves a row into any category. A bar for each folded category that has tasks.
 */
fun foldGroups(groups: List<PriorityGroup>, open: Set<Priority>): FoldedGroups = FoldedGroups(
  groups = groups.filter { it.priority !in FOLDED || it.priority in open },
  bars = FOLDED.mapNotNull { p ->
    groups.find { it.priority == p }?.let { FoldBar(p, it.tasks.size, open = p in open) }
  },
)

/** What the focus screen lists below the input. */
data class FocusList(
  /** The input is not blank: matches only, no folds and no drag. */
  val searching: Boolean,
  val groups: List<PriorityGroup>,
  val bars: List<FoldBar>,
  /** The trimmed name the create row offers, or null when it is not shown. */
  val createName: String?,
  val completed: List<Task>,
  /** Every completed match; [completed] shows at most [COMPLETED_MATCH_LIMIT]. */
  val completedTotal: Int,
)

/**
 * The list for the input [query] (requirements §7.1, v0.36 / v0.38). An empty query shows the folds ([foldGroups]).
 * Otherwise only the matching tasks under their headings, the folded categories included at their usual place (their
 * bars are hidden, and [open] is left as it was for when the input is cleared), the create row unless an open task has
 * exactly that name, and the completed matches.
 */
fun toFocusList(groups: List<PriorityGroup>, completed: List<Task>, query: String, open: Set<Priority>): FocusList {
  if (searchKey(query).isEmpty()) {
    val folded = foldGroups(groups, open)
    return FocusList(false, folded.groups, folded.bars, createName = null, completed = emptyList(), completedTotal = 0)
  }
  val matches = groups.mapNotNull { g -> matchingName(g.tasks, query).takeIf { it.isNotEmpty() }?.let { g.copy(tasks = it) } }
  val completedMatches = completedMatches(completed, query)
  return FocusList(
    searching = true,
    groups = matches,
    bars = emptyList(),
    createName = query.trim().takeIf { offersCreate(groups.flatMap { it.tasks }, query) },
    completed = completedMatches.rows,
    completedTotal = completedMatches.total,
  )
}

/** A task chosen on the focus screen, waiting for "OK" on the start confirmation (Q-A10). */
data class PendingStart(val taskId: String, val taskName: String)

/**
 * Design §5.7. A confirmed choice goes to `FocusController.onTaskSelected` ([startTask]); the
 * activity closes on its own.
 */
class FocusViewModel(
  private val repository: TaskRepository,
  desktopStateRepository: DesktopStateRepository,
  lastSelectedTaskId: Flow<String?>,
  /** `FocusController.onHold`; the activity closes on its own (design §6.9). */
  private val holdScreen: (halfHours: Int, reason: String) -> Unit = { _, _ -> },
  private val startTask: (taskId: String, taskName: String) -> Unit,
) : ViewModel() {
  val uiState: StateFlow<FocusUiState> =
    combine(repository.snapshot, desktopStateRepository.snapshot, lastSelectedTaskId) { tasks, desktop, last ->
      toFocusUiState(tasks, desktop?.state, last, Instant.now())
    }.stateIn(
      viewModelScope,
      SharingStarted.WhileSubscribed(5_000),
      // The task list is already in memory, so the screen is filled on the first frame (N-06).
      toFocusUiState(repository.snapshot.value, desktopStateRepository.snapshot.value?.state, null, Instant.now()),
    )

  var newTaskName by mutableStateOf("")
    private set

  /** Validation error of the quick add, or null. The screen turns it into a message. */
  var error by mutableStateOf<TaskInputError?>(null)
    private set

  /** The task just added with quick add, highlighted in the list (Q-A3: not started). */
  var addedTaskId by mutableStateOf<String?>(null)
    private set

  /**
   * The category chip under the input. Back to INBOX after each add: a choice that stays would bring back the build-up
   * of tasks in one category that INBOX was made to stop (requirements §5.5).
   */
  var newTaskPriority by mutableStateOf(Priority.DEFAULT)
    private set

  /**
   * The open [FOLDED] categories. A new screen starts with them closed: the activity, and this view model with it,
   * is created again for each prompt.
   */
  var openFolds by mutableStateOf(emptySet<Priority>())
    private set

  /**
   * The list entry to scroll to: a task just added, or the heading of a fold just opened (to the middle), or the heading
   * of the category chip just tapped (to the top).
   */
  var reveal by mutableStateOf<ListReveal?>(null)
    private set

  /** The key of [reveal]. */
  val revealKey: String? get() = reveal?.key

  /**
   * The INBOX task being sorted with the sort strip, or null (requirements §7.1, v0.41). Sorting it selects the next
   * INBOX task, so the INBOX can be emptied one chip tap after another.
   */
  var sortingId by mutableStateOf<String?>(null)
    private set

  fun onNewTaskNameChange(value: String) {
    newTaskName = value
    error = null
  }

  /**
   * A category chip: the category of the next quick add, and that category is shown (requirements §7.1, v0.41). Its
   * heading scrolls to the top of the list; a folded category opens first. Nothing scrolls for a category with no task
   * in the list (none at all, or no match while searching; the folds stay as they are while searching).
   */
  fun onNewTaskPriorityChange(priority: Priority) {
    newTaskPriority = priority
    val groups = toHomeUiState(repository.snapshot.value).groups ?: return
    val searching = searchKey(newTaskName).isNotEmpty()
    if (!searching && priority in FOLDED && groups.any { it.priority == priority }) openFolds = openFolds + priority
    val shown = toFocusList(groups, emptyList(), newTaskName, openFolds).groups
    if (shown.any { it.priority == priority }) reveal = ListReveal(TaskListEntry.Heading(priority).key, atTop = true)
  }

  /** The sort button on an INBOX row: shows the sort strip for that task, or hides it when it is already shown. */
  fun toggleSorting(taskId: String) {
    sortingId = taskId.takeIf { it != sortingId }
  }

  /** The close button of the sort strip. */
  fun stopSorting() {
    sortingId = null
  }

  /**
   * A chip of the sort strip: the drop that moves the sorted task to the end of [priority] (for `onMove`, which also
   * offers an undo), or null when there is no task to sort. The INBOX task below it is selected next, else the one
   * above it; with none left the strip closes. While searching, only the matches count.
   */
  fun sortTo(priority: Priority): TaskDrop? {
    val taskId = sortingId ?: return null
    val groups = toHomeUiState(repository.snapshot.value).groups.orEmpty()
    val inbox = toFocusList(groups, emptyList(), newTaskName, openFolds + Priority.INBOX).groups
      .find { it.priority == Priority.INBOX }?.tasks.orEmpty()
    val index = inbox.indexOfFirst { it.id == taskId }
    if (index < 0) {
      sortingId = null
      return null
    }
    sortingId = (inbox.getOrNull(index + 1) ?: inbox.getOrNull(index - 1))?.id
    val target = groups.find { it.priority == priority }?.tasks.orEmpty().map { it.id }
    return TaskDrop(taskId, priority, target + taskId)
  }

  /** A completed task named like the input, waiting for "Reopen and start / Create new / Cancel" (v0.38). */
  var sameNamePrompt by mutableStateOf<Task?>(null)
    private set

  /** A completed match that was tapped, waiting for "Reopen and start" (v0.38). */
  var pendingReopen by mutableStateOf<Task?>(null)
    private set

  /**
   * The create row, the keyboard action or the + button. When a completed task has exactly that name, asks first, so
   * the time of one task is not split over two (the newest completed one is offered).
   */
  fun quickAdd() {
    val completed = repository.snapshot.value?.tasks.orEmpty()
      .filter { it.completed && !it.deleted }
      .sortedByDescending { it.completedAt }
    sameNamePrompt = sameName(completed, newTaskName)
    if (sameNamePrompt == null) createNew()
  }

  /** "Create new" on the same-name question, or a create without a completed namesake. */
  fun createNew() {
    sameNamePrompt = null
    val input = try {
      normalizeTaskInput(TaskInput(name = newTaskName, priority = newTaskPriority, memo = ""))
    } catch (e: TaskInputException) {
      error = e.error
      return
    }
    val id = repository.add(input)
    // A task added into a fold must be seen, like on the desktop picker.
    if (input.priority in FOLDED) openFolds = openFolds + input.priority
    addedTaskId = id
    reveal = ListReveal(id)
    newTaskName = ""
    newTaskPriority = Priority.DEFAULT
  }

  /** "Reopen and start" on the same-name question: no second confirmation. */
  fun reopenSameName() {
    val task = sameNamePrompt ?: return
    sameNamePrompt = null
    reopenAndStart(task)
  }

  /** "Cancel" on the same-name question: the input stays as typed. */
  fun cancelSameName() {
    sameNamePrompt = null
  }

  fun selectCompleted(task: Task) {
    pendingReopen = task
  }

  fun confirmReopen() {
    val task = pendingReopen ?: return
    pendingReopen = null
    reopenAndStart(task)
  }

  fun cancelReopen() {
    pendingReopen = null
  }

  /**
   * Reopens [task] at the end of the chosen chip category in one write (like the desktop `TaskService.reopen`, so it
   * cannot stop halfway), then starts it. The screen closes when the session starts.
   */
  private fun reopenAndStart(task: Task) {
    val tasks = repository.snapshot.value?.tasks.orEmpty()
    val patch = TaskPatch(completed = false, priority = newTaskPriority).withEndSortOrder(task.id, tasks, Instant.now())
    repository.update(task.id, patch)
    startTask(task.id, task.name)
  }

  /** A tap on a fold bar. Opening scrolls to the fold's heading, since its group joins the list at its usual place. */
  fun toggleFold(priority: Priority) {
    val heading = TaskListEntry.Heading(priority).key
    if (priority in openFolds) {
      openFolds = openFolds - priority
      // Cleared, so that opening it again scrolls once more.
      if (revealKey == heading) reveal = null
      // The strip of a task that is no longer shown would sort something out of sight.
      if (priority == Priority.INBOX) sortingId = null
    } else {
      openFolds = openFolds + priority
      reveal = ListReveal(heading)
    }
  }

  /**
   * The task waiting for the start confirmation, or null. Only the screen knows about it: the
   * controller stays Prompting until "OK" (design §5.7).
   */
  var pendingStart by mutableStateOf<PendingStart?>(null)
    private set

  /** A tap on a task asks before starting it, so a stray tap records nothing (M-13). */
  fun select(taskId: String, taskName: String) {
    pendingStart = PendingStart(taskId, taskName)
  }

  /** "OK" on the confirmation: starts the phone session. */
  fun confirmStart() {
    val pending = pendingStart ?: return
    pendingStart = null
    startTask(pending.taskId, pending.taskName)
  }

  /** "選び直す", Back, or a tap outside the dialog: back to the list. */
  fun cancelStart() {
    pendingStart = null
  }

  /** The hold sheet (M-20, design §5.7): open, with its duration and reason. */
  var holdSheetOpen by mutableStateOf(false)
    private set

  /** The duration in half hours, 1 (30 min) to [MAX_HOLD_HALF_HOURS] (72 h). Starts at 1 hour. */
  var holdHalfHours by mutableStateOf(DEFAULT_HOLD_HALF_HOURS)
    private set

  var holdReason by mutableStateOf("")
    private set

  /** The reason has enough characters; the button stays disabled until then. */
  val canHold: Boolean get() = isValidHoldReason(holdReason)

  fun openHoldSheet() {
    holdSheetOpen = true
  }

  /** "キャンセル", Back, or a tap outside: back to the list, still Prompting. */
  fun closeHoldSheet() {
    holdSheetOpen = false
  }

  /** The two wheels. 0 h 0 min becomes 30 min, and 72 h 30 min becomes 72 h. */
  fun setHoldTime(hours: Int, minutes: Int) {
    holdHalfHours = (hours * 2 + minutes / 30).coerceIn(1, MAX_HOLD_HALF_HOURS)
  }

  fun onHoldReasonChange(value: String) {
    holdReason = value
  }

  /** "一時停止": no confirmation, the reason was the hurdle (Q-A12). */
  fun hold() {
    if (!canHold) return
    holdSheetOpen = false
    holdScreen(holdHalfHours, holdReason)
  }

  /** Swipe on a row (design §5.7): completes the task without closing the screen. */
  fun complete(taskId: String) = repository.update(taskId, TaskPatch(completed = true))

  /** "元に戻す" on the snackbar. Also clears `completedAt`. */
  fun undoComplete(taskId: String) = repository.update(taskId, TaskPatch(completed = false))

  /** A row dropped after a drag (design §5.7): moves the task without closing the screen. */
  fun move(drop: TaskDrop): TaskMove? = repository.moveTask(drop)

  fun undoMove(move: TaskMove) = repository.undoMove(move)
}

private const val DEFAULT_HOLD_HALF_HOURS = 2
