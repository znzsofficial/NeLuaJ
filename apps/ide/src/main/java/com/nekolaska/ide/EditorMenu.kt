package com.nekolaska.ide

import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.transition.TransitionManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.transition.platform.MaterialSharedAxis
import com.nekolaska.ide.EditorActions.Scene
import com.nekolaska.ide.EditorBar.Action
import github.znzsofficial.neluaj.R

/** One searchable sheet, including the commands normally hidden behind submenus.
 * Capture the toolbar policy before opening the search keyboard changes the available room. */
internal class EditorMenu(private val owner: EditorActivity, private val actions: EditorActions) {
    private val sheet = BottomSheetDialog(owner)
    private val c = sheet.context
    private val header = c.stack(true).apply { pad(IdeSpace.SMALL, IdeSpace.TIGHT) }
    private val scroll = NestedScrollView(c)
    private val search = c.inlineInput("搜索操作")
    // The dialog has no decor until its content is installed. Only search needs the IME.
    private val ime by lazy { WindowCompat.getInsetsController(requireNotNull(sheet.window), search) }
    private val target = c.dp(IdeSize.TARGET)
    private var scene: Scene? = null
    private var searching = false
    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (searching) {
                ime.hide(WindowInsetsCompat.Type.ime())
                search.clearFocus()
                navigate(scene, forward = false)
            } else navigate(null, forward = false)
        }
    }

    private class Entry(val name: String, val icon: Int, val run: () -> Unit)
    private fun command(action: Action) = Entry(action.label, action.menuIcon()) { owner.execute(action) }
    private lateinit var catalogue: Map<Scene, List<Entry>>
    private lateinit var menu: Map<Scene, List<Entry>>
    private lateinit var quick: List<Action>
    private val buttons = mutableMapOf<Entry, MaterialButton>()

    fun show(tabs: (() -> Unit)?) {
        if (!owner.ready()) return
        val config = c.resources.configuration
        quick = actions.quick.take(((config.screenWidthDp - 2 * IdeSpace.PAGE) / IdeSize.TARGET).coerceAtLeast(1))
        fun sections(groups: Map<Scene, List<Action>>) = groups.mapValues { (scene, group) ->
            buildList {
                if (scene == Scene.FILE && tabs != null) add(Entry("已打开文件", R.drawable.ic_file, tabs))
                group.mapTo(this, ::command)
                if (scene == Scene.SETTINGS) {
                    add(Entry("应用主题", R.drawable.ic_pref_sun, owner::chooseTheme))
                    add(Entry("代码配色", R.drawable.ic_pref_theme) { IdeTheme.chooseEditor(owner) })
                }
            }
        }
        menu = sections(actions.menuGroups(quick)).filterValues { it.isNotEmpty() }
        catalogue = sections(actions.groups)
        // Handle, header, shortcuts, group gap and outer gutters. Keep room below the last row.
        val preferred = 180 + menu.size * IdeSize.TARGET + if (config.fontScale > 1.15f) 24 else 0
        val height = c.dp((config.screenHeightDp * .65f).toInt().coerceIn(240, preferred))
        val content = c.stack().apply {
            minimumHeight = height
            isFocusableInTouchMode = true
            gravity = Gravity.CENTER_HORIZONTAL
            place(View(c).apply {
                background = c.shape(R.color.subtle, 2).apply { alpha = 135 }
            }, c.dp(32), c.dp(4))
            (getChildAt(0).layoutParams as android.widget.LinearLayout.LayoutParams).topMargin = c.dp(IdeSpace.ROW)
            place(header)
            place(scroll, FILL, 0, 1f)
        }
        search.doAfterTextChanged { if (searching) render(it.toString().trim()) }
        navigate(null, forward = true)
        sheet.setContentView(content)
        sheet.fitKeyboard()
        sheet.behavior.apply {
            setMaxHeight(height)
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
        sheet.show()
        sheet.onBackPressedDispatcher.addCallback(sheet, back)
        content.requestFocus()
    }

    private fun navigate(next: Scene?, forward: Boolean, filter: Boolean = false) {
        scene = next
        searching = filter
        back.isEnabled = filter || next != null
        header.removeAllViews()
        if (back.isEnabled) header.place(c.iconButton(R.drawable.ic_back, "返回上一级") {
            back.handleOnBackPressed()
        }, target, target)
        if (filter) {
            header.place(search, 0, WRAP, 1f)
            search.requestFocus()
            search.post {
                if (searching && search.hasFocus() && sheet.isShowing) ime.show(WindowInsetsCompat.Type.ime())
            }
        } else {
            search.text?.clear()
            header.place(c.label(next?.title ?: "更多操作", IdeSize.TITLE, bold = true).apply {
                pad(IdeSpace.SMALL, 0)
            }.oneLine(), 0, WRAP, 1f)
            header.place(c.iconButton(R.drawable.ic_search, "搜索操作") {
                navigate(scene, forward = true, filter = true)
            }, target, target)
        }
        header.place(c.iconButton(R.drawable.ic_editor_close, "关闭更多操作") { sheet.dismiss() }, target, target)
        if (scroll.isLaidOut && ValueAnimator.areAnimatorsEnabled()) {
            TransitionManager.endTransitions(scroll)
            val axis = MaterialSharedAxis(MaterialSharedAxis.X, forward).apply {
                duration = 180L
                addTarget(scroll.getChildAt(0))
            }
            render("", axis)
        } else render("")
    }

    private fun render(query: String, axis: MaterialSharedAxis? = null) {
        val list = c.stack().apply { pad(IdeSpace.PAGE, IdeSpace.SMALL) }
        val current = scene
        if (!searching && current == null) {
            list.place(c.stack(true).apply {
                background = c.shape(R.color.muted)
                for (action in quick) place(shortcut(action), 0, WRAP, 1f)
            })
            list.place(View(c), FILL, c.dp(IdeSpace.ROW))
            list.place(c.stack().apply {
                background = c.shape(R.color.paper)
                for (group in menu.keys) place(groupRow(group))
            })
        } else {
            val groups = if (searching) catalogue else menu.filterKeys { it == current }
            for ((group, entries) in groups) {
                val matches = entries.filter { group.title.contains(query, true) || it.name.contains(query, true) }
                if (matches.isEmpty()) continue
                if (searching) list.place(c.label(group.title, IdeSize.LABEL, R.color.primary, true).apply {
                    setPaddingRelative(c.dp(IdeSpace.SMALL), c.dp(IdeSpace.ROW), 0, c.dp(IdeSpace.TIGHT))
                })
                list.place(c.stack().apply {
                    background = c.shape(R.color.paper)
                    for (entry in matches) {
                        val row = buttons.getOrPut(entry) { button(entry) }
                        (row.parent as? ViewGroup)?.removeView(row)
                        place(row)
                    }
                })
            }
            if (list.childCount == 0) list.place(c.label("当前文件没有匹配的操作", IdeSize.BODY, R.color.subtle).apply {
                pad(IdeSpace.SMALL, IdeSpace.SECTION)
                gravity = Gravity.CENTER
            })
        }
        if (axis != null) TransitionManager.beginDelayedTransition(scroll, axis.addTarget(list))
        scroll.scrollTo(0, 0)
        scroll.removeAllViews()
        scroll.addView(list)
    }

    private fun groupRow(group: Scene) = c.label(group.title, IdeSize.BODY_LARGE, bold = true).apply {
        val icon = when (group) {
            Scene.EDIT -> R.drawable.ic_project_pen
            Scene.CODE -> R.drawable.ic_editor_code
            Scene.PROJECT -> R.drawable.ic_box
            Scene.FILE -> R.drawable.ic_folder
            Scene.SETTINGS -> R.drawable.ic_preferences
        }
        setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, R.drawable.ic_arrow, 0)
        compoundDrawableTintList = ColorStateList.valueOf(c.ideColor(R.color.subtle))
        compoundDrawablePadding = c.dp(IdeSpace.ROW)
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = target
        pad(IdeSpace.PAGE, IdeSpace.SMALL)
        surfaceRipple()
        setOnClickListener { navigate(group, forward = true) }
    }

    private fun invoke(entry: Entry) {
        sheet.dismiss()
        if (owner.ready()) entry.run()
    }

    private fun shortcut(action: Action) = c.label(actions.shortLabel(action), IdeSize.CAPTION, R.color.primary, true).apply {
        val entry = command(action)
        gravity = Gravity.CENTER
        contentDescription = entry.name
        tooltipText = entry.name
        setCompoundDrawablesRelativeWithIntrinsicBounds(0, entry.icon, 0, 0)
        compoundDrawableTintList = textColors
        compoundDrawablePadding = c.dp(IdeSpace.TIGHT)
        minimumHeight = c.dp(64)
        pad(2, IdeSpace.SMALL)
        surfaceRipple(ink = c.ideColor(R.color.primary))
        setOnClickListener { invoke(entry) }
    }

    private fun button(entry: Entry) = c.textAction(entry.name) { invoke(entry) }.apply {
        setIconResource(entry.icon)
        iconSize = c.dp(24)
        iconPadding = c.dp(8)
        iconTint = ColorStateList.valueOf(c.ideColor(R.color.subtle))
        setTextColor(c.ideColor(R.color.ink))
        iconGravity = MaterialButton.ICON_GRAVITY_START
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        pad(8, 8)
    }
}

internal fun Action.menuIcon() = when (this) {
    Action.BACK -> R.drawable.ic_back
    Action.FILES, Action.RESOURCES -> R.drawable.ic_folder
    Action.SAVE, Action.SAVE_ALL -> R.drawable.ic_save
    Action.RUN, Action.DEBUG, Action.DEBUG_PLAIN -> R.drawable.ic_play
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
