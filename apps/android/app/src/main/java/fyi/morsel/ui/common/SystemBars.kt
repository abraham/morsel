package fyi.morsel.ui.common

import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

/**
 * Uses light system bar icons over transparent bars while in composition, for screens that draw a
 * dark background edge-to-edge regardless of the app theme (camera, full-screen photos). The
 * activity's default theme-based styling is restored when this leaves composition.
 */
@Composable
fun DarkSystemBarsEffect() {
    val view = LocalView.current
    val dialogWindow = (view.parent as? DialogWindowProvider)?.window
    val activity = LocalActivity.current as? ComponentActivity

    DisposableEffect(view, dialogWindow, activity) {
        if (dialogWindow != null) {
            // Dialogs have their own window, which is discarded along with the dialog.
            WindowCompat.getInsetsController(dialogWindow, view).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
            onDispose {}
        } else {
            val darkBars = SystemBarStyle.dark(Color.TRANSPARENT)
            activity?.enableEdgeToEdge(statusBarStyle = darkBars, navigationBarStyle = darkBars)
            onDispose { activity?.enableEdgeToEdge() }
        }
    }
}
