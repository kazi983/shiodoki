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
  fun `an invalid quick add keeps the chosen category`() {
    vm.onNewTaskPriorityChange(Priority.NOW)
    vm.onNewTaskNameChange("  ")
    vm.quickAdd()
    assertEquals(TaskInputError.NAME_EMPTY, vm.error)
    assertEquals(Priority.NOW, vm.newTaskPriority)
    assertTrue(repo.added.isEmpty())
  }

  @Test
  fun `an added task is revealed`() {
    vm.onNewTaskNameChange("牛乳")
    vm.quickAdd()
    assertEquals("new-1", vm.revealKey)
  }

  @Test
  fun `each chip tap scrolls again`() {
    vm.onNewTaskPriorityChange(Priority.SOMEDAY)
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
  fun `a chip scrolls to its heading, and nothing scrolls for a category without tasks`() {
    vm.onNewTaskPriorityChange(Priority.INBOX)
    assertEquals(TaskListEntry.Heading(Priority.INBOX).key, vm.revealKey)

    vm.onNewTaskPriorityChange(Priority.ROUTINE)
    assertEquals(TaskListEntry.Heading(Priority.INBOX).key, vm.revealKey)
    assertEquals(Priority.ROUTINE, vm.newTaskPriority)
  }

  @Test
  fun `while searching a chip scrolls only to a heading with matches`() {
    vm.onNewTaskNameChange("i")
    vm.onNewTaskPriorityChange(Priority.INBOX)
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
  fun `the sort button toggles the strip`() {
    vm.toggleSorting("i1")
    assertEquals("i1", vm.sortingId)
    vm.toggleSorting("i1")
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
  fun `an empty input shows every category and no search parts`() {
    val list = toFocusList(groups, completed, "  ")
    assertFalse(list.searching)
    assertEquals(groups, list.groups)
    assertNull(list.createName)
    assertTrue(list.completed.isEmpty())
  }

  @Test
  fun `searching lists the matches at their place and offers the trimmed name`() {
    val list = toFocusList(groups, completed, " REPORT ")
    assertTrue(list.searching)
    assertEquals(listOf("n1", "i1"), list.groups.flatMap { g -> g.tasks.map { it.id } })
    assertEquals("REPORT", list.createName)
    assertEquals(listOf("d1"), list.completed.map { it.id })
    assertEquals(1, list.completedTotal)
  }

  @Test
  fun `an exact open name offers no create row, a completed one still does`() {
    assertNull(toFocusList(groups, completed, "write report").createName)
    assertEquals("old report", toFocusList(groups, completed, "old report").createName)
  }

  @Test
  fun `no match leaves only the create row`() {
    val list = toFocusList(groups, completed, "milk")
    assertTrue(list.groups.isEmpty())
    assertEquals("milk", list.createName)
    assertEquals(0, list.completedTotal)
  }
}
