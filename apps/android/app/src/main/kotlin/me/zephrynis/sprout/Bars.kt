package me.zephrynis.sprout

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager.LayoutParams

/** Lets the window reach to the display's edges, behind the system's bars, as it does by itself from Android 15 on. */
@Suppress("DEPRECATION") // These are for the versions before.
fun Activity.reachBehindBars() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        window.attributes.layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        window.setDecorFitsSystemWindows(false)
    } else {
        window.decorView.systemUiVisibility = BEHIND_BARS
    }
}

/** Has the system draw its icons dark for a light page, or light for a dark one. */
@Suppress("DEPRECATION") // The flags are for versions before 11.
fun Activity.matchBars(isLight: Boolean) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val both = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (isLight) both else 0, both)
    } else {
        val both = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        window.decorView.systemUiVisibility = if (isLight) BEHIND_BARS or both else BEHIND_BARS
    }
}

/** Pads a view so that neither bars, nor the camera, nor the keyboard cover what is in it. */
@Suppress("DEPRECATION") // As above. There, these count the keyboard too.
fun View.stayClearOfBars() = setOnApplyWindowInsetsListener { view, insets ->
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val covered = insets.getInsets(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime(),
        )
        view.setPadding(covered.left, covered.top, covered.right, covered.bottom)
        WindowInsets.CONSUMED
    } else {
        view.setPadding(
            insets.systemWindowInsetLeft,
            insets.systemWindowInsetTop,
            insets.systemWindowInsetRight,
            insets.systemWindowInsetBottom,
        )
        insets.consumeSystemWindowInsets()
    }
}

@Suppress("DEPRECATION")
private const val BEHIND_BARS = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
