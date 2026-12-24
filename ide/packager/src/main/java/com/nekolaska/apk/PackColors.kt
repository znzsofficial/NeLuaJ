package com.nekolaska.apk

import android.app.Activity
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat

/** Final ARGB roles are passed by the private caller; the builder process owns no preference cache. */
internal class PackColors(private val host: Activity) {
    private val roles = host.intent.getIntArrayExtra("nelua.colors")?.takeIf { it.size == 9 }
    private fun color(index: Int, attr: Int): Int {
        roles?.let { return it[index] }
        val colors = host.obtainStyledAttributes(intArrayOf(attr))
        return try { colors.getColor(0, Color.BLACK) } finally { colors.recycle() }
    }

    val primary = color(0, android.R.attr.colorAccent)
    val onPrimary = roles?.get(1) ?: if (Color.luminance(primary) > .18f) Color.BLACK else Color.WHITE
    val base = color(2, android.R.attr.colorBackground)
    val paper = roles?.get(3) ?: ColorUtils.blendARGB(base, primary, .05f)
    val ink = color(4, android.R.attr.textColorPrimary)
    val subtle = color(5, android.R.attr.textColorSecondary)
    val muted = roles?.get(6) ?: subtle
    val line = roles?.get(7) ?: ColorUtils.blendARGB(base, ink, .22f)
    val error = color(8, android.R.attr.colorError)

    @Suppress("DEPRECATION")
    fun applyBars() {
        val dark = host.intent.getBooleanExtra("nelua.dark", Color.luminance(base) < .18f)
        host.window.statusBarColor = paper
        host.window.navigationBarColor = base
        WindowCompat.getInsetsController(host.window, host.window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
}
