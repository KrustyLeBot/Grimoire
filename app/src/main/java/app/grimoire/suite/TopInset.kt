package app.grimoire.suite

import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Height of the status bar (or of the camera cutout, if taller), whether the bar is shown or hidden.
 *
 * Read from the window itself before each frame, instead of from Compose's status bar inset: that
 * one follows the show / hide animation of the bars, is 0 while a reader hides them, and must not be
 * relied on when a Fold is opened meanwhile (the activity is not recreated). Buttons placed with an
 * outdated value end up half under the status bar, which takes the taps.
 */
@Composable
fun topInset(): WindowInsets {
    val view = LocalView.current
    var top by remember(view) { mutableIntStateOf(readTop(view) ?: 0) }
    DisposableEffect(view) {
        val listener = ViewTreeObserver.OnPreDrawListener {
            readTop(view)?.let { if (it != top) top = it }
            true
        }
        view.viewTreeObserver.addOnPreDrawListener(listener)
        onDispose { view.viewTreeObserver.removeOnPreDrawListener(listener) }
    }
    return WindowInsets(top = top)
}

/** Insets of a bar at the top of the window: [topInset], and what covers the sides (cutout, navigation bar). */
@Composable
fun topBarInsets(): WindowInsets = topInset().union(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))

private fun readTop(view: View): Int? = ViewCompat.getRootWindowInsets(view)
    ?.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout())?.top
