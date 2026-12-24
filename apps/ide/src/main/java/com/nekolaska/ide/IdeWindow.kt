package com.nekolaska.ide

import android.content.Context
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import github.znzsofficial.neluaj.R

internal enum class WindowTier { COMPACT, MEDIUM, EXPANDED }

internal fun Context.windowTier(): WindowTier = when {
    resources.configuration.screenWidthDp >= 840 -> WindowTier.EXPANDED
    resources.configuration.screenWidthDp >= 600 -> WindowTier.MEDIUM
    else -> WindowTier.COMPACT
}

internal fun AppCompatActivity.fitContent(view: View) = window.fitContent(view)

/** Limit the entire coordinator to the usable viewport, before Material measures its sheet. */
internal fun BottomSheetDialog.fitKeyboard() {
    val host = requireNotNull(window)
    host.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
        WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
    host.fitContent(requireNotNull(host.findViewById<View>(android.R.id.content)))
}

/** One owner per window. Keep the original content padding across IME and rotation changes. */
internal fun Window.fitContent(view: View) {
    WindowCompat.enableEdgeToEdge(this)
    val light = view.resources.getBoolean(R.bool.light_system_bars)
    WindowCompat.getInsetsController(this, decorView).apply {
        isAppearanceLightStatusBars = light
        isAppearanceLightNavigationBars = light
    }
    val left = view.paddingLeft
    val top = view.paddingTop
    val right = view.paddingRight
    val bottom = view.paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(view) { root, insets ->
        val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
            WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
        root.setPadding(left + edges.left, top + edges.top, right + edges.right, bottom + edges.bottom)
        WindowInsetsCompat.CONSUMED
    }
}
