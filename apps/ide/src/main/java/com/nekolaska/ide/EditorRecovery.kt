package com.nekolaska.ide

import android.view.View
import android.widget.FrameLayout
import android.widget.ScrollView
import com.nekolaska.ide.EditorBar.Action
import github.znzsofficial.neluaj.R

/** Keep only a command, never the failed plan, source text or a stale jump target. */
internal class EditorRecovery(private val screen: EditorActivity, private val panel: FrameLayout) {
    private val summary = screen.label("", 13, R.color.error_ink, true).oneLine()
    private val reason = screen.label("", 13).apply {
        visibility = View.GONE
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val details = screen.label("", 14).apply {
        pad(16, 8)
        setTextIsSelectable(true)
    }
    private val expanded = object : ScrollView(screen) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val limit = minOf(screen.dp(112), MeasureSpec.getSize(heightMeasureSpec))
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
        }
    }.apply { visibility = View.GONE; addView(details) }
    private val arrow = android.widget.ImageView(screen).apply {
        setImageResource(R.drawable.ic_chevron)
        setColorFilter(screen.ideColor(R.color.subtle))
        visibility = View.GONE
    }
    private val text = screen.stack().apply {
        pad(6, 6)
        place(screen.stack(true).apply {
            place(summary, 0, WRAP, 1f)
            place(arrow, screen.dp(18), screen.dp(18))
        })
        place(reason)
    }
    private val retry = screen.textAction("") {}
    private val undo = screen.textAction("撤销") {
        if (screen.ready()) screen.execute(Action.UNDO)
    }.apply { visibility = View.GONE }
    private var layoutChange = false

    init {
        with(screen) {
            panel.addView(stack().apply {
                setBackgroundColor(ideColor(R.color.base))
                place(stack(true).apply {
                    pad(10, 0)
                    place(text, 0, WRAP, 1f)
                    place(undo, WRAP, dp(48))
                    place(retry, WRAP, dp(48))
                    place(iconButton(R.drawable.ic_editor_close, "关闭修复提示", R.color.subtle) { clear() },
                        dp(48), dp(48))
                })
                place(expanded)
                place(View(screen).apply { setBackgroundColor(ideColor(R.color.line)) }, FILL, 1)
            })
        }
    }

    fun layoutEdited() {
        clearDetails()
        layoutChange = true
        summary.text = "已修改布局"
        summary.setTextColor(screen.ideColor(R.color.ink))
        undo.visibility = View.VISIBLE
        retry.text = "预览布局"
        retry.setOnClickListener { screen.execute(Action.PREVIEW) }
        panel.visibility = View.VISIBLE
    }

    fun offer(action: Action, line: Int, message: String) {
        val label = when (action) {
            Action.CHECK -> "重新检查"
            Action.RUN -> "重新运行"
            Action.PACK -> "重新打包"
            Action.CONFIG -> "打开设置"
            Action.PREVIEW -> "重新预览"
            Action.LAYOUT -> "布局助手"
            else -> return
        }
        layoutChange = false
        undo.visibility = View.GONE
        clearDetails()
        summary.setTextColor(screen.ideColor(R.color.error_ink))
        val prefix = "第 $line 行"
        // Old reports may still contain the former line prefix. Only strip it at the boundary.
        summary.text = if (action == Action.CONFIG) "配置错误  $prefix" else prefix
        val detail = message.trim().removePrefix("$prefix：").removePrefix("$prefix · ")
        if (detail.isNotBlank()) {
            reason.text = detail
            reason.visibility = View.VISIBLE
            arrow.visibility = View.VISIBLE
            text.tooltipText = "展开详情"
            text.setOnClickListener {
                val open = expanded.visibility != View.VISIBLE
                details.text = if (open) detail else ""
                expanded.visibility = if (open) View.VISIBLE else View.GONE
                expanded.scrollTo(0, 0)
                reason.visibility = if (open) View.GONE else View.VISIBLE
                arrow.rotation = if (open) 180f else 0f
                text.tooltipText = if (open) "收起详情" else "展开详情"
            }
        }
        retry.text = label
        retry.setOnClickListener { screen.execute(action) }
        panel.visibility = View.VISIBLE
    }

    fun edited() {
        if (layoutChange) return clear()
        if (panel.visibility != View.VISIBLE || arrow.visibility != View.VISIBLE) return
        clearDetails()
        summary.text = "已修改，等待验证"
        summary.setTextColor(screen.ideColor(R.color.subtle))
    }

    private fun clearDetails() {
        arrow.visibility = View.GONE
        arrow.rotation = 0f
        text.setOnClickListener(null)
        text.isClickable = false
        text.tooltipText = null
        reason.visibility = View.GONE
        expanded.visibility = View.GONE
        reason.text = ""
        details.text = ""
    }

    fun clear() {
        layoutChange = false
        undo.visibility = View.GONE
        panel.visibility = View.GONE
        retry.setOnClickListener(null)
        clearDetails()
        summary.setTextColor(screen.ideColor(R.color.error_ink))
    }
}
