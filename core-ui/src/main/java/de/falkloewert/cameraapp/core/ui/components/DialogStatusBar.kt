package de.falkloewert.cameraapp.core.ui.components

import android.view.WindowInsets
import android.view.WindowInsetsController
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider

/**
 * Keeps the status bar hidden while a sheet or dialog opened from an immersive screen is open: a dialog is a window
 * of its own and brings the bar back otherwise (the screen below does not move, its layout reserves the space).
 * Call it inside the sheet's content; outside a dialog window it does nothing.
 */
@Composable
fun HideStatusBarInDialog() {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return
    DisposableEffect(window) {
        window.insetsController?.apply {
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsets.Type.statusBars())
        }
        onDispose { }
    }
}
