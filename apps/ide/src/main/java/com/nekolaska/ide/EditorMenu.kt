package com.nekolaska.ide

import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import androidx.core.widget.NestedScrollView
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.nekolaska.ide.EditorActions.Scene
import com.nekolaska.ide.EditorBar.Action
import github.znzsofficial.neluaj.R

/** One searchable sheet, including the commands normally hidden behind submenus.
 * Capture the toolbar policy before opening the search keyboard changes the available room. */
internal class EditorMenu(private val owner: EditorActivity, private val actions: EditorActions) {
    private val sheet = BottomSheetDialog(owner)
    private val c = sheet.context
    private val list = c.stack().apply { pad(16, 8) }
    private val scroll = NestedScrollView(c).apply { addView(list) }
    private val search = c.inlineInput("搜索操作")

    private class Entry(val name: String, val icon: Int, val run: () -> Unit)
    private fun command(action: Action) = Entry(action.label, action.menuIcon()) { owner.execute(action) }

    fun show(tabs: (() -> Unit)?) {
        if (!owner.ready()) return
        val sections = linkedMapOf<String, List<Entry>>()
        val quick = (actions.quick + listOf(Action.CONFIG, Action.DEBUG, Action.OUTPUT, Action.RESOURCES)
            .filter { it in actions.groups[Scene.PROJECT].orEmpty() }).take(6)
        sections["常用"] = quick.map(::command)
        for ((scene, group) in actions.groups) {
            sections[scene.title] = buildList {
                if (scene == Scene.FILE && tabs != null) add(Entry("切换已打开文件", R.drawable.ic_file, tabs))
                (group - quick).mapTo(this, ::command)
                if (scene == Scene.SETTINGS) {
                    add(Entry("应用主题", R.drawable.ic_pref_sun, owner::chooseTheme))
                    add(Entry("代码配色", R.drawable.ic_pref_theme) { IdeTheme.chooseEditor(owner) })
                }
                if (scene == Scene.FILE) add(command(Action.BACK))
            }
        }
        // Visible toolbar commands are searchable without duplicating them in the default list.
        sections["工具栏"] = (actions.visible + listOf(Action.UNDO, Action.FILES, Action.SAVE, Action.RUN))
            .distinct().filterNot { it in quick || actions.groups.values.any { group -> it in group } }
            .map(::command)
        val config = c.resources.configuration
        val width = (config.screenWidthDp.coerceAtMost(640) - 32) / config.fontScale.coerceAtLeast(1f)
        val buttons = mutableMapOf<Entry, MaterialButton>()
        fun render(query: String) {
            list.removeAllViews()
            for ((title, entries) in sections) {
                if (title == "工具栏" && query.isEmpty()) continue
                val items = entries.filter { title.contains(query, true) || it.name.contains(query, true) }
                if (items.isEmpty()) continue
                val featured = title == "常用"
                val columns = if (featured) (width / 94).toInt().coerceIn(1, 3)
                    else (width / 144).toInt().coerceIn(1, 3)
                if (!featured) list.place(c.label(title, 13, R.color.primary, true).apply {
                    setPaddingRelative(c.dp(8), c.dp(14), 0, c.dp(4))
                })
                val block = c.stack().apply {
                    background = c.shape(if (featured) R.color.muted else R.color.paper, 16)
                }
                for (line in items.chunked(columns)) {
                    block.place(c.stack(horizontal = true).apply {
                        for (entry in line) {
                            val button = buttons.getOrPut(entry) { button(entry, featured) }
                            (button.parent as? ViewGroup)?.removeView(button)
                            place(button, 0, WRAP, 1f)
                        }
                        repeat(columns - line.size) { place(View(c), 0, 1, 1f) }
                    })
                }
                list.place(block)
            }
            if (list.childCount == 0) list.place(c.label("当前文件没有匹配的操作", 14, R.color.subtle).apply {
                pad(8, 24)
                gravity = Gravity.CENTER
            })
            scroll.scrollTo(0, 0)
        }
        val height = c.dp((config.screenHeightDp * .87f).toInt())
        val content = c.stack().apply {
            minimumHeight = height
            isFocusableInTouchMode = true
            gravity = Gravity.CENTER_HORIZONTAL
            place(View(c).apply {
                background = c.shape(R.color.subtle, 2).apply { alpha = 135 }
            }, c.dp(32), c.dp(4))
            (getChildAt(0).layoutParams as android.widget.LinearLayout.LayoutParams).topMargin = c.dp(12)
            place(c.stack(horizontal = true).apply {
                setPaddingRelative(c.dp(16), c.dp(10), c.dp(8), 0)
                place(search, 0, WRAP, 1f)
                place(c.iconButton(R.drawable.ic_editor_close, "关闭更多操作") { sheet.dismiss() },
                    c.dp(48), c.dp(48))
            })
            place(scroll, FILL, 0, 1f)
        }
        search.doAfterTextChanged { render(it.toString().trim()) }
        render("")
        sheet.setContentView(content)
        sheet.behavior.apply {
            setMaxHeight(height)
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
        sheet.show()
        content.requestFocus()
    }

    private fun button(entry: Entry, featured: Boolean) = c.textAction(entry.name) {
        sheet.dismiss()
        if (owner.ready()) entry.run()
    }.apply {
        setIconResource(entry.icon)
        iconSize = c.dp(if (featured) 22 else 20)
        iconPadding = c.dp(if (featured) 5 else 8)
        iconTint = ColorStateList.valueOf(c.ideColor(if (featured) R.color.primary else R.color.subtle))
        setTextColor(c.ideColor(R.color.ink))
        if (featured) {
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_TOP
            textSize = 13f
            pad(2, 10)
        } else {
            iconGravity = MaterialButton.ICON_GRAVITY_START
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            pad(8, 8)
        }
    }
}

internal fun Action.menuIcon() = when (this) {
    Action.BACK -> R.drawable.ic_back
    Action.FILES, Action.RESOURCES -> R.drawable.ic_folder
    Action.SAVE, Action.SAVE_ALL -> R.drawable.ic_save
    Action.RUN, Action.DEBUG -> R.drawable.ic_play
    Action.PACK -> R.drawable.ic_box
    Action.UNDO -> R.drawable.ic_undo
    Action.REDO -> R.drawable.ic_redo
    Action.COMMENT -> R.drawable.ic_editor_comment
    Action.FORMAT -> R.drawable.ic_format
    Action.CHECK -> R.drawable.ic_check
    Action.ISSUES -> R.drawable.ic_editor_issues
    Action.FIND, Action.REFERENCES -> R.drawable.ic_search
    Action.OUTLINE -> R.drawable.ic_pref_lines
    Action.DEFINITION -> R.drawable.ic_pref_cursor
    Action.RETURN -> R.drawable.ic_back
    Action.PREVIEW -> R.drawable.ic_file
    Action.LAYOUT, Action.DEPENDENCIES, Action.JSON_TREE -> R.drawable.ic_project_layers
    Action.CONFIG -> R.drawable.ic_preferences
    Action.COPY -> R.drawable.ic_resource_copy
    Action.RELOAD -> R.drawable.ic_redo
    Action.HISTORY -> R.drawable.ic_pref_clock
    Action.REDIRECT -> R.drawable.ic_arrow
    Action.IMPORT -> R.drawable.ic_transfer
    Action.RENAME_EXPORT -> R.drawable.ic_project_pen
    Action.PREFERENCES -> R.drawable.ic_preferences
    Action.HELP, Action.SYMBOL_HELP -> R.drawable.ic_book
    Action.API -> R.drawable.ic_editor_code
    Action.OUTPUT -> R.drawable.ic_editor_commands
}
