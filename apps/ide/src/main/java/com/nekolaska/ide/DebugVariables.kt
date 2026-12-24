package com.nekolaska.ide

import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import github.znzsofficial.neluaj.R

internal class DebugVariables(private val screen: EditorActivity) {
    fun addLocal(parent: LinearLayout, local: DebugLocal, modified: Boolean) {
        if (local.type == "truncated") {
            parent.place(screen.label("其余字段已省略", 12, R.color.subtle).apply { pad(6, 8) })
            return
        }
        val color = if (modified) R.color.primary else R.color.ink
        val table = local.children.isNotEmpty()
        val value = when {
            table -> "展开"
            local.type == "table" && local.value == "<cycle>" -> "循环引用"
            local.type == "table" && local.value == "<table>" -> "已达深度上限"
            else -> local.value
        }
        val row = screen.stack(true).apply {
            minimumHeight = screen.dp(48)
            pad(6, 4)
            if (modified) background = screen.shape(R.color.muted, 8)
            place(screen.label(local.displayName(), 14, color, true).apply {
                typeface = Typeface.MONOSPACE
                setPaddingRelative(0, 0, screen.dp(6), 0)
            }, 0, WRAP, 1.12f)
            place(screen.label(value, 14, color, modified).apply {
                typeface = Typeface.MONOSPACE
                if (!table) setTextIsSelectable(true)
            }, 0, WRAP, 1.5f)
            place(screen.stack().apply {
                place(screen.label(local.type, 12, R.color.subtle).apply { gravity = Gravity.END })
                if (modified) place(screen.label("已变化", 12, R.color.primary, true).apply { gravity = Gravity.END })
            }, screen.dp(66))
        }
        parent.place(row)
        if (table) {
            val preview = screen.stack().apply {
                visibility = View.GONE
                setPaddingRelative(screen.dp(14), 0, 0, 0)
            }
            parent.place(preview)
            row.surfaceRipple(IdeSize.SMALL, if (modified) screen.ideColor(R.color.muted) else 0)
            row.setOnClickListener {
                val open = preview.visibility != View.VISIBLE
                if (open && preview.childCount == 0)
                    local.children.forEach { addLocal(preview, it, false) }
                preview.visibility = if (open) View.VISIBLE else View.GONE
                (row.getChildAt(1) as TextView).text = if (open) "收起" else "展开"
            }
        }
    }
}
