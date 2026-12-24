package com.nekolaska.ide

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.View
import android.widget.TextView
import com.nekolaska.editor.LuaHighlight
import com.nekolaska.editor.LuaHighlight.Kind
import github.znzsofficial.neluaj.R

internal fun Context.guideCode(block: HelpBook.Code): TextView = label("").apply {
    typeface = Typeface.MONOSPACE
    textDirection = View.TEXT_DIRECTION_LTR
    setHorizontallyScrolling(block.language != "markdown")
    setLineSpacing(0f, 1.2f)
    text = when (block.language.lowercase()) {
        "lua", "nelua" -> highlightLua(block.source)
        else -> block.source
    }
}

/** Keep the editor's UTF-16 offsets aligned with the original example. */
private fun Context.highlightLua(source: String): CharSequence {
    val colors = EditorPalette.THEME.colors(this)
    val operator = getColor(R.color.primary_rose)
    val text = SpannableString(source)
    for (token in LuaHighlight.scan(source) { false }) {
        val color = when (token.kind) {
            Kind.KEYWORD -> {
                text.setSpan(StyleSpan(Typeface.BOLD), token.start, token.end, SPAN_EXCLUSIVE_EXCLUSIVE)
                colors.keyword
            }
            Kind.COMMENT -> colors.comment
            Kind.NUMBER -> colors.number
            Kind.FUNCTION -> colors.accent
            Kind.STRING -> colors.string
            Kind.OPERATOR -> operator
            else -> continue
        }
        text.setSpan(ForegroundColorSpan(color), token.start, token.end, SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    return text
}
