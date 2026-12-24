package com.nekolaska.ide

import android.widget.ScrollView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun EditorActivity.showLocalHistory() {
    if (!ready()) return
    val original = buffer()
    val target = original.document.file
    val id = revision
    fun valid() = current(id) && file == target
    fun dialog() = MaterialAlertDialogBuilder(this)
    fun preview(version: LocalHistory.Version, title: String) {
        if (!ready() || !valid()) return
        operation("对比历史版本") {
            val old = session.localText(target, version).await()
            val diff = withContext(Dispatchers.Default) { HistoryDiff.preview(original.text, old) }
            if (!valid()) return@operation
            val body = stack().apply {
                pad(20, 8)
                place(label("仅替换当前编辑内容，可撤销。手动保存后才会写入文件。", 13))
                place(changePreview(diff))
            }
            val panel = dialog().setTitle(title).setView(ScrollView(this).apply { addView(body) })
                .setNegativeButton("返回列表") { _, _ -> if (valid()) showLocalHistory() }
            if (old != original.text) panel.setPositiveButton("恢复到编辑器") { _, _ ->
                if (!ready() || !valid()) return@setPositiveButton
                operation("恢复历史版本") {
                    val checked = session.localText(target, version).await()
                    check(valid() && checked == old) { "内容已变化，请重新对比" }
                    postEdit(id, original.text) {
                        if (pane.replaceOffsets(0, original.text.length, old))
                            note("已恢复到编辑器，尚未保存")
                        else note("无法替换当前编辑内容")
                    }
                }
            }
            panel.show()
        }
    }
    operation("本地历史") {
        val versions = session.localVersions(target).await()
        if (!valid()) return@operation
        if (versions.isEmpty()) {
            message("暂无本地历史", "保存修改后，IDE 在本机保留保存前的旧内容。每份最多 256 KiB，每文件最近 " +
                "${LocalHistory.PER_FILE} 份，每工程最多 ${LocalHistory.PER_PROJECT} 份。移动、移除文件会清理原路径记录。")
            return@operation
        }
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        val labels = versions.map { format.format(Date(it.time)) + " 保存前" }.toTypedArray()
        dialog().setTitle("${target.name} 的本地历史")
            .setItems(labels) { _, index -> preview(versions[index], labels[index]) }
            .setNeutralButton("清空本文件历史") { _, _ ->
                if (!ready() || !valid()) return@setNeutralButton
                dialog().setTitle("清空本文件历史？")
                    .setMessage("删除 ${target.name} 的 ${versions.size} 份本地历史，无法撤销。当前文件和草稿会保留。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("清空") { _, _ ->
                        if (ready() && valid()) operation("清空本地历史") {
                            session.clearVersions(target, versions).await()
                            note("已清空本文件历史")
                        }
                    }.show()
            }
            .setNegativeButton("关闭", null).show()
    }
}
