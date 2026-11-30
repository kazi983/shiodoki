package dev.kaorukajihara.shiodoki.ui.focus

import dev.kaorukajihara.shiodoki.data.DesktopStateRepository
import dev.kaorukajihara.shiodoki.data.DesktopStateSnapshot
import dev.kaorukajihara.shiodoki.data.FakeTaskRepository
import dev.kaorukajihara.shiodoki.model.Priority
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
  private val vm by lazy { FocusViewModel(repo, desktop, flowOf(null)) { id, name -> started += id to name } }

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
