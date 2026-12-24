package com.nekolaska.ide

import android.content.Context
import com.nekolaska.ideprobe.SourcePane
import github.znzsofficial.neluaj.R

/** The preview and Sora consume the same resolved roles, never a cached Activity theme. */
internal data class EditorColors(
    val paper: Int, val ink: Int, val accent: Int, val keyword: Int,
    val string: Int, val comment: Int, val number: Int
) {
    fun applyTo(pane: SourcePane) {
        pane.applyWorkbenchColors(paper, ink, comment, accent, accent)
        pane.applyReferenceColor(accent)
        pane.applyNameColors(accent, ink, number)
        pane.applyLuaColors(keyword, string, comment, number, accent, ink)
    }
}

internal enum class EditorPalette(val key: String, val label: String) {
    THEME("theme", "跟随界面"),
    PINE("pine", "松林"),
    AMBER("amber", "琥珀"),
    CONTRAST("contrast", "高对比");

    fun colors(context: Context): EditorColors = with(context) {
        when (this@EditorPalette) {
            THEME -> EditorColors(ideColor(R.color.paper), ideColor(R.color.ink), ideColor(R.color.primary),
                getColor(R.color.code_keyword), getColor(R.color.code_string), getColor(R.color.code_comment),
                getColor(R.color.code_number))
            PINE -> EditorColors(getColor(R.color.pine_paper), getColor(R.color.pine_ink),
                getColor(R.color.primary_teal), getColor(R.color.primary_violet), getColor(R.color.code_string),
                getColor(R.color.pine_comment), getColor(R.color.primary_rose))
            AMBER -> EditorColors(getColor(R.color.amber_paper), getColor(R.color.amber_ink),
                getColor(R.color.code_string), getColor(R.color.primary_rose), getColor(R.color.primary_teal),
                getColor(R.color.amber_comment), getColor(R.color.code_number))
            CONTRAST -> EditorColors(getColor(R.color.contrast_paper), getColor(R.color.contrast_ink),
                getColor(R.color.contrast_accent), getColor(R.color.contrast_keyword), getColor(R.color.contrast_string),
                getColor(R.color.contrast_comment), getColor(R.color.contrast_number))
        }
    }

    companion object {
        fun resolve(key: String?) = entries.firstOrNull { it.key == key } ?: THEME
    }
}
