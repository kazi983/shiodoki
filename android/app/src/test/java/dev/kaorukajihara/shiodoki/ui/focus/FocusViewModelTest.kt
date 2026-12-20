package dev.kaorukajihara.shiodoki.ui.focus

import dev.kaorukajihara.shiodoki.data.DesktopStateRepository
import dev.kaorukajihara.shiodoki.data.DesktopStateSnapshot
import dev.kaorukajihara.shiodoki.data.FakeTaskRepository
import dev.kaorukajihara.shiodoki.model.Priority
import dev.kaorukajihara.shiodoki.model.TaskDrop
import dev.kaorukajihara.shiodoki.model.TaskInput
import dev.kaorukajihara.shiodoki.model.TaskInputError
import dev.kaorukajihara.shiodoki.task
import dev.kaorukajihara.shiodoki.ui.components.TaskListEntry
import dev.kaorukajihara.shiodoki.ui.home.PriorityGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FocusViewModelTest {
  private val repo = FakeTaskRepository(listOf(task("t1"), task("t2")))
  private val desktop = object : DesktopStateRepository {
    override val snapshot = MutableStateFlow<DesktopStateSnapshot?>(null)
  }
  private val started = mutableListOf<Pair<String, String>>()
  private val held = mutableListOf<Pair<Int, String>>()
  private val vm by lazy {
    FocusViewModel(repo, desktop, flowOf(null), holdScreen = { h, r -> held += h to r }) { id, name ->
      started += id to name
    }
  }

  // viewModelScope runs on Dispatchers.Main, which a JVM test does not have.
  @Before
  fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

  @After
  fun tearDown() = Dispatchers.resetMain()

  @Test
  fun `selecting a task asks first and starts nothing`() {
    vm.select("t1", "資料作成")
    assertEquals(PendingStart("t1", "資料作成"), vm.pendingStart)
    assertTrue(started.isEmpty())
  }

  @Test
  fun `OK starts the pending task once`() {
    vm.select("t1", "資料作成")
    vm.confirmStart()
    vm.confirmStart()
    assertEquals(listOf("t1" to "資料作成"), started)
    assertNull(vm.pendingStart)
  }

  @Test
  fun `choosing again starts nothing and the next choice is the one started`() {
    vm.select("t1", "資料作成")
    vm.cancelStart()
    assertNull(vm.pendingStart)
    vm.confirmStart()
    assertTrue(started.isEmpty())

    vm.select("t2", "読書")
    vm.confirmStart()
    assertEquals(listOf("t2" to "読書"), started)
  }

  // --- hold sheet (M-20) ---

  @Test
  fun `the hold sheet starts at one hour and closes without holding`() {
    vm.openHoldSheet()
    assertTrue(vm.holdSheetOpen)
    assertEquals(2, vm.holdHalfHours)
    vm.closeHoldSheet()
    assertEquals(false, vm.holdSheetOpen)
    assertTrue(held.isEmpty())
  }

  @Test
  fun `the wheels keep the duration between 30 minutes and 72 hours`() {
    vm.setHoldTime(48, 30)
    assertEquals(97, vm.holdHalfHours)
    vm.setHoldTime(0, 0)
    assertEquals(1, vm.holdHalfHours)
    vm.setHoldTime(72, 30)
    assertEquals(144, vm.holdHalfHours)
  }

  @Test
  fun `hold needs a reason of 3 characters`() {
    vm.openHoldSheet()
    vm.setHoldTime(3, 0)
    vm.onHoldReasonChange("旅行")
    vm.hold()
    assertTrue(held.isEmpty())
    assertEquals(false, vm.canHold)
    vm.onHoldReasonChange("旅行中")
    vm.hold()
    assertEquals(listOf(6 to "旅行中"), held)
    assertEquals(false, vm.holdSheetOpen)
  }

  @Test
  fun `quick add goes to INBOX by default and the chosen category resets after each add`() {
    vm.onNewTaskNameChange(" 牛乳 ")
    vm.quickAdd()
    vm.onNewTaskPriorityChange(Priority.NOW)
    vm.onNewTaskNameChange("資料作成")
    vm.quickAdd()

    assertEquals(
      listOf(TaskInput("牛乳", Priority.INBOX, ""), TaskInput("資料作成", Priority.NOW, "")),
      repo.added,
    )
    assertEquals(Priority.INBOX, vm.newTaskPriority)
    assertEquals("", vm.newTaskName)
  }

  @Test
  fun `a task added into a fold opens it and is revealed`() {
    vm.onNewTaskNameChange("牛乳")
    vm.quickAdd()
    assertEquals(setOf(Priority.INBOX), vm.openFolds)
    assertEquals("new-1", vm.addedTaskId)
    assertEquals("new-1", vm.revealKey)

    vm.onNewTaskPriorityChange(Priority.NOW)
    vm.onNewTaskNameChange("資料作成")
    vm.quickAdd()
    assertEquals(setOf(Priority.INBOX), vm.openFolds)

    vm.onNewTaskPriorityChange(Priority.ROUTINE)
    vm.onNewTaskNameChange("ストレッチ")
    vm.quickAdd()
    assertEquals(setOf(Priority.INBOX, Priority.ROUTINE), vm.openFolds)
    assertEquals("new-3", vm.revealKey)
  }

  @Test
  fun `an invalid quick add keeps the chosen category`() {
    vm.onNewTaskPriorityChange(Priority.NOW)
    vm.onNewTaskNameChange("  ")
    vm.quickAdd()
    assertEquals(TaskInputError.NAME_EMPTY, vm.error)
    assertEquals(Priority.NOW, vm.newTaskPriority)
    assertTrue(repo.added.isEmpty())
  }

  @Test
  fun `opening a fold reveals its heading, and closing lets the next open reveal it again`() {
    assertTrue(vm.openFolds.isEmpty())
    val heading = TaskListEntry.Heading(Priority.ROUTINE).key

    vm.toggleFold(Priority.ROUTINE)
    assertEquals(setOf(Priority.ROUTINE), vm.openFolds)
    assertEquals(heading, vm.revealKey)

    vm.toggleFold(Priority.ROUTINE)
    assertTrue(vm.openFolds.isEmpty())
    assertNull(vm.revealKey)
  }
}

/** The category chips show their category, and the sort strip sorts INBOX one task after another (v0.41). */
@OptIn(ExperimentalCoroutinesApi::class)
class FocusChipAndSortTest {
  private val repo = FakeTaskRepository(
    listOf(
      task("n1"),
      task("s1", priority = Priority.SOMEDAY),
      task("i1", priority = Priority.INBOX, createdAt = "2026-01-01T00:00:01Z"),
      task("i2", priority = Priority.INBOX, createdAt = "2026-01-01T00:00:02Z"),
      task("i3", priority = Priority.INBOX, createdAt = "2026-01-01T00:00:03Z"),
    ),
  )
  private val desktop = object : DesktopStateRepository {
    override val snapshot = MutableStateFlow<DesktopStateSnapshot?>(null)
  }
  private val vm by lazy { FocusViewModel(repo, desktop, flowOf(null)) { _, _ -> } }

  @Before
  fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

  @After
  fun tearDown() = Dispatchers.resetMain()

  @Test
  fun `a chip scrolls its heading to the top, each time it is tapped`() {
    vm.onNewTaskPriorityChange(Priority.SOMEDAY)
    val first = vm.reveal
    assertEquals(TaskListEntry.Heading(Priority.SOMEDAY).key, first?.key)
    assertTrue(first!!.atTop)

    vm.onNewTaskPriorityChange(Priority.SOMEDAY)
    assertTrue("a new request scrolls again", vm.reveal !== first)
  }

  @Test
  fun `a chip opens its fold, and nothing scrolls for a category without tasks`() {
    vm.onNewTaskPriorityChange(Priority.INBOX)
    assertEquals(setOf(Priority.INBOX), vm.openFolds)
    assertEquals(TaskListEntry.Heading(Priority.INBOX).key, vm.revealKey)

    vm.onNewTaskPriorityChange(Priority.ROUTINE)
    assertEquals("no ROUTINE tasks: no bar to open", setOf(Priority.INBOX), vm.openFolds)
    assertEquals(TaskListEntry.Heading(Priority.INBOX).key, vm.revealKey)
    assertEquals(Priority.ROUTINE, vm.newTaskPriority)
  }

  @Test
  fun `while searching a chip leaves the folds alone and scrolls only to a heading with matches`() {
    vm.onNewTaskNameChange("i")
    vm.onNewTaskPriorityChange(Priority.INBOX)
    assertTrue(vm.openFolds.isEmpty())
    assertEquals(TaskListEntry.Heading(Priority.INBOX).key, vm.revealKey)

    vm.onNewTaskPriorityChange(Priority.NOW)
    assertEquals("n1 does not match", TaskListEntry.Heading(Priority.INBOX).key, vm.revealKey)
  }

  @Test
  fun `sorting moves the task to the end of the category and chooses the next INBOX task`() {
    vm.toggleSorting("i2")
    assertEquals(TaskDrop("i2", Priority.SOMEDAY, listOf("s1", "i2")), vm.sortTo(Priority.SOMEDAY))
    assertEquals("the one below", "i3", vm.sortingId)

    // The sorted task leaves the INBOX with the next snapshot.
    repo.snapshot.value = repo.snapshot.value?.let { snap ->
      snap.copy(tasks = snap.tasks.map { if (it.id == "i2") it.copy(priority = Priority.SOMEDAY) else it })
    }
    assertEquals(TaskDrop("i3", Priority.NOW, listOf("n1", "i3")), vm.sortTo(Priority.NOW))
    assertEquals("the last one: the one above", "i1", vm.sortingId)
  }

  @Test
  fun `sorting the last INBOX task closes the strip`() {
    vm.toggleSorting("i1")
    vm.onNewTaskNameChange("i1")
    assertEquals(TaskDrop("i1", Priority.BREAK, listOf("i1")), vm.sortTo(Priority.BREAK))
    assertNull("the only match", vm.sortingId)
    assertNull(vm.sortTo(Priority.BREAK))
  }

  @Test
  fun `the sort button toggles the strip, and closing the INBOX fold closes it`() {
    vm.toggleSorting("i1")
    assertEquals("i1", vm.sortingId)
    vm.toggleSorting("i1")
    assertNull(vm.sortingId)

    vm.toggleFold(Priority.INBOX)
    vm.toggleSorting("i1")
    vm.toggleFold(Priority.INBOX)
    assertNull(vm.sortingId)
  }
}

@OptIn(ExperimentalCoroutinesApi::class)
class FocusReopenTest {
  private val done = task("d1", name = "Report", priority = Priority.SOMEDAY, completed = true, completedAt = "2026-11-28T00:00:00Z")
  private val repo = FakeTaskRepository(listOf(task("t1"), done))
  private val desktop = object : DesktopStateRepository {
    override val snapshot = MutableStateFlow<DesktopStateSnapshot?>(null)
  }
  private val started = mutableListOf<Pair<String, String>>()
  private val vm by lazy { FocusViewModel(repo, desktop, flowOf(null)) { id, name -> started += id to name } }

  @Before
  fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

  @After
  fun tearDown() = Dispatchers.resetMain()

  @Test
  fun `creating a completed name asks first and adds nothing`() {
    vm.onNewTaskNameChange(" report ")
    vm.quickAdd()
    assertEquals(done, vm.sameNamePrompt)
    assertTrue(repo.added.isEmpty())

    vm.cancelSameName()
    assertNull(vm.sameNamePrompt)
    assertEquals(" report ", vm.newTaskName)
  }

  @Test
  fun `create new adds a second task anyway`() {
    vm.onNewTaskNameChange("Report")
    vm.quickAdd()
    vm.createNew()
    assertEquals(listOf(TaskInput("Report", Priority.INBOX, "")), repo.added)
    assertNull(vm.sameNamePrompt)
  }

  @Test
  fun `reopen and start writes one patch into the chip category and starts`() {
    vm.onNewTaskPriorityChange(Priority.NOW)
    vm.onNewTaskNameChange("Report")
    vm.quickAdd()
    vm.reopenSameName()

    val (id, patch) = repo.updates.single()
    assertEquals("d1", id)
    assertEquals(false, patch.completed)
    assertEquals(Priority.NOW, patch.priority)
    // At the end of NOW, after t1.
    assertTrue(patch.sortOrder!! > task("t1").order)
    assertEquals(listOf("d1" to "Report"), started)
  }

  @Test
  fun `a tapped completed match starts only after the confirmation`() {
    vm.selectCompleted(done)
    assertTrue(started.isEmpty())
    vm.cancelReopen()
    vm.confirmReopen()
    assertTrue(started.isEmpty())

    vm.selectCompleted(done)
    vm.confirmReopen()
    assertEquals(Priority.INBOX, repo.updates.single().second.priority)
    assertEquals(listOf("d1" to "Report"), started)
  }
}

class FocusListTest {
  private val now = PriorityGroup(Priority.NOW, listOf(task("n1", name = "Write report")))
  private val inbox = PriorityGroup(Priority.INBOX, listOf(task("i1", name = "Report idea", priority = Priority.INBOX)))
  private val groups = listOf(now, inbox)
  private val completed = listOf(task("d1", name = "Old report", completed = true, completedAt = "2026-11-28T00:00:00Z"))

  @Test
  fun `an empty input shows the folds and no search parts`() {
    val list = toFocusList(groups, completed, "  ", open = emptySet())
    assertFalse(list.searching)
    assertEquals(listOf(now), list.groups)
    assertEquals(listOf(FoldBar(Priority.INBOX, 1, open = false)), list.bars)
    assertNull(list.createName)
    assertTrue(list.completed.isEmpty())
  }

  @Test
  fun `searching lists folded matches at their place, hides the bars and offers the trimmed name`() {
    val list = toFocusList(groups, completed, " REPORT ", open = emptySet())
    assertTrue(list.searching)
    assertEquals(listOf("n1", "i1"), list.groups.flatMap { g -> g.tasks.map { it.id } })
    assertTrue(list.bars.isEmpty())
    assertEquals("REPORT", list.createName)
    assertEquals(listOf("d1"), list.completed.map { it.id })
    assertEquals(1, list.completedTotal)
  }

  @Test
  fun `an exact open name offers no create row, a completed one still does`() {
    assertNull(toFocusList(groups, completed, "write report", open = emptySet()).createName)
    assertEquals("old report", toFocusList(groups, completed, "old report", open = emptySet()).createName)
  }

  @Test
  fun `no match leaves only the create row`() {
    val list = toFocusList(groups, completed, "milk", open = emptySet())
    assertTrue(list.groups.isEmpty())
    assertEquals("milk", list.createName)
    assertEquals(0, list.completedTotal)
  }
}

class FoldGroupsTest {
  private val now = PriorityGroup(Priority.NOW, listOf(task("n1")))
  private val routine = PriorityGroup(Priority.ROUTINE, listOf(task("r1", priority = Priority.ROUTINE)))
  private val inbox = PriorityGroup(
    Priority.INBOX,
    listOf(task("i1", priority = Priority.INBOX), task("i2", priority = Priority.INBOX)),
  )

  @Test
  fun `closed folds leave the list and get a bar each, INBOX above ROUTINE`() {
    val folded = foldGroups(listOf(now, routine, inbox), open = emptySet())
    assertEquals(listOf(now), folded.groups)
    assertEquals(
      listOf(FoldBar(Priority.INBOX, 2, open = false), FoldBar(Priority.ROUTINE, 1, open = false)),
      folded.bars,
    )
  }

  @Test
  fun `an open fold is listed at its usual place and keeps its bar`() {
    val folded = foldGroups(listOf(now, routine, inbox), open = setOf(Priority.ROUTINE))
    assertEquals(listOf(now, routine), folded.groups)
    assertEquals(listOf(true), folded.bars.filter { it.priority == Priority.ROUTINE }.map { it.open })
  }

  @Test
  fun `with both folds open the list keeps the category order`() {
    val folded = foldGroups(listOf(now, routine, inbox), open = setOf(Priority.INBOX, Priority.ROUTINE))
    assertEquals(listOf(now, routine, inbox), folded.groups)
  }

  @Test
  fun `a folded category without tasks has no bar`() {
    val folded = foldGroups(listOf(now), open = setOf(Priority.INBOX))
    assertEquals(listOf(now), folded.groups)
    assertTrue(folded.bars.isEmpty())
  }
}
