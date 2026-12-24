package com.nekolaska.ide

import android.content.Context
import android.content.res.ColorStateList
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.checkbox.MaterialCheckBox
import github.znzsofficial.neluaj.R
import java.io.File

internal class DocumentRows(private val activate: (Item, Boolean) -> Unit) :
    ListAdapter<DocumentRows.Item, DocumentRows.Holder>(Diff) {
    data class Item(val row: DocumentBranches.Row, val current: Boolean, val dirty: Boolean,
                    val conflict: Boolean, val selecting: Boolean, val checked: Boolean)

    private object Diff : DiffUtil.ItemCallback<Item>() {
        override fun areItemsTheSame(oldItem: Item, newItem: Item) =
            oldItem.row.entry.file == newItem.row.entry.file
        override fun areContentsTheSame(oldItem: Item, newItem: Item) = oldItem == newItem
    }

    fun show(rows: List<DocumentBranches.Row>, root: File, tabs: List<DocumentDeck.Tab>,
             selection: Set<File>?, committed: Runnable) {
        val current = tabs.firstOrNull { it.selected }?.file
        val dirty = hashSetOf<File>()
        val conflicts = hashSetOf<File>()
        for (tab in tabs) {
            if (!tab.dirty && !tab.conflict) continue
            var path: File? = tab.file
            while (path != null && path != root) {
                if (tab.dirty) dirty += path
                if (tab.conflict) conflicts += path
                path = path.parentFile
            }
        }
        submitList(rows.map { row ->
            val file = row.entry.file
            Item(row, file == current, file in dirty, file in conflicts,
                selection != null, selection?.contains(file) == true && !row.entry.directory)
        }, committed)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(Tile(parent.context))
    override fun onBindViewHolder(holder: Holder, position: Int) = holder.tile.bind(getItem(position))

    inner class Holder(val tile: Tile) : RecyclerView.ViewHolder(tile) {
        init {
            tile.setOnClickListener { dispatch(false) }
            tile.setOnLongClickListener { dispatch(true); true }
        }

        private fun dispatch(longPress: Boolean) {
            currentList.getOrNull(bindingAdapterPosition)?.let { activate(it, longPress) }
        }
    }

    class Tile(c: Context) : LinearLayout(c) {
        private val arrow = ImageView(c)
        private val icon = ImageView(c)
        private val name = c.label("", 15).oneLine().apply { ellipsize = TextUtils.TruncateAt.MIDDLE }
        private val state = c.label("", 15, bold = true)
        private val active = ColorUtils.blendARGB(c.ideColor(R.color.paper), c.ideColor(R.color.primary), .13f)
        private var highlighted: Boolean? = null
        private val check = MaterialCheckBox(c).apply {
            isClickable = false
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        init {
            layoutParams = RecyclerView.LayoutParams(FILL, WRAP)
            isFocusable = true
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = c.dp(48)
            arrow.setImageResource(R.drawable.ic_chevron)
            arrow.imageTintList = ColorStateList.valueOf(c.ideColor(R.color.subtle))
            place(arrow, c.dp(18), c.dp(18))
            place(icon, c.dp(21), c.dp(21))
            place(name.apply { pad(10, 6) }, 0, WRAP, 1f)
            place(state, WRAP)
            place(check, WRAP)
        }

        fun bind(model: Item) {
            val (row, current, edited, conflict, selecting, checked) = model
            val item = row.entry
            val file = item.file
            val choosing = selecting && !item.directory
            val compact = context.windowTier() == WindowTier.COMPACT || selecting
            val indent = minOf(row.depth, if (compact) 4 else 6) * if (compact) 10 else 14
            val highlight = checked || current && !choosing
            if (highlighted != highlight) {
                highlighted = highlight
                surfaceRipple(fill = if (highlight) active else android.graphics.Color.TRANSPARENT)
            }
            setPaddingRelative(context.dp(IdeSpace.TIGHT + indent), 0, context.dp(if (choosing) 0 else IdeSpace.ROW), 0)
            arrow.visibility = if (item.directory) VISIBLE else INVISIBLE
            arrow.rotation = if (row.expanded) 0f else -90f
            icon.setImageResource(when {
                item.directory -> R.drawable.ic_folder
                file.extension == "lua" -> R.drawable.ic_editor_code
                file.extension == "json" -> R.drawable.ic_pref_brackets
                else -> R.drawable.ic_file
            })
            icon.imageTintList = ColorStateList.valueOf(context.ideColor(
                if (item.directory || current || checked) R.color.primary else R.color.subtle))
            name.text = file.name
            name.paint.isFakeBoldText = current || checked
            name.setTextColor(context.ideColor(if (current || checked) R.color.primary else R.color.ink))
            state.text = if (conflict) "!" else if (edited) "●" else ""
            check.visibility = if (choosing) VISIBLE else GONE
            check.isChecked = checked
            state.setTextColor(context.ideColor(if (conflict) R.color.error_ink else R.color.primary))
            contentDescription = buildString {
                append(item.relative)
                if (choosing) append(if (checked) "，已选" else "，未选")
                if (item.directory) append(if (row.expanded) "，已展开" else "，已收起")
                if (current) append("，当前文件")
                if (edited) append("，未保存")
                if (conflict) append("，版本冲突")
            }
        }
    }
}
