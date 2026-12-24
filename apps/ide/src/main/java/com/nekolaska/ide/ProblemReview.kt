package com.nekolaska.ide

import android.graphics.Typeface
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import github.znzsofficial.neluaj.R

/** One short-lived preview inside the issue panel. Never retain a previous document's actions. */
internal class ProblemReview(private val screen: EditorActivity) : LinearLayout(screen) {
    init {
        orientation = VERTICAL
        visibility = GONE
    }

    fun dismiss() {
        visibility = GONE
        removeAllViews()
    }

    fun present(row: ProblemRows.Row, position: String, back: () -> Unit, locate: (() -> Unit)?,
                change: Pair<String, String>? = null, confirm: (() -> Unit)? = null) {
        dismiss()
        val body = screen.stack().apply {
            pad(16, 8)
            place(screen.label(position, 13, R.color.subtle))
            place(screen.label(row.detail, 14, if (row.error) R.color.error_ink else R.color.ink).apply {
                setTextIsSelectable(true)
                pad(0, 5)
            })
            if (change != null) {
                fun snippet(caption: String, code: String, changed: Boolean) {
                    place(screen.label(caption, 12, if (changed) R.color.primary else R.color.subtle, changed)
                        .apply { pad(0, 3) })
                    place(screen.label(code.ifEmpty { "（空）" }, 13).apply {
                        typeface = Typeface.MONOSPACE
                        background = screen.shape(R.color.muted, 8)
                        pad(10, 6)
                    })
                }
                snippet("原文", change.first, false)
                snippet("修改后", change.second, true)
            }
        }
        place(ScrollView(screen).apply { addView(body) }, FILL, 0, 1f)
        place(View(screen).apply { setBackgroundColor(screen.ideColor(R.color.line)) }, FILL, 1)
        place(HorizontalScrollView(screen).apply {
            addView(screen.stack(true).apply {
                pad(8, 0)
                place(screen.textAction("返回列表", back), WRAP, screen.dp(48))
                if (locate != null) place(screen.textAction("查看源码", locate), WRAP, screen.dp(48))
                if (confirm != null) place(screen.textAction("应用修复", confirm).apply {
                    typeface = Typeface.DEFAULT_BOLD
                }, WRAP, screen.dp(48))
            })
        })
        visibility = VISIBLE
    }
}
