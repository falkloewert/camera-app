package de.falkloewert.cameraapp.v2

import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect

/**
 * Space the camera screen keeps free at the top: the status bar's height (or the camera hole's, whichever is
 * larger) whether the bar is shown, hidden or swiped back in. Reading the insets ignoring visibility is what keeps
 * the layout from jumping when the bar comes and goes (and the same as on the screens that keep the bar).
 */
internal val cameraTopInsets: WindowInsets
    @OptIn(ExperimentalLayoutApi::class)
    @Composable get() = WindowInsets.statusBarsIgnoringVisibility.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top)

/**
 * Screen at full brightness while this is in the composition (ring light, #123); back to the system's level after.
 */
@Composable
internal fun FullBrightness() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val before = window.attributes.screenBrightness
        window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL }
        onDispose { window.attributes = window.attributes.apply { screenBrightness = before } }
    }
}

/**
 * Hides the status bar while this is in the composition (the camera screen, Issue #63); a swipe from the top
 * edge shows it for a moment (transient bar, it overlays and does not push the layout). Other screens keep their bar:
 * it comes back when this leaves the composition. The navigation bar is not touched.
 */
@Composable
internal fun ImmersiveStatusBar() {
    val window = LocalActivity.current?.window ?: return
    val view = LocalView.current
    val controller = remember(window, view) { WindowCompat.getInsetsController(window, view) }
    // Hide again when the app comes back (a permission dialog or the system settings may have shown the bar) and
    // whenever the window gains focus (a hide request before the first focus after a start is ignored).
    fun hide() {
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.statusBars())
    }
    LifecycleResumeEffect(controller) {
        hide()
        onPauseOrDispose { }
    }
    DisposableEffect(view) {
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus -> if (hasFocus) hide() }
        view.viewTreeObserver.addOnWindowFocusChangeListener(listener)
        onDispose { view.viewTreeObserver.removeOnWindowFocusChangeListener(listener) }
    }
    DisposableEffect(controller) {
        onDispose { controller.show(WindowInsetsCompat.Type.statusBars()) }
    }
}
