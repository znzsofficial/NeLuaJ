package com.nekolaska.ide

import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nekolaska.editor.AndroidApiIndex
import com.nekolaska.editor.JavaImportPlan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun EditorActivity.importAtCaret() = insertJavaImport(null, null)

internal fun EditorActivity.importFromBrowser(api: AndroidApiIndex, selected: AndroidApiIndex.Entry) =
    insertJavaImport(api, selected)

private fun EditorActivity.insertJavaImport(browser: AndroidApiIndex?, selectedClass: AndroidApiIndex.Entry?) {
    if (!ready() || !pane.isEditable) return
    if (pane.hasComposingText()) return note("请先完成输入")
    val path = file?.path?.takeIf { it.endsWith(".lua") } ?: return note("请打开 Lua 文件")
    val id = revision
    val start = pane.selectionStart
    val end = pane.selectionEnd
    val caret = pane.caretOffset()
    val anchor = if (caret == start) end else start
    val text = pane.text.toString()
    val drafts = session.drafts
    fun unchanged() = current(id) && file?.path == path && !pane.hasComposingText() &&
        pane.selectionStart == start && pane.selectionEnd == end && pane.caretOffset() == caret &&
        drafts == session.drafts
    fun stale() = note("工程或光标已变化，请重新选择导入")

    suspend fun insert(plan: JavaImportPlan, selected: String) {
        val added = withContext(Dispatchers.IO) { plan.insertion(selected, drafts) }
        if (!unchanged()) return stale()
        if (added == null) return note("名称冲突或工程依赖已变化，请重新检查")
        postEdit(id, text) {
            if (!unchanged()) return@postEdit stale()
            if (!pane.replaceOffsets(plan.offset, plan.offset, added)) return@postEdit note("无法插入导入语句")
            fun shifted(point: Int) = if (point < plan.offset) point else point + added.length
            pane.selectOffsets(shifted(anchor), shifted(caret))
            pane.notifyIMEExternalCursorChange()
            note("已导入 $selected")
        }
    }
    operation("查找 Java 类", failure = { note(it.summary()) }) {
        val api = browser ?: apiIndex()
        val plan = withContext(Dispatchers.IO) {
            JavaImportPlan.find(api, root.path, path, text, start, end, drafts, selectedClass)
        }
        if (!unchanged()) return@operation stale()
        plan.candidates.singleOrNull()?.let { return@operation insert(plan, it) }
        MaterialAlertDialogBuilder(this@insertJavaImport)
            .setTitle("导入 ${plan.name}\n${plan.detail}")
            .setItems(plan.candidates.toTypedArray()) { _, which ->
                if (!ready() || !unchanged()) stale()
                else operation("导入 Java 类") { insert(plan, plan.candidates[which]) }
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
