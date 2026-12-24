package com.nekolaska.ide

import android.graphics.Typeface
import android.view.Gravity
import android.widget.TextView
import github.znzsofficial.neluaj.R

/** The caret path is hot: update only the coordinates, never walk the source or project. */
internal class EditorContextStrip(private val owner: EditorActivity) {
    val problems = owner.label("", 12, R.color.primary).oneLine().apply {
        gravity = Gravity.CENTER
        setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_editor_issues, 0, 0, 0)
        compoundDrawableTintList = textColors
        compoundDrawablePadding = owner.dp(4)
        pad(4, 0)
        tooltipText = "本文件问题"
        contentDescription = tooltipText
        surfaceRipple(IdeSize.SHEET, owner.ideColor(R.color.muted), owner.ideColor(R.color.primary))
        background = android.graphics.drawable.InsetDrawable(background, 0, owner.dp(IdeSpace.SMALL), 0, owner.dp(IdeSpace.SMALL))
        setOnClickListener { owner.execute(EditorBar.Action.ISSUES) }
    }
    val location = owner.label("", 12, R.color.subtle).oneLine().apply {
        typeface = Typeface.MONOSPACE
        gravity = Gravity.CENTER
        pad(4, 0)
        surfaceRipple()
        tooltipText = "跳转到行"
        setOnClickListener { jump() }
    }
    val api = owner.label(EditorBar.Action.API.label, 14, R.color.primary, true).oneLine().apply {
        gravity = Gravity.CENTER
        pad(4, 0)
        surfaceRipple(ink = owner.ideColor(R.color.primary))
        setOnClickListener { owner.execute(EditorBar.Action.API) }
    }

    private fun TextView.widthDp(value: String): Int {
        val pixels = paint.measureText(value) + compoundPaddingLeft + compoundPaddingRight
        return kotlin.math.ceil(pixels / resources.displayMetrics.density).toInt().coerceAtLeast(48)
    }

    val apiWidth = api.widthDp(api.text.toString())
    var issueWidth = 48
        private set
    private val minimumLocation = location.widthDp("000:00")
    var locationWidth = minimumLocation
        private set

    fun count(total: Int) {
        problems.text = when {
            total < 0 -> ""
            total > 99 -> "99+"
            else -> total.toString()
        }
        problems.contentDescription = if (total < 0) "本文件问题" else "本文件问题 $total"
        problems.tooltipText = problems.contentDescription
        issueWidth = problems.widthDp(problems.text.toString())
    }

    fun position(at: String) {
        if (location.text == at) return
        location.text = at
        locationWidth = location.widthDp(at).coerceAtLeast(minimumLocation)
        location.contentDescription = "当前位置 $at，跳转到行"
        location.tooltipText = location.contentDescription
    }

    fun jump() {
        if (!owner.ready()) return
        val version = owner.revision
        val pane = owner.pane
        Form(owner, "跳转到行", "跳转", "当前文件共 ${pane.lineCount} 行",
            listOf(Input("行号", "", number = true))) { form, fields ->
            val line = fields.first().toIntOrNull()
            when {
                !owner.current(version) -> form.close()
                line == null || line !in 1..pane.lineCount -> form.error("请输入 1 至 ${pane.lineCount} 之间的行号")
                else -> {
                    form.close()
                    pane.requestFocus()
                    pane.gotoLine(line)
                }
            }
        }
    }
}
