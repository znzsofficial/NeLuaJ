package com.nekolaska.ide

import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import github.znzsofficial.neluaj.R
import java.io.File

/** The caret path is hot: update only the coordinates, never walk the source or project. */
internal class EditorContextStrip(private val owner: EditorActivity) {
    private val path = owner.label("", 12, R.color.subtle).oneLine().apply {
        typeface = Typeface.MONOSPACE
        ellipsize = TextUtils.TruncateAt.START
        gravity = Gravity.CENTER_VERTICAL
        setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_folder, 0, 0, 0)
        compoundDrawableTintList = textColors
        compoundDrawablePadding = owner.dp(8)
        pad(14, 5)
        ripple()
        setOnClickListener { owner.execute(EditorBar.Action.FILES) }
        setOnLongClickListener { owner.execute(EditorBar.Action.OUTLINE); true }
    }
    private val problems = owner.label("问题", 12, R.color.primary).oneLine().apply {
        gravity = Gravity.CENTER_VERTICAL
        setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_editor_issues, 0, 0, 0)
        compoundDrawableTintList = textColors
        compoundDrawablePadding = owner.dp(5)
        pad(12, 5)
        ripple()
        setOnClickListener { owner.execute(EditorBar.Action.ISSUES) }
    }
    private val location = owner.label("", 12, R.color.subtle).oneLine().apply {
        typeface = Typeface.MONOSPACE
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
        pad(12, 5)
        ripple()
        tooltipText = "跳转到行"
        setOnClickListener { jump() }
    }
    private val coordinates = owner.label("", 12, R.color.subtle).oneLine().apply {
        typeface = Typeface.MONOSPACE
        gravity = Gravity.CENTER
        pad(12, 5)
        minimumWidth = owner.dp(48)
        visibility = View.GONE
        ripple()
        setOnClickListener { jump() }
    }
    val breadcrumb = owner.stack(true).apply {
        setBackgroundColor(owner.ideColor(R.color.muted))
        place(path, 0, WRAP, 1f)
        place(coordinates, WRAP, FILL)
    }

    fun showCoordinates(show: Boolean) {
        coordinates.visibility = if (show) View.VISIBLE else View.GONE
    }
    val status = owner.stack(true).apply {
        setBackgroundColor(owner.ideColor(R.color.paper))
        minimumHeight = owner.dp(34)
        place(problems, WRAP)
        place(location, 0, WRAP, 1f)
    }
    private var language = ""

    fun file(file: File?) {
        val relative = file?.relativeTo(owner.root)?.invariantSeparatorsPath.orEmpty()
        path.text = (owner.root.name + "/" + relative).replace("/", "  ›  ")
        path.tooltipText = relative
        language = when (file?.extension?.lowercase()) {
            "lua" -> "NeLua"
            "json" -> "JSON"
            "md" -> "Markdown"
            else -> "文本"
        }
        problems.visibility = if (file?.extension == "lua") View.VISIBLE else View.GONE
        path.isLongClickable = file?.extension == "lua"
    }

    fun count(total: Int) {
        problems.text = if (total < 0) "问题" else "问题  $total"
    }

    fun position(at: String) {
        location.text = "$at   UTF-8   $language"
        location.contentDescription = "当前位置 $at，跳转到行"
        coordinates.text = at
        coordinates.contentDescription = location.contentDescription
    }

    private fun jump() {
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
