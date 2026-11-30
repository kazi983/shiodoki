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
import dev.kaorukajihara.shiodoki.model.DesktopState
import dev.kaorukajihara.shiodoki.model.Priority
import dev.kaorukajihara.shiodoki.model.Task
import dev.kaorukajihara.shiodoki.model.TaskDrop
import dev.kaorukajihara.shiodoki.model.TaskInput
import dev.kaorukajihara.shiodoki.model.TaskInputError
import dev.kaorukajihara.shiodoki.model.TaskInputException
import dev.kaorukajihara.shiodoki.model.TaskPatch
import dev.kaorukajihara.shiodoki.model.normalizeTaskInput
import dev.kaorukajihara.shiodoki.ui.components.TaskListEntry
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

  /** The list entry to scroll to the middle: a task just added, or the heading of a fold just opened. */
  var revealKey by mutableStateOf<String?>(null)
    private set

  fun onNewTaskNameChange(value: String) {
    newTaskName = value
    error = null
  }

  fun onNewTaskPriorityChange(priority: Priority) {
    newTaskPriority = priority
  }

  fun quickAdd() {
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
    revealKey = id
    newTaskName = ""
    newTaskPriority = Priority.DEFAULT
  }

  /** A tap on a fold bar. Opening scrolls to the fold's heading, since its group joins the list at its usual place. */
  fun toggleFold(priority: Priority) {
    val heading = TaskListEntry.Heading(priority).key
    if (priority in openFolds) {
      openFolds = openFolds - priority
      // Cleared, so that opening it again scrolls once more.
      if (revealKey == heading) revealKey = null
    } else {
      openFolds = openFolds + priority
      revealKey = heading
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

  /** Swipe on a row (design §5.7): completes the task without closing the screen. */
  fun complete(taskId: String) = repository.update(taskId, TaskPatch(completed = true))

  /** "元に戻す" on the snackbar. Also clears `completedAt`. */
  fun undoComplete(taskId: String) = repository.update(taskId, TaskPatch(completed = false))

  /** A row dropped after a drag (design §5.7): moves the task without closing the screen. */
  fun move(drop: TaskDrop): TaskMove? = repository.moveTask(drop)

  fun undoMove(move: TaskMove) = repository.undoMove(move)
}
