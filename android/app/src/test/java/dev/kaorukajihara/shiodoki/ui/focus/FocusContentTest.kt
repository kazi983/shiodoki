package dev.kaorukajihara.shiodoki.ui.focus

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import dev.kaorukajihara.shiodoki.data.DesktopStateRepository
import dev.kaorukajihara.shiodoki.data.DesktopStateSnapshot
import dev.kaorukajihara.shiodoki.data.FakeTaskRepository
import dev.kaorukajihara.shiodoki.model.Priority
import dev.kaorukajihara.shiodoki.model.TaskInput
import dev.kaorukajihara.shiodoki.task
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The fold bars and the quick add chips of the focus screen (requirements §7.1, §5.5), in English, on a common phone
 * size (Robolectric's default screen leaves the list almost no height under the input, chips and bars).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w360dp-h740dp")
class FocusContentTest {
  @get:Rule val rule = createComposeRule()

  private val repo = FakeTaskRepository(
    listOf(
      task("n1"),
      task("i1", priority = Priority.INBOX),
      task("i2", priority = Priority.INBOX),
      task("r1", priority = Priority.ROUTINE),
    ),
  )
  private val desktop = object : DesktopStateRepository {
    override val snapshot = MutableStateFlow<DesktopStateSnapshot?>(null)
  }
  private val vm = FocusViewModel(repo, desktop, flowOf(null)) { _, _ -> }

  private fun clickLabel(label: String) = SemanticsMatcher("click label $label") {
    it.config.getOrNull(SemanticsActions.OnClick)?.label == label
  }

  @Test
  fun `INBOX and ROUTINE start folded and open into the list`() {
    rule.setContent { FocusContent(vm) }
    rule.onNodeWithText("n1").assertIsDisplayed()
    rule.onNodeWithText("i1").assertDoesNotExist()
    rule.onNodeWithText("r1").assertDoesNotExist()
    rule.onNode(clickLabel("Open")).assertIsDisplayed()

    rule.onNode(clickLabel("Open to sort")).performClick()
    rule.onNodeWithText("i1").assertIsDisplayed()
    rule.onNodeWithText("r1").assertDoesNotExist()

    rule.onNode(clickLabel("Close")).performClick()
    rule.onNodeWithText("i1").assertDoesNotExist()
    rule.onNode(clickLabel("Open to sort")).assertIsDisplayed()
  }

  @Test
  fun `a chip chooses the category of the next quick add only`() {
    rule.setContent { FocusContent(vm) }
    rule.onNodeWithText("Search or create").performTextInput("Report")
    rule.onNode(hasText("NOW") and isSelectable()).performClick()
    rule.onNodeWithContentDescription("Create task").performClick()

    assertEquals(listOf(TaskInput("Report", Priority.NOW, "")), repo.added)
    assertEquals(Priority.INBOX, vm.newTaskPriority)
  }

  @Test
  fun `an INBOX row's sort button shows the strip, and a chip moves on to the next INBOX task`() {
    rule.setContent { FocusContent(vm) }
    rule.onNode(clickLabel("Open to sort")).performClick()
    rule.onNodeWithContentDescription("Sort n1").assertDoesNotExist()
    rule.onNodeWithContentDescription("Sort i1").performClick()
    rule.onNodeWithText("Move to").assertIsDisplayed()

    rule.onNodeWithContentDescription("Move i1 to SOMEDAY").performClick()
    assertEquals("i1", repo.updates.single().first)
    assertEquals(Priority.SOMEDAY, repo.updates.single().second.priority)
    rule.onNodeWithContentDescription("Move i2 to SOMEDAY").assertIsDisplayed()

    rule.onNodeWithContentDescription("Stop sorting").performClick()
    rule.onNodeWithText("Move to").assertDoesNotExist()
  }

  @Test
  fun `typing filters the list, opens folded matches and offers to create`() {
    rule.setContent { FocusContent(vm) }
    rule.onNodeWithText("Search or create").performTextInput("I")
    rule.onNodeWithText("i1").assertIsDisplayed()
    rule.onNodeWithText("n1").assertDoesNotExist()
    // The folds are in the list while searching, so their bars are gone.
    rule.onNode(clickLabel("Open to sort")).assertDoesNotExist()

    rule.onNodeWithText("Create “I” in INBOX").performClick()
    assertEquals(listOf(TaskInput("I", Priority.INBOX, "")), repo.added)
  }

  @Test
  fun `an exact open name hides the create row, and a completed match asks before reopening`() {
    repo.snapshot.value = repo.snapshot.value?.let { snap ->
      snap.copy(tasks = snap.tasks + task("d1", name = "Report", completed = true, completedAt = "2026-11-28T00:00:00Z"))
    }
    rule.setContent { FocusContent(vm) }
    rule.onNodeWithText("Search or create").performTextInput("N1")
    rule.onNodeWithText("Create “N1” in INBOX").assertDoesNotExist()

    rule.onNodeWithText("N1").performTextClearance()
    rule.onNodeWithText("Search or create").performTextInput("rep")
    rule.onNodeWithText("Completed (1)").assertIsDisplayed()
    rule.onNodeWithText("Report").performClick()
    rule.onNodeWithText("“Report” is completed. Reopen it in INBOX and start?").assertIsDisplayed()
  }
}
