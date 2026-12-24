package com.nekolaska.ide

import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nekolaska.io.EditorDocumentTree
import com.nekolaska.io.EditorFileOperation.Source
import java.io.File

/** Edit the named disk file, never the active editor buffer. The session owns all version checks. */
internal class DocumentFileMenu(
    private val screen: EditorActivity,
    private val changed: (source: File, destination: File?, removeSource: Boolean) -> Unit
) {
    private val session get() = screen.session

    fun show(file: File) {
        if (!screen.ready()) return
        screen.operation("文件操作") {
            val source = session.prepareFile(file).await()
            val choices = if (source.canMove) FileAction.values().toList() else listOf(FileAction.COPY)
            MaterialAlertDialogBuilder(screen).setTitle(source.relative)
                .setItems(choices.map { it.label }.toTypedArray()) { _, index ->
                    if (!screen.ready()) return@setItems
                    val action = choices[index]
                    if (action == FileAction.DELETE) confirmDelete(source) else prompt(source, action)
                }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
    }

    private fun confirmDelete(source: Source) {
        MaterialAlertDialogBuilder(screen).setTitle("移除文件？")
            .setMessage("${source.relative}\n\n可在文件树的「找回与撤销」中找回。代码引用不会自动更新。")
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("移除") { _, _ ->
                if (!screen.ready()) return@setPositiveButton
                screen.operation("移除文件") {
                    session.deleteFile(source).await()
                    changed(source.file, null, true)
                    screen.note("已移除 ${source.file.name}")
                }
            }.show()
    }

    private fun prompt(source: Source, action: FileAction) {
        val folder = source.relative.substringBeforeLast('/', "")
        val name = source.file.name
        val inputs = buildList {
            if (action != FileAction.RENAME) add(Input("目标目录（留空使用工程根目录）", folder))
            if (action != FileAction.MOVE)
                add(Input("文件名", if (action == FileAction.COPY) copyName(source.file) else name))
        }
        val hint = buildString {
            append("源文件：").append(source.relative)
            if (action != FileAction.RENAME) append("\n填写已有目录的工程相对路径，例如 lib/ui。")
            append("\n不会覆盖已有文件。")
            if (action != FileAction.COPY) append("代码引用不会自动更新。")
        }
        Form(screen, action.label, action.label, hint, inputs) { form, values ->
            if (!screen.ready()) { form.close(); return@Form }
            form.busy(true)
            screen.operation(action.label, failure = { form.error(it.summary()) }) {
                val path = destination(source.relative,
                    if (action == FileAction.RENAME) folder else values.first(),
                    if (action == FileAction.MOVE) name else values.last())
                val target = screen.root.resolve(path)
                val copy = action == FileAction.COPY
                if (copy) session.copyFile(source, target).await()
                else session.moveFile(source, target).await()
                form.close()
                changed(source.file, target, !copy)
                screen.note("已${action.label} $path")
            }
        }
    }

    private enum class FileAction(val label: String) {
        COPY("复制文件"), RENAME("重命名"), MOVE("移动文件"), DELETE("移除文件")
    }

    companion object {
        fun copyName(file: File) = file.nameWithoutExtension + "_copy." + file.extension.ifEmpty { "txt" }

        fun destination(source: String, folder: String, name: String): String {
            require(EditorDocumentTree.allowed(name, directory = false)) { "请输入有效的单个文件名和支持的扩展名" }
            val path = if (folder.isEmpty()) name else "$folder/$name"
            require(EditorDocumentTree.allowedPath(path)) { "请使用工程内的相对路径，目录之间用 / 分隔" }
            require(path != source) { "目标与原文件相同，请修改名称或目录" }
            return path
        }
    }
}
