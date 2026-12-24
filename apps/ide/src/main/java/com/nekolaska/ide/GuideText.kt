package com.nekolaska.ide

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
import android.text.method.LinkMovementMethod
import android.text.style.BackgroundColorSpan
import android.text.style.ClickableSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.View
import android.widget.TextView
import github.znzsofficial.neluaj.R

internal fun Context.guideText(runs: List<HelpBook.Run>, navigate: (String) -> Unit): TextView {
    val content = SpannableStringBuilder()
    var hasLinks = false
    for (run in runs) {
        if (run.text.isEmpty()) continue
        val start = content.length
        content.append(run.text)
        fun span(style: Any) = content.setSpan(style, start, content.length, SPAN_EXCLUSIVE_EXCLUSIVE)
        if (run.code) {
            span(TypefaceSpan("monospace"))
            span(BackgroundColorSpan(ideColor(R.color.muted)))
        }
        if (run.bold) span(StyleSpan(Typeface.BOLD))
        if (run.italic) span(StyleSpan(Typeface.ITALIC))
        run.href?.let { href ->
            hasLinks = true
            span(object : ClickableSpan() {
                override fun onClick(widget: View) = navigate(href)
            })
        }
    }
    return label("", 16).apply {
        setLineSpacing(0f, 1.3f)
        if (hasLinks) {
            setLinkTextColor(ideColor(R.color.primary))
            movementMethod = LinkMovementMethod.getInstance()
        } else {
            setTextIsSelectable(true)
        }
        text = content
    }
}
