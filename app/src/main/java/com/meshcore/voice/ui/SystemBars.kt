package com.meshcore.voice.ui

import android.app.Activity
import android.content.res.Configuration
import android.os.Build
import android.view.View
import android.view.WindowInsets
import androidx.core.view.WindowCompat

/**
 * Pads this view so its content clears the status bar, the navigation bar, display cutouts, and the
 * on-screen keyboard. Android 15 draws apps edge to edge, so without this the bottom of a screen sits
 * under the navigation bar.
 */
fun View.fitSystemBars() {
    val baseLeft = paddingLeft
    val baseTop = paddingTop
    val baseRight = paddingRight
    val baseBottom = paddingBottom
    setOnApplyWindowInsetsListener { v, insets ->
        val left: Int
        val top: Int
        val right: Int
        val bottom: Int
        if (Build.VERSION.SDK_INT >= 30) {
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            left = bars.left
            top = bars.top
            right = bars.right
            bottom = maxOf(bars.bottom, ime.bottom)
        } else {
            @Suppress("DEPRECATION")
            left = insets.systemWindowInsetLeft
            @Suppress("DEPRECATION")
            top = insets.systemWindowInsetTop
            @Suppress("DEPRECATION")
            right = insets.systemWindowInsetRight
            @Suppress("DEPRECATION")
            bottom = insets.systemWindowInsetBottom
        }
        v.setPadding(baseLeft + left, baseTop + top, baseRight + right, baseBottom + bottom)
        insets
    }
    requestApplyInsets()
}

/** Dark icons on a light screen and light icons on a dark one, for the status and navigation bars. */
fun Activity.applySystemBarAppearance() {
    val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    val controller = WindowCompat.getInsetsController(window, window.decorView)
    controller.isAppearanceLightStatusBars = !night
    controller.isAppearanceLightNavigationBars = !night
}
