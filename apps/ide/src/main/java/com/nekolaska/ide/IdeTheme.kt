package com.nekolaska.ide

import android.content.Context
import android.util.TypedValue
import androidx.appcompat.R as AppCompatR
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import com.nekolaska.editor.NeLuaRun
import com.google.android.material.R as MaterialR
import com.google.android.material.color.DynamicColors
import com.nekolaska.ideprobe.SourcePane
import github.znzsofficial.neluaj.R

/** Resolve the active Activity or dialog theme. Never cache an Activity or a resolved day/night color. */
internal fun Context.ideColor(resource: Int): Int {
    val attr = when (resource) {
        R.color.primary -> AppCompatR.attr.colorPrimary
        R.color.on_primary -> MaterialR.attr.colorOnPrimary
        R.color.base -> MaterialR.attr.colorSurfaceContainerLow
        R.color.paper -> MaterialR.attr.colorSurface
        R.color.ink -> MaterialR.attr.colorOnSurface
        R.color.subtle -> MaterialR.attr.colorOnSurfaceVariant
        R.color.muted -> MaterialR.attr.colorSurfaceContainer
        R.color.line -> MaterialR.attr.colorOutlineVariant
        R.color.error_ink -> AppCompatR.attr.colorError
        else -> return getColor(resource)
    }
    val value = TypedValue()
    if (theme.resolveAttribute(attr, value, true)) {
        if (value.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT) return value.data
        if (value.resourceId != 0) return getColor(value.resourceId)
    }
    return getColor(resource)
}

internal object IdeTheme {
    private const val KEY = "palette"
    private const val CODE = "code_palette"
    private const val MODE = "display_mode"

    internal enum class Mode(val label: String, val night: Int) {
        LIGHT("浅色", AppCompatDelegate.MODE_NIGHT_NO),
        DARK("深色", AppCompatDelegate.MODE_NIGHT_YES),
        SYSTEM("系统", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
    }

    internal enum class Palette(val key: String, val label: String, val swatch: Int, val style: Int) {
        SYSTEM("system", "系统动态色", 0, 0),
        BLUE("blue", "湖蓝", R.color.primary, R.style.Theme_NeLua_Native),
        VIOLET("violet", "紫罗兰", R.color.primary_violet, R.style.Theme_NeLua_Native_Violet),
        TEAL("teal", "青碧", R.color.primary_teal, R.style.Theme_NeLua_Native_Teal),
        AMBER("amber", "琥珀", R.color.primary_amber, R.style.Theme_NeLua_Native_Amber),
        ROSE("rose", "玫瑰红", R.color.primary_rose, R.style.Theme_NeLua_Native_Rose)
    }

    internal fun resolve(key: String?, dynamic: Boolean): Palette {
        val preference = Palette.entries.firstOrNull { it.key == key } ?: Palette.SYSTEM
        return if (preference == Palette.SYSTEM && !dynamic) Palette.BLUE else preference
    }

    private fun preferences(context: Context) = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)

    fun current(context: Context) = resolve(preferences(context).getString(KEY, null),
        DynamicColors.isDynamicColorAvailable())

    fun palettes() = Palette.entries.filter { it != Palette.SYSTEM || DynamicColors.isDynamicColorAvailable() }

    fun swatch(context: Context, choice: Palette): Int = if (choice == Palette.SYSTEM)
        DynamicColors.wrapContextIfAvailable(context).ideColor(R.color.primary) else context.getColor(choice.swatch)

    fun mode(context: Context): Mode {
        val key = preferences(context).getString(MODE, null)
        return Mode.entries.firstOrNull { it.name == key } ?: Mode.SYSTEM
    }

    fun setMode(activity: AppCompatActivity, mode: Mode) {
        if (mode(activity) == mode || activity.isFinishing || activity.isDestroyed) return
        preferences(activity).edit().putString(MODE, mode.name).apply()
        activity.recreate()
    }

    fun setPalette(activity: AppCompatActivity, palette: Palette) {
        if (current(activity) == palette || activity.isFinishing || activity.isDestroyed) return
        preferences(activity).edit().putString(KEY, palette.key).apply()
        activity.recreate()
    }

    // The packer lives in another process. Send resolved colors for this launch
    // rather than relying on a second SharedPreferences cache.
    fun packAppearance(context: Context): NeLuaRun.PackAppearance {
        val roles = intArrayOf(R.color.primary, R.color.on_primary, R.color.base, R.color.paper,
            R.color.ink, R.color.subtle, R.color.muted, R.color.line, R.color.error_ink)
        val dark = context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        return NeLuaRun.PackAppearance(roles.map(context::ideColor).toIntArray(), dark)
    }

    fun apply(activity: AppCompatActivity): Palette {
        activity.delegate.localNightMode = mode(activity).night
        val palette = current(activity)
        if (palette == Palette.SYSTEM) DynamicColors.applyToActivityIfAvailable(activity)
        else activity.setTheme(palette.style)
        return palette
    }

    private fun editor(context: Context) = EditorPalette.resolve(preferences(context).getString(CODE, null))
    fun editorLabel(context: Context) = editor(context).label
    fun editorColors(context: Context) = editor(context).colors(context)
    fun editorAccent(context: Context) = editor(context).colors(context).accent
    fun applyEditor(context: Context, pane: SourcePane) = editor(context).colors(context).applyTo(pane)

    fun chooseEditor(activity: AppCompatActivity) = choose(activity, editorOnly = true)
    fun choose(activity: AppCompatActivity) = choose(activity, editorOnly = false)

    private fun choose(activity: AppCompatActivity, editorOnly: Boolean) {
        val before = current(activity)
        val code = editor(activity)
        ThemePicker(activity, before, code, editorOnly).show { palette, next, reset ->
            if (activity.isFinishing || activity.isDestroyed) return@show
            val changed = palette != before
            fun commit() {
                val edit = preferences(activity).edit()
                if (!editorOnly && reset) edit.remove(KEY)
                else if (changed) edit.putString(KEY, palette.key)
                if (next == EditorPalette.THEME) edit.remove(CODE) else edit.putString(CODE, next.key)
                edit.apply()
                if (changed || activity is ProjectsActivity) activity.recreate()
                else if (activity is EditorActivity && code != next) applyEditor(activity, activity.pane)
            }
            if (activity is EditorActivity) {
                if (!activity.ready()) return@show
                if (changed) {
                    val revision = activity.revision
                    activity.operation("切换主题") {
                        activity.session.checkpoint(activity.buffer()).await()
                        if (activity.current(revision)) commit()
                    }
                    return@show
                }
            }
            if (changed || code != next || reset) commit()
        }
    }
}
