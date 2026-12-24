package com.nekolaska.ide

import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.nekolaska.ide.JsonTree.Node
import com.nekolaska.ide.JsonTree.Type
import github.znzsofficial.neluaj.R
import kotlinx.coroutines.*

/** Both commands apply exactly one change to the verified buffer, leaving save to the user. */
internal fun EditorActivity.applyJsonDraft(original: String, next: String): Boolean {
    if (next == original) return true
    val start = original.commonPrefixWith(next).length
    val tail = original.commonSuffixWith(next).length.coerceAtMost(minOf(next.length, original.length) - start)
    val ok = pane.replaceOffsets(start, original.length - tail, next.substring(start, next.length - tail))
    if (ok) {
        pane.selectOffsets(start, start)
        pane.notifyIMEExternalCursorChange()
    } else note("无法应用修改，源码未变更")
    return ok
}

internal fun EditorActivity.openJsonTree() {
    if (!ready() || pane.hasComposingText() || pane.text.isInBatchEdit) return note("请先完成当前输入")
    val target = file ?: return
    if (!target.extension.equals("json", true)) return note("请先打开 JSON 文件")
    val id = revision
    val original = pane.text.toString()
    operation("打开 JSON 树") {
        val tree = withContext(Dispatchers.Default) { JsonTree.parse(original) }
        postEdit(id, original) {
            JsonTreeWindow(this, tree) { next ->
                when {
                    !ready() || !current(id) || file != target || pane.text.toString() != original -> {
                        note("源码已变化，请重新打开 JSON 树")
                        false
                    }
                    !pane.isEditable || pane.hasComposingText() || pane.text.isInBatchEdit -> {
                        note("请先完成当前输入")
                        false
                    }
                    else -> applyJsonDraft(original, next)
                }
            }.show()
        }
    }
}

/** A tentative tree, independent of the live editor until Apply. */
private class JsonTreeWindow(
    private val screen: EditorActivity, initial: JsonTree, private val commit: (String) -> Boolean
) {
    private val original = initial.source
    private var tree = initial
    private var current = initial.root
    private var rows = emptyList<Node>()
    private var searching: Job? = null
    private val search = screen.inlineInput("搜索键名或值")
    private val path = screen.label("", 13, R.color.primary, true).oneLine()
    private val up = screen.iconButton(R.drawable.ic_back, "上一级") { go(current.parent ?: current) }
    private val add = screen.textAction("添加") { edit(current, true) }
    private val list = ListView(screen)
    private val adapter = Rows()
    private lateinit var dialog: AlertDialog

    fun show() = with(screen) {
        list.adapter = adapter
        list.divider = null
        list.setOnItemClickListener { _, _, position, _ ->
            val node = rows[position]
            if (node.type.container) go(node) else edit(node)
        }
        val body = stack().apply {
            pad(14, 4)
            place(search)
            place(stack(true).apply {
                place(up, dp(48), dp(48))
                place(path, 0, WRAP, 1f)
                place(textAction("编辑") { edit(current) }, WRAP)
                place(add, WRAP)
            })
            place(list, FILL, minOf(resources.displayMetrics.heightPixels / 2, dp(460)))
        }
        dialog = MaterialAlertDialogBuilder(screen).setTitle("JSON 树").setView(body)
            .setPositiveButton("应用", null).setNegativeButton("关闭", null).create()
        dialog.setOnDismissListener { searching?.cancel() }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (commit(tree.source)) dialog.dismiss()
        }
        dialog.setCancelable(false)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { close() }
        dialog.setOnKeyListener { _, code, event ->
            if (code != android.view.KeyEvent.KEYCODE_BACK) false else {
                if (event.action == android.view.KeyEvent.ACTION_UP) when {
                    search.length() > 0 -> search.text?.clear()
                    current.parent != null -> go(requireNotNull(current.parent))
                    else -> close()
                }
                true
            }
        }
        search.doAfterTextChanged { refresh() }
        refresh()
    }

    private fun close() {
        if (tree.source == original) dialog.dismiss()
        else MaterialAlertDialogBuilder(screen).setTitle("放弃未应用的修改？")
            .setPositiveButton("放弃") { _, _ -> dialog.dismiss() }.setNegativeButton("继续编辑", null).show()
    }

    private fun go(node: Node) {
        current = node
        if (search.length() > 0) search.text?.clear() else refresh()
    }

    private fun trail(node: Node) = generateSequence(node) { it.parent }.map { it.label.take(60) }
        .toList().asReversed().joinToString(" › ")

    private fun refresh() {
        searching?.cancel()
        val query = search.text.toString()
        up.isEnabled = current.parent != null
        add.isEnabled = current.type.container
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = tree.source != original
        path.ellipsize = android.text.TextUtils.TruncateAt.START
        path.text = if (query.isEmpty()) trail(current) else "正在查找"
        rows = when {
            query.isNotEmpty() -> emptyList()
            current.type.container -> current.children
            else -> listOf(current)
        }
        if (query.isEmpty() && rows.isEmpty()) path.append("（空）")
        adapter.notifyDataSetChanged()
        list.setSelection(0)
        if (query.isEmpty()) return
        val snapshot = tree
        searching = screen.lifecycleScope.launch {
            delay(120)
            rows = withContext(Dispatchers.Default) { snapshot.search(query) }
            path.text = "找到 ${rows.size} 项"
            adapter.notifyDataSetChanged()
        }
    }

    private inner class Rows : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = rows[position].start.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View = with(screen) {
            val node = getItem(position)
            val row = recycled as? android.widget.LinearLayout ?: stack().apply {
                pad(10, 8)
                minimumHeight = dp(56)
                place(label("", bold = true).oneLine())
                place(label("", 13, R.color.subtle).oneLine())
            }
            (row.getChildAt(0) as TextView).text = if (search.length() > 0) trail(node) else node.label
            val summary = if (node.type.container) "${node.children.size} 项  ›"
                else tree.raw(node).take(160)
            (row.getChildAt(1) as TextView).text = "${node.type.title}    $summary"
            row
        }
    }

    private fun edit(node: Node, adding: Boolean = false) = with(screen) {
        val snapshot = tree
        val parent = if (adding) node else node.parent
        val body = stack().apply { pad(18, 6) }
        fun field(title: String, initial: String): TextInputEditText {
            val box = TextInputLayout(screen).apply {
                hint = title
                boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            }
            val input = TextInputEditText(screen).apply {
                maxLines = 7
                setText(initial)
            }
            box.addView(input, FILL, WRAP)
            body.place(box)
            return input
        }
        val key = if (parent?.type == Type.OBJECT) field("键名", if (adding) "" else node.key.orEmpty()) else null
        var type = if (adding) Type.STRING else node.type
        val drafts = mutableMapOf<Type, String>()
        lateinit var value: TextInputEditText
        body.place(filterStrip(Type.values().toList(), type, { it.title }) { next ->
            drafts[type] = value.text.toString()
            type = next
            value.setText(drafts[type] ?: type.initial)
        })
        value = field("值（字符串无需引号）", if (adding) type.initial else snapshot.input(node))
        val issue = label("", 13, R.color.error_ink)
        body.place(issue)
        val panel = MaterialAlertDialogBuilder(screen).setTitle(if (adding) "添加节点" else "编辑节点")
            .setView(ScrollView(screen).apply { addView(body) })
            .setPositiveButton("确定", null).setNegativeButton("取消", null)
        if (!adding && parent != null) panel.setNeutralButton("删除", null)
        val editor = panel.show()
        val submit = editor.getButton(AlertDialog.BUTTON_POSITIVE)
        val remove = editor.getButton(AlertDialog.BUTTON_NEUTRAL)
        fun update(delete: Boolean) {
            val name = key?.text?.toString()
            val text = value.text.toString()
            val chosen = type
            val route = generateSequence(parent) { it.parent }.filter { it.parent != null }
                .map { it.index }.toList().asReversed()
            submit.isEnabled = false
            remove.isEnabled = false
            val job = lifecycleScope.launch {
                try {
                    val changed = withContext(Dispatchers.Default) {
                        when {
                            delete -> snapshot.remove(node)
                            adding -> snapshot.add(node, name, chosen, text)
                            else -> snapshot.edit(node, name, chosen, text)
                        }
                    }
                    if (!editor.isShowing || !dialog.isShowing || tree !== snapshot) return@launch
                    tree = changed
                    go(route.fold(changed.root) { at, index -> at.children[index] })
                    editor.dismiss()
                } catch (cancel: CancellationException) { throw cancel }
                catch (error: Exception) { issue.text = error.summary() }
                finally { submit.isEnabled = true; remove.isEnabled = true }
            }
            editor.setOnDismissListener { job.cancel() }
        }
        submit.setOnClickListener { update(false) }
        remove.setOnClickListener {
            MaterialAlertDialogBuilder(screen).setTitle("删除节点和全部子项？")
                .setPositiveButton("删除") { _, _ -> update(true) }.setNegativeButton("取消", null).show()
        }
    }
}
