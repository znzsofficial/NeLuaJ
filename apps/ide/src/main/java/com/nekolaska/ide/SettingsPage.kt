package com.nekolaska.ide

import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.doOnNextLayout
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.snackbar.Snackbar
import github.znzsofficial.neluaj.R

// The home tab can be rebuilt after editing a project, even within one activity.
internal class SettingsPageState(private val saved: SavedStateHandle) : ViewModel() {
    var beforeSearch: Int
        get() = saved["beforeSearch"] ?: 0
        set(value) { saved["beforeSearch"] = value }

    fun expanded(key: String): Boolean = saved[key] ?: false
    fun expand(key: String, open: Boolean) { saved[key] = open }
}

/** The home page saves each choice immediately. The editor dialog keeps its own draft. */
internal class SettingsPage(private val owner: AppCompatActivity) {
    private val settings by lazy { EditorSettings(owner) }
    private val draft by lazy { settings.draft() }
    private val state = ViewModelProvider(owner)[SettingsPageState::class.java]
    private lateinit var options: LinearLayout
    private lateinit var search: EditText
    private lateinit var header: (Boolean) -> Unit
    private var searching = false
    private lateinit var scroll: ScrollView

    fun create(query: String?, scrollY: Int = 0): View = with(owner) {
        val inset = IdeSpace.PAGE
        var filtering = !query.isNullOrBlank()
        search = inlineInput("搜索设置").apply {
            setText(query)
            doAfterTextChanged {
                val active = !it.isNullOrBlank()
                if (!active && !filtering) return@doAfterTextChanged
                if (!filtering) state.beforeSearch = scroll.scrollY
                filtering = active
                populate()
                restorePosition(if (active) 0 else state.beforeSearch)
            }
        }
        options = stack().apply { setPaddingRelative(dp(inset), 0, dp(inset), dp(14)) }
        val title = label("设置", IdeSize.HEADING, bold = true)
        val find = iconButton(R.drawable.ic_search, "搜索设置") { toggleSearch(true) }
        val close = iconButton(R.drawable.ic_editor_close, "关闭搜索") { toggleSearch(false) }
        val page = stack().apply {
            setBackgroundColor(ideColor(R.color.base))
            place(stack(true).apply {
                minimumHeight = dp(56)
                setPaddingRelative(dp(inset), 0, dp(8), 0)
                place(title, 0, WRAP, 1f)
                place(search, 0, WRAP, 1f)
                place(find, dp(48), dp(48))
                place(close, dp(48), dp(48))
            })
            scroll = ScrollView(context).apply {
                addView(options)
            }
            place(scroll, FILL, 0, 1f)
        }
        header = { open ->
            page.fadeControls(title, search, find, close)
            title.visibility = if (open) View.GONE else View.VISIBLE
            find.visibility = title.visibility
            search.visibility = if (open) View.VISIBLE else View.GONE
            close.visibility = search.visibility
        }
        searching = query != null
        header(searching)
        populate()
        if (scrollY > 0) restorePosition(scrollY)
        page
    }

    fun query() = if (searching) search.text.toString() else null
    fun scrollY() = scroll.scrollY
    private fun restorePosition(y: Int) {
        val current = controls
        options.doOnNextLayout { if (controls === current) scroll.scrollTo(0, y) }
    }

    fun scrollToTop() {
        if (ValueAnimator.areAnimatorsEnabled()) scroll.smoothScrollTo(0, 0) else scroll.scrollTo(0, 0)
    }
    fun closeSearch(): Boolean {
        if (!searching) return false
        owner.toggleSearch(false)
        return true
    }

    private fun AppCompatActivity.toggleSearch(open: Boolean) {
        searching = open
        header(open)
        val keyboard = getSystemService(InputMethodManager::class.java)
        if (open) {
            search.requestFocus()
            search.post { keyboard?.showSoftInput(search, 0) }
        } else {
            keyboard?.hideSoftInputFromWindow(search.windowToken, 0)
            search.text.clear()
        }
    }

    private fun AppCompatActivity.populate() {
        val query = search.text.toString().trim()
        options.removeAllViews()
        controls = SettingsControls(this, draft) { option, previous ->
            settings.save(draft)
            val value = draft[option]
            undo("${option.label}已更新") {
                if (draft[option] == value) draft[option] = previous
            }
        }
        if (query.isEmpty()) options.place(codePreview())
        var matches = 0
        fun group(title: String, items: List<Pair<String, () -> View>>, key: String? = null, aliases: String = "") {
            val rows = items.filter {
                title.contains(query, true) || aliases.contains(query, true) || it.first.contains(query, true)
            }
            if (rows.isEmpty()) return
            matches += rows.size
            if (key != null && query.isEmpty()) {
                disclosure(key, title) { controls.section(rows.map { it.second() }) }
                return
            }
            options.place(label(title, 15, R.color.primary, true).apply {
                setPaddingRelative(dp(IdeSpace.TIGHT), dp(IdeSpace.SECTION), 0, dp(IdeSpace.SMALL))
                ViewCompat.setAccessibilityHeading(this, true)
            })
            options.place(controls.section(rows.map { it.second() }))
        }
        val app = IdeTheme.current(this).label
        val code = IdeTheme.editorLabel(this)
        group("外观", listOf(
            "显示模式 主题 浅色 深色 夜间 跟随系统" to { controls.mode(this) },
            "应用主题色 $app ${IdeTheme.palettes().joinToString { it.label }}" to { controls.palettes(this) },
            "代码配色 主题 $code" to { choice("代码配色", code, R.drawable.ic_editor_code) { IdeTheme.chooseEditor(this) } }
        ))
        fun section(title: String, entries: List<EditorOption>, advanced: EditorGroup? = null) {
            group(title, entries.map { option ->
                val terms = option.label + " " + option.key + when (option) {
                    EditorOption.SIZE -> " 字体 等宽"
                    EditorOption.WIDTH -> " 缩进"
                    else -> ""
                }
                terms to { controls.option(option, option.icon()) }
            }, advanced?.name, when (advanced) {
                EditorGroup.ANALYSIS -> "代码分析"
                EditorGroup.MOTION -> "动效"
                else -> ""
            })
        }
        val common = listOf(EditorOption.SIZE, EditorOption.WIDTH, EditorOption.WRAP, EditorOption.AUTO_COMPLETION)
        section("编辑与输入", common)
        for (group in listOf(EditorGroup.ANALYSIS, EditorGroup.DISPLAY, EditorGroup.INPUT, EditorGroup.MOTION))
            section(group.title, EditorOption.entries.filter { it.group == group && it !in common }, group)
        val reminders = RunReminder(this)
        group("工程运行", listOf(
            "首次运行提醒 首次运行 Lua 工程时提醒 警告" to {
                MaterialSwitch(this).apply {
                    text = "首次运行 Lua 工程时提醒"
                    textSize = 14f
                    setTextColor(ideColor(R.color.ink))
                    pad(14, 4)
                    minimumHeight = dp(55)
                    isChecked = reminders.enabled
                    setOnCheckedChangeListener { _, checked ->
                        if (checked) reminders.enabled = true
                        else MaterialAlertDialogBuilder(owner)
                            .setTitle("关闭运行前提醒？")
                            .setMessage("所有工程都会直接运行，包括新导入、启用 Java 或权限变化的工程。工程与 IDE 共享权限。请只运行你信任的代码。此设置不会授予系统权限或修改工程配置。")
                            .setPositiveButton("关闭提醒") { _, _ -> reminders.enabled = false }
                            .setNegativeButton(android.R.string.cancel, null)
                            .setOnDismissListener { isChecked = reminders.enabled }
                            .show()
                    }
                }
            },
            "清除运行确认记录 信任 撤销" to {
                choice("清除运行确认记录", "", R.drawable.ic_check) {
                    MaterialAlertDialogBuilder(this).setTitle("清除运行确认记录？")
                        .setMessage("所有工程下次运行都会再次提醒。工程配置与系统授权保持不变。")
                        .setPositiveButton("清除并恢复提醒") { _, _ ->
                            reminders.reset()
                            populate()
                            note("已恢复首次运行提醒")
                        }.setNegativeButton(android.R.string.cancel, null).show()
                }
            }
        ), key = "run")
        if (query.isEmpty() || "重置编辑器设置".contains(query)) {
            options.place(textAction("重置编辑器设置") { reset() })
        } else if (matches == 0) options.place(label("没有匹配的设置", 14, R.color.subtle).apply {
            gravity = Gravity.CENTER
            pad(0, 24)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        })
    }

    private fun AppCompatActivity.disclosure(key: String, title: String, content: () -> View) {
        val arrow = ImageView(this).apply {
            setImageResource(R.drawable.ic_pref_right)
            imageTintList = ColorStateList.valueOf(ideColor(R.color.subtle))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val row = stack(true).apply {
            minimumHeight = dp(52)
            pad(IdeSpace.ROW, IdeSpace.SMALL)
            place(label(title, 15, R.color.primary, true), 0, WRAP, 1f)
            place(arrow, dp(20), dp(20))
            surfaceRipple(ink = ideColor(R.color.primary))
            isFocusable = true
            ViewCompat.setAccessibilityHeading(this, true)
        }
        val body = stack()
        fun render(open: Boolean, animate: Boolean) {
            if (open && body.childCount == 0) body.place(content())
            row.contentDescription = title + if (open) "，已展开" else "，已折叠"
            val rtl = resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val angle = if (open) 90f else if (rtl) 180f else 0f
            arrow.animate().cancel()
            body.visibility = if (open) View.VISIBLE else View.GONE
            row.isSelected = open
            if (animate && ValueAnimator.areAnimatorsEnabled()) {
                arrow.animate().rotation(angle).setDuration(180).start()
            } else arrow.rotation = angle
        }
        row.setOnClickListener {
            val open = !state.expanded(key)
            state.expand(key, open)
            render(open, true)
            if (open) body.doOnNextLayout {
                if (body.visibility != View.VISIBLE) return@doOnNextLayout
                val target = minOf(row.top, body.bottom - scroll.height)
                if (target > scroll.scrollY) {
                    if (ValueAnimator.areAnimatorsEnabled()) scroll.smoothScrollTo(0, target)
                    else scroll.scrollTo(0, target)
                }
            }
        }
        options.place(row)
        options.place(body)
        render(state.expanded(key), false)
    }

    private var notice: Snackbar? = null
    private fun undo(message: String, restore: () -> Unit) {
        notice?.dismiss()
        notice = owner.feedback(message, Snackbar.LENGTH_LONG).setAction("撤销") {
            restore()
            settings.save(draft)
            controls.update()
        }.also { it.show() }
    }

    private fun AppCompatActivity.reset() {
        val groups = EditorGroup.entries
        showChoiceSheet("选择要重置的分组", groups.map { it.title }) { index ->
            val group = groups[index]
            val before = EditorOption.entries.filter { it.group == group }.associateWith { draft[it] }
            draft.reset(group)
            settings.save(draft)
            controls.update()
            undo("已重置${group.title}") { before.forEach { (option, value) -> draft[option] = value } }
        }
    }

    private fun AppCompatActivity.choice(title: String, value: String, icon: Int, action: () -> Unit) = stack(true).apply {
        minimumHeight = dp(56)
        pad(IdeSpace.ROW, IdeSpace.SMALL)
        fun glyph(resource: Int) = ImageView(context).apply {
            setImageResource(resource)
            imageTintList = ColorStateList.valueOf(ideColor(R.color.subtle))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        place(glyph(icon), dp(19), dp(19))
        place(label(title, 15).apply { pad(10, 0) }, 0, WRAP, 1f)
        place(label(value, 13, R.color.subtle).apply {
            maxWidth = dp(116)
            setPaddingRelative(0, 0, dp(8), 0)
        }, WRAP)
        place(glyph(R.drawable.ic_pref_right).apply {
            if (resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) scaleX = -1f
        }, dp(18), dp(18))
        surfaceRipple()
        isFocusable = true
        setOnClickListener { action() }
    }

    private lateinit var controls: SettingsControls

    private fun AppCompatActivity.codePreview() = controls.preview().apply {
        contentDescription = "编辑器预览，当前配色为" + IdeTheme.editorLabel(context)
        isFocusable = true
        setOnClickListener { IdeTheme.chooseEditor(owner) }
    }
}

internal fun EditorOption.icon() = when (this) {
        EditorOption.SIZE, EditorOption.SCALE -> R.drawable.ic_pref_text
        EditorOption.SPACING, EditorOption.CURRENT -> R.drawable.ic_pref_lines
        EditorOption.NUMBERS -> R.drawable.ic_pref_numbers
        EditorOption.SPACES -> R.drawable.ic_pref_space
        EditorOption.WIDTH, EditorOption.TABS, EditorOption.GUIDES -> R.drawable.ic_pref_tab
        EditorOption.WRAP -> R.drawable.ic_pref_wrap
        EditorOption.SYMBOLS -> R.drawable.ic_pref_keyboard
        EditorOption.BRACKETS -> R.drawable.ic_pref_brackets
        EditorOption.CURSOR, EditorOption.ANIMATE -> R.drawable.ic_pref_cursor
        EditorOption.BLINK, EditorOption.DELAY -> R.drawable.ic_pref_clock
        EditorOption.FLING, EditorOption.OVERSCROLL -> R.drawable.ic_pref_scroll
        EditorOption.AUTO_COMPLETION -> R.drawable.ic_editor_code
        EditorOption.ADVICE -> R.drawable.ic_check
    }
