package com.nekolaska.ide

import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nekolaska.editor.LayoutEdits
import com.nekolaska.editor.LayoutEdits.Node
import com.nekolaska.ide.LayoutStructureMenu.Change
import com.nekolaska.layout.LayoutSpec.Kind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun LayoutEdits.Model.structureActions(node: Node): List<Change> = buildList {
    if (node.canContain && node.widget?.textField() != true) add(Change.ADD)
    if (node.parentIndex < 0) return@buildList
    if (nodes[node.parentIndex].widget?.textField() == true) return@buildList
    val siblings = nodes.filter { it.parentIndex == node.parentIndex }
    if (node !== siblings.first()) add(Change.UP)
    if (node !== siblings.last()) add(Change.DOWN)
    add(Change.REMOVE)
}

/** The same immutable tree is used for availability, preview and the eventual single editor edit. */
internal class LayoutStructureMenu(
    private val screen: EditorActivity,
    private val model: LayoutEdits.Model,
    private val current: () -> Boolean,
    private val review: (MaterialAlertDialogBuilder, LayoutEdits.Edit) -> Unit,
    private val commit: (LayoutEdits.Edit, Int) -> Unit
) {
    enum class Change(val label: String) {
        ADD("添加子控件"), UP("上移"), DOWN("下移"), REMOVE("移除控件")
    }

    fun show(node: Node, action: Change) {
        when (action) {
            Change.ADD -> chooseKind(node)
            Change.UP, Change.DOWN -> {
                val step = if (action == Change.UP) -1 else 1
                val siblings = model.nodes.filter { it.parentIndex == node.parentIndex }
                val other = siblings[siblings.indexOf(node) + step]
                val order = if (step < 0) listOf(node, other) else listOf(other, node)
                preview(action.label, "调整后：" + order.joinToString(" → ", transform = LayoutFields::title)) {
                    model.moveChild(node, step)
                }
            }
            Change.REMOVE -> {
                val affected = model.nodes.filter { it.start >= node.start && it.end <= node.end }
                val ids = affected.mapNotNull { it.id }
                val summary = buildString {
                    append(LayoutFields.title(node)).append("（第 ${node.line} 行）")
                    if (affected.size > 1) append("\n同时移除 ${affected.size - 1} 个子控件。")
                    if (ids.isNotEmpty()) {
                        append("\n相关 ID：").append(ids.joinToString("、", limit = 12))
                        append("\n代码中的引用不会自动更新。")
                    }
                }
                preview(action.label, summary, selected = model.nodes[node.parentIndex].start) {
                    model.removeChild(node)
                }
            }
        }
    }

    private fun chooseKind(parent: Node) {
        val kinds = Kind.values()
        val options = kinds.map { kind ->
            val title = when (kind) {
                Kind.Column -> "纵向容器"
                Kind.Row -> "横向容器"
                Kind.Box -> "叠放容器"
                Kind.Text -> "文字"
                Kind.Button -> "按钮"
                Kind.Input -> "输入框"
                Kind.CheckBox -> "复选框"
                Kind.Switch -> "开关"
                Kind.Image -> "图片"
                Kind.PhotoView -> "缩放图片"
                Kind.List -> "列表"
            }
            "$title（${kind.name}）"
        }
        MaterialAlertDialogBuilder(screen).setTitle("添加子控件")
            .setItems(options.toTypedArray()) { _, index ->
                if (!current()) return@setItems
                val kind = kinds[index]
                val fields = buildList {
                    add(Input("控件 ID（可选）"))
                    if (kind.label()) add(Input(if (kind == Kind.Input) "输入提示（可选）" else "文字（可选）",
                        preserveSpaces = true))
                }
                val summary = "添加到 ${LayoutFields.title(parent)} 末尾"
                Form(screen, options[index], "查看改动", summary, fields) { form, values ->
                    if (!current() || !screen.ready()) { form.close(); return@Form }
                    preview("添加 ${kind.name}", summary, form) {
                        model.appendChild(parent, kind, values.first(), values.getOrNull(1).orEmpty())
                    }
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun preview(title: String, detail: String, form: Form? = null, selected: Int? = null,
                        edit: () -> LayoutEdits.Edit) {
        form?.busy(true)
        screen.operation(title, failure = { error ->
            if (form == null) screen.message(title, error.summary()) else form.error(error.summary())
        }) {
            val change = try { withContext(Dispatchers.Default) { edit() } }
            finally { form?.busy(false) }
            if (!current()) { form?.close(); return@operation }
            val before = model.source.substring(change.start, change.end)
            if (before == change.text) { screen.note("控件结构没有变化"); return@operation }
            val diff = buildString {
                append(detail)
                if (before.isNotEmpty()) append("\n\n−  ").append(LayoutFields.snippet(before))
                if (change.text.isNotEmpty()) append("\n\n+  ").append(LayoutFields.snippet(change.text))
            }
            val confirmation = MaterialAlertDialogBuilder(screen).setTitle(title).setMessage(diff)
                .setNegativeButton(if (form == null) "取消" else "继续编辑", null)
                .setPositiveButton("加入预览") { _, _ ->
                    form?.close()
                    // Append and move place the caret at the new node start; removal selects its parent.
                    if (current()) commit(change, selected ?: change.caret)
                }
            review(confirmation, change)
        }
    }
}
