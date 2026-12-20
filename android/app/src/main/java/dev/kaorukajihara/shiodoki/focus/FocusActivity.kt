package dev.kaorukajihara.shiodoki.focus

import dev.kaorukajihara.shiodoki.ui.components.SwipeRevealHost
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.kaorukajihara.shiodoki.MainActivity
import dev.kaorukajihara.shiodoki.ShiodokiApp
import dev.kaorukajihara.shiodoki.ui.focus.FocusContent
import dev.kaorukajihara.shiodoki.ui.focus.FocusViewModel
import dev.kaorukajihara.shiodoki.ui.theme.ShiodokiTheme
import kotlinx.coroutines.launch

/**
 * The focus screen (design §5.7, §6.4). Its own task, excluded from recents and never over the
 * lock screen (manifest). It never decides when to close: it follows [FocusController.state].
 */
class FocusActivity : ComponentActivity() {
  private val controller by lazy { (application as ShiodokiApp).container.focusController }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // Only on a fresh start: a recreated activity (rotation) must not count the tap again.
    if (savedInstanceState == null && !handlePickRequest(intent)) return
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
    )
    // Full screen except the status bar (design §5.7). A swipe from the edge shows the
    // navigation bar for a moment, so Home stays reachable (the screen comes back a minute
    // later). Back does nothing.
    WindowCompat.getInsetsController(window, window.decorView).apply {
      systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
      hide(WindowInsetsCompat.Type.navigationBars())
    }
    // Not tied to STARTED: after a screen off the activity is stopped, and it must still close.
    lifecycleScope.launch {
      controller.state.collect { if (it != FocusState.Prompting) finishAndRemoveTask() }
    }
    val container = (application as ShiodokiApp).container
    setContent {
      ShiodokiTheme {
        SwipeRevealHost {
          FocusContent(
            viewModel {
              FocusViewModel(
                repository = container.taskRepository,
                desktopStateRepository = container.desktopStateRepository,
                lastSelectedTaskId = container.localStore.lastSelectedTaskId,
                holdScreen = controller::onHold,
                startTask = controller::onTaskSelected,
              )
            },
          )
        }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    handlePickRequest(intent)
  }

  /**
   * A tap on the ongoing notification (design §6.7) asks the controller to show this screen.
   * When it may not, the app opens instead and this activity closes. Returns whether to stay.
   */
  private fun handlePickRequest(intent: Intent): Boolean {
    if (intent.action != ACTION_PICK || controller.onPickRequested()) return true
    startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    finishAndRemoveTask()
    return false
  }

  /**
   * Leaving without a choice (Home, another app) shows the screen again a minute later (M-14).
   * Back never gets here: FocusContent consumes it. After a choice the state is Running, and
   * after a screen off Idle, so this does nothing.
   */
  override fun onStop() {
    super.onStop()
    if (!isChangingConfigurations) controller.onLeave()
  }

  companion object {
    private const val ACTION_PICK = "dev.kaorukajihara.shiodoki.action.PICK_TASK"

    /** Opens this screen to choose a task now, ending a running session (the notification tap). */
    fun pickIntent(context: Context): Intent =
      Intent(context, FocusActivity::class.java).setAction(ACTION_PICK).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  }
}
