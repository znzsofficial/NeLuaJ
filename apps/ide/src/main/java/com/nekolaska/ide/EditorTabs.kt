package com.nekolaska.ide

import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.ScrollView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import github.znzsofficial.neluaj.R
import java.io.File

/** Render the deck in its original order. Only a change of focus should move the strip. */
internal class EditorTabs(private val owner: EditorActivity) {
    private val strip = owner.stack(true)
    private val scroller = HorizontalScrollView(owner).apply {
        isHorizontalScrollBarEnabled = false
        addView(strip)
    }
    private val switcher = owner.textAction("") { showOverview() }.apply {
        visibility = View.GONE
        setIconResource(R.drawable.ic_chevron)
        iconGravity = com.google.android.material.button.MaterialButton.ICON_GRAVITY_TEXT_END
        iconSize = owner.dp(18)
        iconPadding = 0
        pad(0, 0)
    }
    val view = with(owner) {
        stack(true).apply {
            setBackgroundColor(ideColor(R.color.base))
            place(scroller, 0, WRAP, 1f)
            place(switcher, dp(48), dp(48))
            place(iconButton(R.drawable.ic_plus, "打开文件") { execute(EditorBar.Action.FILES) }, dp(48), dp(48))
        }
    }
    private var shown = emptyList<DocumentDeck.Tab>()
    private val buttons = linkedMapOf<File, TabButton>()
    private var revealOnLayout = false

    fun showOverview() {
        if (!owner.ready()) return
        val overview = TabOverview(owner.root, shown, owner.revision)
        val body = owner.stack().apply { pad(12, 6) }
        val dialog = MaterialAlertDialogBuilder(owner).setTitle("已打开文件（${overview.rows.size}）")
            .setView(ScrollView(owner).apply { addView(body) })
            .setNegativeButton("取消", null).create()
        for (row in overview.rows) {
            val tab = row.tab
            fun choose(close: Boolean) {
                dialog.dismiss()
                if (!owner.ready() || !overview.current(shown, owner.revision)) {
                    owner.note("标签已变化，请重新选择")
                    return
                }
                when {
                    close -> owner.closeTab(tab.file)
                    tab.selected -> reveal()
                    else -> owner.open(tab.file)
                }
            }
            body.place(owner.stack(true).apply {
                if (tab.selected) background = owner.shape(R.color.primary, 12).apply { alpha = 24 }
                place(owner.stack().apply {
                    ripple()
                    pad(12, 8)
                    minimumHeight = owner.dp(56)
                    gravity = Gravity.CENTER_VERTICAL
                    contentDescription = if (row.status.isEmpty()) row.path else "${row.path}，${row.status}"
                    place(owner.label(tab.file.name, 15, if (tab.selected) R.color.primary else R.color.ink,
                        tab.selected).oneLine().apply { ellipsize = TextUtils.TruncateAt.MIDDLE })
                    place(owner.label(row.folder, 13, R.color.subtle).oneLine().apply {
                        ellipsize = TextUtils.TruncateAt.START
                    })
                    if (row.status.isNotEmpty()) place(owner.label(row.status, 12,
                        if (tab.conflict) R.color.error_ink else R.color.primary, true))
                    setOnClickListener { choose(false) }
                }, 0, WRAP, 1f)
                place(owner.iconButton(R.drawable.ic_editor_close, "关闭 ${row.path}", R.color.subtle) {
                    choose(true)
                }, owner.dp(48), owner.dp(48))
            })
        }
        dialog.show()
    }

    private fun tabMenu(anchor: View, file: File) {
        if (!owner.ready()) return
        PopupMenu(owner, anchor).apply {
            menu.add("关闭文件").setOnMenuItemClickListener { owner.closeTab(file); true }
            menu.add("复制相对路径").setOnMenuItemClickListener {
                val path = file.relativeTo(owner.root).invariantSeparatorsPath
                owner.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("NeLua", path))
                if (android.os.Build.VERSION.SDK_INT < 33) owner.note("已复制 $path")
                true
            }
            show()
        }
    }

    private inner class TabButton(val file: File) {
        private val icon = ImageView(owner).apply {
            setImageResource(if (file.extension == "lua") R.drawable.ic_editor_code else R.drawable.ic_file)
        }
        private val name = owner.label("", 13).oneLine().apply {
            typeface = Typeface.MONOSPACE
            ellipsize = TextUtils.TruncateAt.MIDDLE
            includeFontPadding = false
        }
        private val folder = owner.label("", 11, R.color.subtle).oneLine().apply {
            ellipsize = TextUtils.TruncateAt.START
            includeFontPadding = false
        }
        private val marker = owner.label("", 11, R.color.primary, true).apply {
            gravity = Gravity.CENTER
        }
        private val caption = owner.stack(true).apply {
            minimumHeight = owner.dp(48)
            place(icon, owner.dp(16), owner.dp(16))
            place(owner.stack().apply {
                pad(5, 2)
                place(name)
                place(folder)
            }, 0, WRAP, 1f)
            place(marker, owner.dp(12))
            ripple()
            pad(8, 0)
            setOnClickListener { if (isSelected) tabMenu(it, file) else owner.open(file) }
            setOnLongClickListener { tabMenu(it, file); true }
        }
        private val close = owner.iconButton(R.drawable.ic_editor_close, "关闭", R.color.subtle) {
            owner.closeTab(file)
        }
        private val line = View(owner)
        val root = owner.stack().apply {
            place(owner.stack(true).apply {
                place(caption, 0, WRAP, 1f)
                place(close, owner.dp(48), owner.dp(48))
            })
            place(line, FILL, owner.dp(2))
        }

        fun resize(width: Int) {
            root.layoutParams.width = width
            close.visibility = if (width >= owner.dp(166)) View.VISIBLE else View.GONE
        }

        fun render(tab: DocumentDeck.Tab) {
            val status = when {
                tab.conflict -> "磁盘内容已变化"
                tab.dirty -> "未保存"
                else -> ""
            }
            name.text = tab.label.substringAfterLast('/')
            val path = tab.label.substringBeforeLast('/', "")
            folder.visibility = if (path.isEmpty()) View.GONE else View.VISIBLE
            folder.text = if (path == ".") "工程根目录" else path
            marker.text = if (tab.conflict) "!" else if (tab.dirty) "●" else ""
            marker.visibility = if (status.isEmpty()) View.GONE else View.VISIBLE
            marker.setTextColor(owner.ideColor(if (tab.conflict) R.color.error_ink else R.color.code_string))
            caption.contentDescription = if (status.isEmpty()) tab.label else "${tab.label}，$status"
            caption.tooltipText = caption.contentDescription
            caption.isSelected = tab.selected
            name.setTextColor(owner.ideColor(when {
                tab.conflict -> R.color.error_ink
                tab.selected -> R.color.primary
                else -> R.color.subtle
            }))
            icon.imageTintList = ColorStateList.valueOf(name.currentTextColor)
            close.contentDescription = "关闭 ${caption.contentDescription}"
            close.tooltipText = close.contentDescription
            root.setBackgroundColor(owner.ideColor(if (tab.selected) R.color.paper else R.color.base))
            line.setBackgroundColor(owner.ideColor(if (tab.selected) R.color.primary else R.color.line))
        }
    }

    init {
        strip.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (revealOnLayout) reveal()
        }
        view.addOnLayoutChangeListener { _, l, _, r, _, oldL, _, oldR, _ ->
            if (r - l != oldR - oldL) sizeTabs()
        }
    }

    /** Edits arrive before the next draft checkpoint. Avoid waiting on disk for the dirty marker. */
    fun edited(file: File?, dirty: Boolean) {
        val current = shown.firstOrNull { it.selected && it.file == file } ?: return
        if (current.dirty != dirty) show(shown.map { if (it == current) it.copy(dirty = dirty) else it })
    }

    fun show(items: List<DocumentDeck.Tab>) {
        if (shown == items) return
        val previous = shown
        shown = items
        val changed = items.map { it.file } != previous.map { it.file }
        if (changed) {
            strip.removeAllViews()
            buttons.keys.retainAll(items.map { it.file }.toSet())
        }
        items.forEachIndexed { index, tab ->
            val button = buttons.getOrPut(tab.file) { TabButton(tab.file) }
            if (changed) strip.place(button.root, owner.dp(112))
            if (changed || previous[index] != tab) button.render(tab)
        }
        if (changed) sizeTabs()
        else if (items.indexOfFirst { it.selected } != previous.indexOfFirst { it.selected }) {
            revealOnLayout = true
            strip.requestLayout()
        }
    }

    /** Narrow tabs expose close on active tap or long press, without shrinking its hit target. */
    private fun sizeTabs() {
        val available = view.width - owner.dp(48)
        if (buttons.isEmpty() || available <= 0) {
            switcher.visibility = View.GONE
            return
        }
        val minimum = owner.dp(if (owner.resources.configuration.fontScale > 1.2f) 152 else 112)
        val overflow = TabOverview.overflows(buttons.size, available, minimum)
        switcher.visibility = if (overflow) View.VISIBLE else View.GONE
        switcher.text = buttons.size.toString()
        switcher.contentDescription = "切换已打开文件，共 ${buttons.size} 个"
        switcher.tooltipText = switcher.contentDescription
        val space = if (overflow) available - owner.dp(48) else available
        val width = (space / buttons.size).coerceIn(minimum, owner.dp(180))
        for (button in buttons.values) button.resize(width)
        revealOnLayout = true
        strip.requestLayout()
    }

    private fun reveal() {
        revealOnLayout = false
        val selected = shown.firstOrNull { it.selected } ?: return
        val tab = buttons.getValue(selected.file).root
        val x = scroller.scrollX
        when {
            tab.left < x || tab.width > scroller.width -> scroller.scrollTo(tab.left, 0)
            tab.right > x + scroller.width -> scroller.scrollTo(tab.right - scroller.width, 0)
        }
    }
}
