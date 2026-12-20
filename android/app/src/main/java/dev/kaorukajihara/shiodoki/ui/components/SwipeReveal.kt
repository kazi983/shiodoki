package dev.kaorukajihara.shiodoki.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow

/**
 * Keeps track of the one swipe row whose button is showing. A tap anywhere but that button closes it, and the tap
 * does nothing else (it does not start or open the row under it).
 */
@Stable
class SwipeRevealController {
  private var close: (() -> Unit)? = null
  private var buttonBounds: () -> Rect? = { null }

  /** Called by a row when its button shows; a row already open closes first. */
  fun opened(close: () -> Unit, buttonBounds: () -> Rect?) {
    val previous = this.close
    if (previous != null && previous !== close) previous()
    this.close = close
    this.buttonBounds = buttonBounds
  }

  /** Called by a row when it closes. */
  fun closed(close: () -> Unit) {
    if (this.close === close) {
      this.close = null
      buttonBounds = { null }
    }
  }

  /** Closes the open row unless [positionInWindow] is on its button; returns whether one was closed. */
  fun closeUnlessOnButton(positionInWindow: Offset): Boolean {
    val close = close ?: return false
    if (buttonBounds()?.contains(positionInWindow) == true) return false
    closed(close)
    close()
    return true
  }
}

val LocalSwipeRevealController = staticCompositionLocalOf { SwipeRevealController() }

/** Wraps a screen so a tap outside an open swipe row's button closes that row. */
@Composable
fun SwipeRevealHost(content: @Composable () -> Unit) {
  val controller = remember { SwipeRevealController() }
  var coordinates: LayoutCoordinates? = null
  Box(
    Modifier
      .onGloballyPositioned { coordinates = it }
      .pointerInput(controller) {
        awaitEachGesture {
          // Initial pass: seen before the rows, so the tap can be consumed and not reach them.
          val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
          val origin = coordinates?.positionInWindow() ?: Offset.Zero
          if (controller.closeUnlessOnButton(origin + down.position)) down.consume()
        }
      },
  ) {
    CompositionLocalProvider(LocalSwipeRevealController provides controller) { content() }
  }
}
