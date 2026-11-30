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
    rule.onNodeWithText("New task").performTextInput("Report")
    rule.onNode(hasText("NOW") and isSelectable()).performClick()
    rule.onNodeWithContentDescription("Add task").performClick()

    assertEquals(listOf(TaskInput("Report", Priority.NOW, "")), repo.added)
    assertEquals(Priority.INBOX, vm.newTaskPriority)
  }
}
