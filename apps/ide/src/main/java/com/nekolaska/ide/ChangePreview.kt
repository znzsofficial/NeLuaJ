package com.nekolaska.ide

import android.content.Context
import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.widget.HorizontalScrollView
import github.znzsofficial.neluaj.R

/** Preserve indentation, line numbers and +/- markers even on small displays.
 * Only the marker at the start of a line affects its style, never source text. */
internal fun Context.changePreview(diff: String): HorizontalScrollView {
    val spans = SpannableString(diff)
    var offset = 0
    for (line in diff.lineSequence()) {
        val marker = line.trimStart().dropWhile { it in '0'..'9' }.trimStart()
        val color = when {
            marker.startsWith("− ") -> R.color.error_ink
            marker.startsWith("+ ") -> R.color.primary
            else -> R.color.subtle
        }
        if (line.isNotEmpty()) spans.setSpan(ForegroundColorSpan(ideColor(color)), offset, offset + line.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        offset += line.length + 1
    }
    val code = label("", 13).apply {
        typeface = Typeface.MONOSPACE
        text = spans
        setTextIsSelectable(true)
        pad(12, 10)
    }
    return HorizontalScrollView(this).apply {
        background = shape(R.color.muted, 10)
        isFillViewport = true
        addView(code)
    }
}
