package com.nekolaska.ide

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import com.nekolaska.io.EditorFileOperation.Preview
import com.nekolaska.io.TreeAction
import com.nekolaska.io.TreeItem
import github.znzsofficial.neluaj.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** A temporary destination view inside the drawer. The source list stays mounted behind it. */
internal class DocumentBatch(
    private val screen: EditorActivity,
    private val items: List<TreeItem>,
    private val action: TreeAction,
    private val cancel: () -> Unit,
    private val submit: (Preview) -> Unit
) {
    private val remove = action == TreeAction.REMOVE
    private var plan: Preview? = null
    private var loading: Job? = null
    private val path = screen.label("", 14, R.color.primary, true).apply {
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.START
        pad(14, 8)
    }
    private val rows = Rows()
    private val list = ListView(screen).apply {
        adapter = rows
        divider = null
        setOnItemClickListener { _, _, position, _ ->
            rows.entries.getOrNull(position)?.folder?.let { load(it) }
        }
    }
    private val summary = screen.label("", 13, R.color.subtle).apply {
        pad(14, 6)
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val confirm = screen.primary(action.label, R.drawable.ic_check) { plan?.let(submit) }.apply {
        minimumHeight = screen.dp(48)
        if (remove) backgroundTintList = android.content.res.ColorStateList.valueOf(screen.ideColor(R.color.error_ink))
    }
    val view = with(screen) {
        stack().apply {
            setBackgroundColor(ideColor(R.color.paper))
            place(stack(true).apply {
                place(iconButton(R.drawable.ic_back, "返回多选", click = cancel), dp(48), dp(48))
                place(label("${action.label} ${items.size} 项", 17, bold = true).oneLine(), 0, WRAP, 1f)
            })
            if (!remove) place(path)
            place(list, FILL, 0, 1f)
            place(summary)
            place(label(when (action) {
                TreeAction.MOVE -> "保留文件名，代码引用不会自动更新。"
                TreeAction.COPY -> "保留文件名，已有文件不会被覆盖。"
                TreeAction.REMOVE -> "可在「找回与撤销」中恢复。代码引用不会自动更新。"
            }, 13, R.color.subtle).apply { pad(14, 4) })
            place(stack(true).apply {
                pad(10, 8)
                place(textAction("取消", cancel), dp(66), dp(48))
                place(confirm, 0, WRAP, 1f)
            })
        }
    }

    fun close() { loading?.cancel() }

    fun load(folder: String = "") {
        loading?.cancel()
        confirm.isEnabled = false
        confirm.alpha = 0.45f
        list.isEnabled = false
        loading = screen.lifecycleScope.launch {
            try {
                val result = screen.session.previewBatch(items, action, folder).await()
                plan = result
                path.text = if (folder.isEmpty()) "目标为工程根目录" else "目标目录\n$folder"
                val skipped = result.items.filter { it.error != null }
                val count = items.size - skipped.size
                rows.entries = buildList {
                    if (folder.isNotEmpty()) add(Row("上一级", folder.substringBeforeLast('/', "")))
                    for (entry in result.directories) add(Row(entry.file.name, entry.relative))
                    for (item in skipped + result.items.filter { it.error == null }) {
                        val name = item.file.relativeTo(screen.root).invariantSeparatorsPath
                        add(Row(name, error = item.error))
                    }
                }
                rows.notifyDataSetChanged()
                list.setSelection(0)
                summary.visibility = if (skipped.isNotEmpty()) View.VISIBLE else View.GONE
                summary.setTextColor(screen.ideColor(R.color.error_ink))
                summary.text = if (skipped.isEmpty()) "" else
                    "已跳过 ${skipped.size} 项\n${skipped.first().file.name}：${skipped.first().error}"
                confirm.text = if (remove) "移除（$count）" else "${action.label}到这里（$count）"
                confirm.isEnabled = count > 0
                confirm.alpha = if (count > 0) 1f else 0.45f
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (problem: Exception) {
                summary.visibility = View.VISIBLE
                summary.text = problem.summary()
                summary.setTextColor(screen.ideColor(R.color.error_ink))
            } finally { list.isEnabled = true }
        }
    }

    private data class Row(val name: String, val folder: String? = null, val error: String? = null)
    private inner class Rows : BaseAdapter() {
        var entries = emptyList<Row>()
        override fun getCount() = entries.size
        override fun getItem(position: Int) = entries[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun areAllItemsEnabled() = false
        override fun isEnabled(position: Int) = getItem(position).folder != null
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val row = getItem(position)
            return (recycled as? TextView ?: screen.label("").apply {
                minimumHeight = screen.dp(48)
                gravity = Gravity.CENTER_VERTICAL
                compoundDrawablePadding = screen.dp(10)
                pad(14, 8)
            }).apply {
                val folder = row.folder != null
                text = if (row.error == null) row.name else "${row.name}\n已跳过，${row.error}"
                setTextColor(screen.ideColor(when {
                    row.error != null -> R.color.error_ink
                    folder -> R.color.ink
                    else -> R.color.subtle
                }))
                setCompoundDrawablesRelativeWithIntrinsicBounds(if (folder) R.drawable.ic_folder else R.drawable.ic_file, 0, 0, 0)
                compoundDrawableTintList = android.content.res.ColorStateList.valueOf(currentTextColor)
                contentDescription = if (folder) "目标目录，${row.name}" else text
            }
        }
    }
}
