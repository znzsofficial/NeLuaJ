package com.nekolaska.ide

import android.widget.ScrollView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import github.znzsofficial.neluaj.R

/** Shared transaction UI. The session rechecks overlays, disk and draft pins before applying. */
internal class ProjectEditPreview(private val screen: EditorActivity) {
    fun show(plan: ProjectReplacement.Preview, current: () -> Boolean) {
        val term = plan.request.term
        val replacement = plan.request.replacement
        val body = screen.stack().apply { pad(20, 8) }
        val target = if (replacement.isEmpty()) "删除匹配内容" else "「$replacement」"
        body.place(screen.label("「$term」 → $target"))
        val allFit = plan.groups.keys.count { it !in plan.opened } <= plan.available
        val hint = if (plan.atomic) "定义与引用将一起写入草稿，磁盘文件保持原样。"
            else "仅修改草稿，可再打开 ${plan.available} 个文件。"
        body.place(screen.label(hint, 13, R.color.subtle))
        val boxes = plan.groups.mapValues { (file, hits) ->
            val path = file.relativeTo(screen.root).invariantSeparatorsPath
            val box = MaterialCheckBox(screen).apply {
                text = path
                minHeight = screen.dp(48)
                isChecked = plan.atomic || allFit || file in plan.opened
                isEnabled = !plan.atomic && (file in plan.opened || plan.available > 0)
            }
            body.place(screen.stack(true).apply {
                val heading = if (plan.atomic) screen.label(path, 14, bold = true).apply { pad(0, 10) } else box
                place(heading, 0, WRAP, 1f)
                val count = "${hits.size} 处" + if (file in plan.opened) "（已打开）" else ""
                place(screen.label(count, 13, R.color.subtle), WRAP)
            })
            body.place(screen.changePreview(hits.joinToString("\n\n") { it.diff(replacement) }))
            box
        }
        val dialog = MaterialAlertDialogBuilder(screen).setTitle(if (plan.atomic) "重命名预览" else "工程替换预览")
            .setView(ScrollView(screen).apply { addView(body, FILL, WRAP) })
            .setNegativeButton("取消", null).setPositiveButton("应用到草稿", null).show()
        val button = dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
        fun selection() = boxes.filterValues { it.isChecked }.keys.toSet()
        fun update() {
            val files = selection()
            val fits = files.count { it !in plan.opened } <= plan.available
            button.isEnabled = files.isNotEmpty() && fits
            button.text = when {
                fits -> "应用到草稿（${files.sumOf { plan.groups.getValue(it).size }} 处）"
                plan.atomic -> "标签不足"
                else -> "请减少选择"
            }
        }
        boxes.values.forEach { it.setOnCheckedChangeListener { _, _ -> update() } }
        update()
        button.setOnClickListener {
            dialog.dismiss()
            if (!current()) screen.note("内容已变化，请重新预览")
            else applyProject(plan, selection())
        }
    }

    private fun applyProject(plan: ProjectReplacement.Preview, files: Set<java.io.File>) {
        screen.operation("工程替换") {
            screen.installReplacement(screen.session.replace(screen.buffer(), plan, files).await(), files)
            val id = screen.revision
            Snackbar.make(screen.pane, "已更新 ${files.size} 份草稿，未写入磁盘", Snackbar.LENGTH_LONG)
                .setAnchorView(screen.messageAnchor)
                .setAction("整体撤销") {
                    if (screen.ready() && screen.current(id)) undo(id, files)
                    else screen.note("内容已变化，请从工程替换中检查撤销")
                }.show()
        }
    }

    private fun undo(id: Long, files: Set<java.io.File>) {
        if (!screen.current(id) || screen.pane.hasComposingText()) return screen.note("请先完成当前输入")
        screen.operation("撤销工程替换") {
            screen.installReplacement(screen.session.undoReplacement(screen.buffer()).await(), files)
            screen.note("已撤销工程替换")
        }
    }

    fun undoProject() {
        val id = screen.revision
        screen.operation("撤销工程替换") {
            val files = screen.session.replacementFiles().await()
            if (!screen.current(id)) return@operation
            if (files.isEmpty()) screen.note("没有可撤销的工程替换")
            else MaterialAlertDialogBuilder(screen).setTitle("撤销上次工程替换？")
                .setMessage(files.joinToString("\n") { it.relativeTo(screen.root).invariantSeparatorsPath })
                .setPositiveButton("整体撤销") { _, _ ->
                    undo(id, files.toSet())
                }.setNegativeButton("取消", null).show()
        }
    }
}
