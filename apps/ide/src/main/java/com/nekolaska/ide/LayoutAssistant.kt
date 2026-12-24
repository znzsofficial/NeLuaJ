package com.nekolaska.ide

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.nekolaska.editor.LayoutEdits
import com.nekolaska.editor.LayoutEdits.Node
import com.nekolaska.editor.NeLuaLayoutPreview
import com.nekolaska.layout.LayoutSpec.Property
import github.znzsofficial.neluaj.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Advanced operations are scoped to one candidate, including the diff and the preview. */
internal class LayoutAssistant(
    private val screen: EditorActivity,
    private val model: LayoutEdits.Model,
    private val values: LayoutValues,
    private val syncUi: Boolean,
    private val locate: (Int) -> Unit,
    private val resource: (String) -> Unit,
    private val preview: (LayoutEdits.Edit) -> NeLuaLayoutPreview.Plan,
    private val apply: (LayoutEdits.Edit, Int) -> Unit
) {
    private val revision = screen.revision

    private fun current(): Boolean {
        if (screen.current(revision)) return true
        if (!screen.isFinishing && !screen.isDestroyed) screen.note("布局已修改，请重新打开布局助手")
        return false
    }

    fun show(offset: Int) {
        if (!current()) return
        val node = model.nodes.singleOrNull { it.start == offset }
            ?: return screen.note("无法确定预览控件，请从布局树选择")
        properties(node)
    }

    fun showTree(caret: Int, anchor: Int) = tree(LayoutFields.selected(model.nodes, caret, anchor))

    private fun tree(selected: Node?) {
        if (!current()) return
        val rows = model.nodes.map { node ->
            val caption = node.values["text"] ?: node.values["hint"] ?: node.values["src"]
            val type = if (syncUi || node.widget != null) LayoutFields.javaType(node) else null
            val detail = listOfNotNull(if (node.widget != null) type else type?.substringAfterLast('.'),
                caption?.take(120)?.takeIf { it.isNotEmpty() }).joinToString("\n")
            Row(LayoutFields.title(node), detail, (if (node == selected) "✓ " else "") + "L" + node.line,
                node.depth, node == selected, javaType = type)
        }
        choose("布局树（${rows.size}）", rows, selected?.index ?: 0,
            pick = { properties(model.nodes[it]) },
            hold = { locate(model.nodes[it].start) },
            searchHint = if (syncUi) "搜索 ID、Java 类型或内容" else "搜索 ID、控件或内容")
    }

    private fun properties(node: Node, field: Property? = null) {
        if (!current()) return
        val keys = node.properties.sortedBy { it.name !in node.values }
        val copies = if (syncUi || node.widget != null) LayoutFields.copies(node) else emptyList()
        val first = model.structureActions(node).map { action ->
            Row(action.label, "", "", active = action != LayoutStructureMenu.Change.REMOVE, change = action)
        }
        val offset = first.size + copies.size
        val rows = first + copies.map { Row(it.value, it.label, "复制", copy = true) } + keys.map { property ->
            val text = node.values[property.name]
            Row("${LayoutFields.name(property)}（${property.name}）",
                text?.ifEmpty { "空字符串" } ?: LayoutFields.hint(property),
                if (text == null) "添加" else "修改", active = text != null)
        }
        val position = field?.let { offset + keys.indexOf(it).coerceAtLeast(0) } ?: 0
        choose(LayoutFields.title(node), rows, position,
            pick = { edit(node, keys[it - offset]) },
            hold = { locate(node.start) }, node = node, searchHint = "搜索属性名、值或操作")
    }

    private data class Row(val title: String, val detail: String, val end: String,
                           val depth: Int = 0, val active: Boolean = false, val copy: Boolean = false,
                           val javaType: String? = null, val change: LayoutStructureMenu.Change? = null)

    private fun copy(row: Row) {
        val clipboard = screen.getSystemService(ClipboardManager::class.java)
            ?: return screen.note("无法访问剪贴板")
        clipboard.setPrimaryClip(ClipData.newPlainText(row.detail, row.title))
        if (android.os.Build.VERSION.SDK_INT < 33) screen.note("已复制${row.detail}")
    }

    private fun MaterialAlertDialogBuilder.nodeHeader(node: Node): MaterialButton {
        val c = context
        val source = MaterialButton(c, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            text = "定位 L${node.line}"
            minimumHeight = c.dp(48)
            pad(10, 4)
        }
        setCustomTitle(c.stack(horizontal = true).apply {
            setPaddingRelative(c.dp(24), c.dp(16), c.dp(14), c.dp(4))
            place(c.stack().apply {
                place(c.label(LayoutFields.displayType(node), 20))
                node.id?.let { place(c.label("#$it", 14, R.color.subtle).oneLine()) }
            }, 0, WRAP, 1f)
            place(source, WRAP)
        })
        return source
    }

    private fun MaterialButton.bindSource(dialog: AlertDialog, node: Node) {
        setOnClickListener {
            dialog.dismiss()
            if (current()) locate(node.start)
        }
    }

    private fun choose(title: String, rows: List<Row>, position: Int, pick: (Int) -> Unit,
                       hold: (Int) -> Unit, node: Node? = null, searchHint: String? = null) {
        val builder = MaterialAlertDialogBuilder(screen)
        if (node == null) builder.setTitle(title).setNegativeButton("取消", null)
        var visible: List<Int> = rows.indices.toList()
        val list = ListView(builder.context).apply {
            divider = null
            adapter = object : BaseAdapter() {
                override fun getCount() = visible.size
                override fun getItem(position: Int) = rows[visible[position]]
                override fun getItemId(position: Int) = visible[position].toLong()
                override fun getView(position: Int, recycled: View?, parent: ViewGroup): View =
                    (recycled as? Cell ?: Cell(parent.context)).apply { bind(getItem(position)) }
            }
            setSelection(position)
        }
        val source = node?.let {
            builder.setNegativeButton("布局树") { _, _ -> tree(node) }
                .setPositiveButton("完成", null)
            builder.nodeHeader(node)
        }
        val content = if (searchHint != null && rows.size > 8) builder.context.stack().apply {
            isFocusableInTouchMode = true
            val empty = context.label("没有匹配项", 14, R.color.subtle).apply {
                gravity = Gravity.CENTER
                pad(16, 20)
                visibility = View.GONE
            }
            place(context.inlineInput(searchHint).apply {
                doAfterTextChanged {
                    val query = it.toString().trim()
                    visible = rows.indices.filter { index ->
                        val row = rows[index]
                        row.title.contains(query, true) || row.detail.contains(query, true) ||
                            row.javaType?.contains(query, true) == true
                    }
                    (list.adapter as BaseAdapter).notifyDataSetChanged()
                    empty.visibility = if (visible.isEmpty()) View.VISIBLE else View.GONE
                    list.setSelection(if (query.isEmpty()) position else 0)
                }
            })
            place(empty)
            place(list, FILL, WRAP)
        } else list
        val dialog = builder.setView(content).create()
        if (node != null) source?.bindSource(dialog, node)
        list.setOnItemClickListener { _, _, i, _ ->
            val index = visible[i]
            val row = rows[index]
            if (!current()) { dialog.dismiss(); return@setOnItemClickListener }
            when {
                row.copy -> copy(row)
                row.change != null && node != null -> {
                    LayoutStructureMenu(screen, model, { dialog.isShowing && current() }, ::review) { edit, offset ->
                        dialog.dismiss()
                        this@LayoutAssistant.apply.invoke(edit, offset)
                    }.show(node, row.change)
                }
                else -> { dialog.dismiss(); pick(index) }
            }
        }
        list.setOnItemLongClickListener { _, _, i, _ ->
            dialog.dismiss()
            if (current()) hold(visible[i])
            true
        }
        dialog.show()
    }

    private class Cell(c: Context) : LinearLayout(c) {
        private val name = c.label("", 15, bold = true).oneLine()
        private val detail = c.label("", 13, R.color.subtle).apply {
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        private val end = c.label("", 12, R.color.primary, true).oneLine()
        init {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = c.dp(48)
            place(c.stack().apply { place(name); place(detail) }, 0, WRAP, 1f)
            place(end, WRAP)
        }
        fun bind(row: Row) {
            setPaddingRelative(context.dp(24 + 12 * minOf(row.depth, 8)), context.dp(8),
                context.dp(24), context.dp(8))
            name.text = (if (row.depth > 0) "└  " else "") + row.title
            name.setSingleLine(!row.copy)
            name.setTextColor(context.ideColor(if (row.active) R.color.primary else R.color.ink))
            detail.text = row.detail
            detail.visibility = if (row.detail.isEmpty()) GONE else VISIBLE
            end.text = row.end
        }
    }

    private fun edit(node: Node, field: Property) {
        val builder = MaterialAlertDialogBuilder(screen)
        val c = builder.context
        val initial = node.values[field.name]
        val box = TextInputLayout(c).apply {
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            hint = "${LayoutFields.name(field)}（${field.name}）"
        }
        val input = TextInputEditText(c).apply {
            val multiline = field.resourceType() == "string"
            if (!multiline) setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                (if (multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
            setText(initial.orEmpty())
            setSelection(length())
        }
        box.addView(input, FILL, WRAP)
        val body = c.stack().apply {
            pad(24, 8)
            place(box)
            place(c.label(LayoutFields.hint(field), 13, R.color.subtle).apply { pad(0, 6) })
        }
        val choices = LayoutFields.choices(field)
        if (choices.isNotEmpty()) body.place(c.stack(true).apply {
            for (value in choices) place(c.label(value, 14, R.color.primary, true).apply {
                gravity = Gravity.CENTER
                ripple()
                setOnClickListener {
                    if (input.isEnabled) { input.setText(value); input.setSelection(input.length()) }
                }
            }, 0, c.dp(44), 1f)
        })
        val resolution = c.label("", 13, R.color.primary).apply { visibility = View.GONE }
        body.place(resolution)
        val browse = c.label("选择资源", 14, R.color.primary, true).apply {
            gravity = Gravity.CENTER
            ripple()
        }
        val jump = c.label("定位默认值", 14, R.color.primary, true).apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
            ripple()
        }
        val hasResources = field.resourceType() != null && !model.catalog?.references().isNullOrEmpty()
        if (hasResources) body.place(c.stack(true).apply {
            place(browse, 0, c.dp(48), 1f)
            place(jump, 0, c.dp(48), 1f)
        })
        val reset = c.label("重置此属性", 14, R.color.primary, true).apply {
            gravity = Gravity.CENTER
            ripple()
        }
        if (initial != null) body.place(reset, FILL, c.dp(48))
        val source = builder.nodeHeader(node)
        val dialog = builder
            .setView(ScrollView(c).apply { addView(body) })
            .setPositiveButton("查看改动", null)
            .setNegativeButton("返回属性") { _, _ -> properties(node, field) }
            .show()
        source.bindSource(dialog, node)
        fun busy(value: Boolean) {
            dialog.setCancelable(!value)
            input.isEnabled = !value
            reset.isEnabled = !value
            browse.isEnabled = !value
            jump.isEnabled = !value
            source.isEnabled = !value
            for (id in intArrayOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE))
                dialog.getButton(id).isEnabled = !value
        }
        fun jumpTo(ref: String) {
            dialog.dismiss()
            if (current()) resource(ref)
        }
        fun refresh(value: String) {
            resolution.visibility = View.GONE
            jump.visibility = View.GONE
            if (value.length > 96) return
            val ref = if (field.resourceType() == "string") value else value.trim()
            if (ref !in model.catalog?.references().orEmpty()) return
            screen.lifecycleScope.launch {
                val help = withContext(Dispatchers.Default) { description(node, field, value) }
                if (help != null && dialog.isShowing && input.text.toString() == value && current()) {
                    resolution.text = help
                    resolution.visibility = View.VISIBLE
                    jump.visibility = View.VISIBLE
                    jump.setOnClickListener { jumpTo(ref) }
                }
            }
        }
        if (hasResources) {
            refresh(initial.orEmpty())
            input.doAfterTextChanged {
                box.error = null
                if (it != null && it.length <= 96) refresh(it.toString()) else refresh("")
            }
            browse.setOnClickListener {
                val selected = input.text.toString()
                busy(true)
                screen.lifecycleScope.launch {
                    val rows = try {
                        withContext(Dispatchers.Default) {
                            values.choices(node, field).map { ref ->
                                val detail = description(node, field, ref).orEmpty()
                                Row(ref, detail, if (ref == selected) "已选" else "", active = ref == selected)
                            }
                        }
                    } finally { busy(false) }
                    if (!dialog.isShowing || !current()) return@launch
                    if (rows.isEmpty()) {
                        screen.note("没有适用于此属性的资源")
                        return@launch
                    }
                    choose("选择资源", rows, rows.indexOfFirst { it.active }.coerceAtLeast(0),
                        pick = {
                            input.setText(rows[it].title)
                            input.setSelection(input.length())
                        },
                        hold = { jumpTo(rows[it].title) }, searchHint = "搜索资源，长按定位默认值")
                }
            }
        }
        fun preview(remove: Boolean) {
            if (!current()) { dialog.dismiss(); return }
            val value = input.text?.toString().orEmpty()
            if (!remove && value == initial) { box.error = "属性值没有变化"; return }
            box.error = null
            busy(true)
            screen.lifecycleScope.launch {
                val (change, help) = try {
                    withContext(Dispatchers.Default) {
                        if (remove) model.remove(node, field.name) to null
                        else model.edit(node, field.name, value) to description(node, field, value)
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (problem: Exception) {
                    busy(false)
                    box.error = problem.summary()
                    return@launch
                }
                if (!current()) { dialog.dismiss(); return@launch }
                busy(false)
                val previous = model.source.substring(change.start, change.end)
                val diff = buildString {
                    append("第 ").append(node.line).append(" 行的 ").append(field.name).append(" 属性\n")
                    if (previous.isNotEmpty()) append("\n−  ").append(LayoutFields.snippet(previous))
                    if (change.text.isNotEmpty()) append("\n+  ").append(LayoutFields.snippet(change.text))
                    if (remove) append("\n\n移除显式设置，使用样式或默认值。")
                    if (help != null) append("\n\n").append(help)
                }
                val confirmation = MaterialAlertDialogBuilder(screen)
                    .setTitle(if (remove) "重置属性" else "确认改动")
                    .setMessage(diff)
                    .setNegativeButton("继续编辑", null)
                    .setPositiveButton("加入预览") { _, _ ->
                        dialog.dismiss()
                        if (current()) this@LayoutAssistant.apply.invoke(change, node.start)
                    }
                review(confirmation, change)
            }
        }
        reset.setOnClickListener { preview(true) }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { preview(false) }
    }

    /** Leave the diff and form intact so dismissing the preview never commits a draft. */
    private fun review(builder: MaterialAlertDialogBuilder, change: LayoutEdits.Edit) {
        val dialog = builder.setNeutralButton("预览", null).show()
        val confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { button ->
            if (!current()) { dialog.dismiss(); return@setOnClickListener }
            screen.operation("预览改动") {
                button.isEnabled = false
                confirm.isEnabled = false
                val plan = try {
                    withContext(Dispatchers.Default) { preview(change) }
                } finally {
                    button.isEnabled = true
                    confirm.isEnabled = true
                }
                if (dialog.isShowing && current())
                    NeLuaLayoutPreview.show(screen, plan)?.let { screen.note(it) }
            }
        }
    }

    private fun description(node: Node, field: Property, value: String): String? = try {
        values.explain(node, field, value)?.take(600)
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { null }
}
