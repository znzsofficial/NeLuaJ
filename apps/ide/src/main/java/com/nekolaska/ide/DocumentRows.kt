package com.nekolaska.ide

import android.content.Context
import android.content.res.ColorStateList
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import com.google.android.material.checkbox.MaterialCheckBox
import androidx.core.graphics.ColorUtils
import android.widget.ImageView
import android.widget.LinearLayout
import github.znzsofficial.neluaj.R
import java.io.File

internal class DocumentRows : BaseAdapter() {
    var selection: Set<File>? = null
    var rows = emptyList<DocumentBranches.Row>()
        private set
    private var tabs = emptyList<DocumentDeck.Tab>()
    private val dirty = hashSetOf<File>()
    private val conflicts = hashSetOf<File>()

    fun show(tree: DocumentBranches) {
        rows = tree.rows()
        notifyDataSetChanged()
    }

    fun update(items: List<DocumentDeck.Tab>, root: File) {
        if (tabs == items) return
        tabs = items
        dirty.clear()
        conflicts.clear()
        for (tab in items) {
            if (!tab.dirty && !tab.conflict) continue
            var path: File? = tab.file
            while (path != null && path != root) {
                if (tab.dirty) dirty += path
                if (tab.conflict) conflicts += path
                path = path.parentFile
            }
        }
        notifyDataSetChanged()
    }

    override fun getCount() = rows.size
    override fun getItem(position: Int) = rows[position]
    override fun getItemId(position: Int) = position.toLong()
    override fun getView(position: Int, recycled: View?, parent: ViewGroup): View =
        (recycled as? Tile ?: Tile(parent.context)).apply { bind(getItem(position)) }

    private inner class Tile(c: Context) : LinearLayout(c) {
        private val arrow = ImageView(c)
        private val icon = ImageView(c)
        private val name = c.label("", 15).oneLine().apply { ellipsize = TextUtils.TruncateAt.MIDDLE }
        private val state = c.label("", 15, bold = true)
        private val active = c.shape(R.color.muted, 12).apply {
            setColor(ColorUtils.blendARGB(c.ideColor(R.color.paper), c.ideColor(R.color.primary), .13f))
        }
        private val check = MaterialCheckBox(c).apply {
            isClickable = false
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        init {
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

        fun bind(row: DocumentBranches.Row) {
            val item = row.entry
            val file = item.file
            val current = tabs.any { it.file == file && it.selected }
            val conflict = file in conflicts
            val edited = file in dirty
            val choosing = selection != null && !item.directory
            val checked = selection?.contains(file) == true
            val compact = context.resources.configuration.screenWidthDp < 360 || choosing
            val indent = minOf(row.depth, if (compact) 4 else 6) * if (compact) 10 else 14
            background = if (checked || current && !choosing) active else null
            setPaddingRelative(context.dp(4 + indent), 0, context.dp(if (choosing) 0 else 12), 0)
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
