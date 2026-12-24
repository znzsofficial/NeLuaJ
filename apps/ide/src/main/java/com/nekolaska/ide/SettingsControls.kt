package com.nekolaska.ide

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import com.google.android.material.R as MaterialR
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import com.google.android.material.divider.MaterialDivider
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textview.MaterialTextView
import github.znzsofficial.neluaj.R

internal fun Context.settingsCard(content: View) = MaterialCardView(this).apply {
    setCardBackgroundColor(ideColor(R.color.paper))
    cardElevation = 0f
    radius = dp(11).toFloat()
    strokeWidth = dp(1)
    setStrokeColor(ideColor(R.color.line))
    clipToOutline = true
    addView(content, FILL, WRAP)
}

/** Shared by the live home page and the editor's isolated preferences draft. */
internal class SettingsControls(
    private val ui: Context, private val draft: EditorOptions,
    private val dialog: Boolean = false,
    private val changed: (EditorOption, Int) -> Unit = { _, _ -> }
) {
    private val refresh = mutableListOf<() -> Unit>()
    private val scale = ui.resources.configuration.fontScale.coerceAtLeast(1f)
    private val available = ui.resources.configuration.screenWidthDp - if (dialog) 120 else 58

    fun update() = refresh.forEach { it() }

    fun section(rows: List<View>) = with(ui) {
        settingsCard(stack().apply {
            pad(1, 1)
            rows.forEachIndexed { index, row ->
                if (index > 0) place(MaterialDivider(context).apply {
                    dividerColor = ideColor(R.color.line)
                    dividerInsetStart = dp(12)
                    dividerInsetEnd = dp(12)
                })
                place(row)
            }
        })
    }

    private fun bind(render: () -> Unit) {
        refresh.add(render)
        render()
    }

    private fun select(option: EditorOption, value: Int) {
        val previous = draft[option]
        if (previous == value) return
        draft[option] = value
        update()
        changed(option, previous)
    }

    fun preview() = with(ui) {
        val colors = IdeTheme.editorColors(this)
        val example = label("", 15).apply {
            typeface = Typeface.MONOSPACE
            setTextColor(colors.ink)
            pad(14, 8)
            maxLines = 6
        }
        bind {
            example.textSize = draft[EditorOption.SIZE].toFloat()
            example.setLineSpacing(0f, draft[EditorOption.SPACING] / 100f)
            example.setHorizontallyScrolling(!draft.enabled(EditorOption.WRAP))
            val sample = draft.sample()
            example.text = SpannableString(sample).apply {
                for (match in Regex("""local|function|return|end|greet|"[^"]*"|\d+""").findAll(sample)) {
                    val color = when {
                        match.value.startsWith('"') -> colors.string
                        match.value == "greet" -> colors.accent
                        match.value.first().isDigit() -> colors.comment
                        else -> colors.keyword
                    }
                    setSpan(ForegroundColorSpan(color), match.range.first, match.range.last + 1,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
        settingsCard(stack().apply {
            place(stack(true).apply {
                setBackgroundColor(ColorUtils.setAlphaComponent(colors.ink, 15))
                pad(14, 7)
                place(label("代码预览", 13, bold = true).apply { setTextColor(colors.ink) }, 0, WRAP, 1f)
                for (color in listOf(colors.keyword, colors.string, colors.accent)) {
                    addView(View(context).apply {
                        background = shape(R.color.paper, 8).apply { setColor(color) }
                    }, LinearLayout.LayoutParams(dp(11), dp(11)).apply { marginStart = dp(7) })
                }
            })
            place(example)
        }).apply { setCardBackgroundColor(colors.paper) }
    }

    private fun controlRow(title: String, icon: Int, control: View, desired: Int) = with(ui) {
        val minimumLabel = title.length * 15 * scale
        val vertical = available < desired + minimumLabel + 10
        val showIcon = vertical || available >= desired + minimumLabel + 40
        stack(!vertical).apply {
            pad(12, 2)
            place(stack(true).apply {
                minimumHeight = dp(if (vertical) 36 else 50)
                if (showIcon) place(ImageView(context).apply {
                    setImageResource(icon)
                    imageTintList = ColorStateList.valueOf(ideColor(R.color.subtle))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, dp(20), dp(20))
                place(label(title, 15).apply { setPaddingRelative(if (showIcon) dp(10) else 0, 0, dp(8), 0) }, 0, WRAP, 1f)
            }, if (vertical) FILL else 0, WRAP, if (vertical) 0f else 1f)
            if (vertical && desired > available) place(HorizontalScrollView(context).apply { addView(control, dp(desired), WRAP) })
            else place(control, if (vertical) FILL else dp(desired))
        }
    }

    private fun segments(title: String, choices: List<String>, selected: () -> Int,
                         choose: (Int, View) -> Unit) = with(ui) {
        MaterialButtonToggleGroup(this).apply {
            setSingleSelection(true)
            setSelectionRequired(true)
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            val fill = ColorStateList(states, intArrayOf(ideColor(R.color.primary), ideColor(R.color.paper)))
            val ink = ColorStateList(states, intArrayOf(ideColor(R.color.on_primary), ideColor(R.color.ink)))
            val ids = IntArray(choices.size) { View.generateViewId() }
            for ((index, name) in choices.withIndex()) {
                val button = MaterialButton(context, null, MaterialR.attr.materialButtonOutlinedStyle).apply {
                    id = ids[index]
                    text = name
                    isAllCaps = false
                    textSize = 14f
                    backgroundTintList = fill
                    setTextColor(ink)
                    minWidth = 0
                    minHeight = dp(48)
                    pad(2, 0)
                    contentDescription = "$title $name"
                    setOnClickListener { choose(index, it) }
                }
                addView(button, LinearLayout.LayoutParams(0, WRAP, 1f))
            }
            // Clicks are the only source of writes. Restoring a draft only updates checked state.
            bind { check(ids[selected()]) }
        }
    }

    fun mode(owner: AppCompatActivity): View {
        val modes = IdeTheme.Mode.entries
        val control = segments("显示模式", modes.map { it.label }, { modes.indexOf(IdeTheme.mode(owner)) }) { i, _ ->
            IdeTheme.setMode(owner, modes[i])
        }
        return controlRow("显示模式", R.drawable.ic_pref_sun, control, (174 * scale).toInt())
    }

    fun palettes(owner: AppCompatActivity) = with(ui) {
        val themes = IdeTheme.palettes()
        val current = IdeTheme.current(this)
        val colors = stack(true)
        for (theme in themes) {
            val color = IdeTheme.swatch(this, theme)
            colors.place(FrameLayout(this).apply {
                isSelected = theme == current
                contentDescription = "主题色 ${theme.label}"
                tooltipText = theme.label
                ripple()
                isFocusable = true
                setOnClickListener { IdeTheme.setPalette(owner, theme) }
                addView(ImageView(context).apply {
                    background = shape(R.color.primary, 18).apply { setColor(color) }
                    if (theme == current || theme == IdeTheme.Palette.SYSTEM) {
                        setImageResource(if (theme == current) R.drawable.ic_check else R.drawable.ic_pref_theme)
                        imageTintList = ColorStateList.valueOf(if (ColorUtils.calculateLuminance(color) > 0.18)
                            android.graphics.Color.BLACK else android.graphics.Color.WHITE)
                        pad(5, 5)
                    }
                }, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER))
            }, 0, dp(48), 1f)
        }
        controlRow("主题色", R.drawable.ic_pref_theme, colors, 48 * themes.size)
    }

    private fun stepper(option: EditorOption) = with(ui) {
        val display = MaterialTextView(this).apply {
            textSize = 14f
            setTextColor(ideColor(R.color.ink))
            gravity = Gravity.CENTER
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        fun step(direction: Int) = MaterialButton(ui, null, MaterialR.attr.materialButtonOutlinedStyle).apply {
            text = if (direction < 0) "−" else "+"
            textSize = 20f
            minWidth = dp(48)
            minHeight = dp(48)
            pad(0, 0)
            contentDescription = (if (direction < 0) "减小" else "增大") + option.label
            setOnClickListener {
                draft.adjacent(option, direction)?.let { select(option, it) }
            }
            bind { isEnabled = draft.adjacent(option, direction) != null }
        }
        stack(true).apply {
            place(step(-1), dp(48))
            place(display, 0, WRAP, 1f)
            place(step(1), dp(48))
            bind { display.text = option.title(draft[option]) }
        }
    }

    fun option(option: EditorOption, icon: Int): View = with(ui) {
        if (option.choices.isEmpty()) return@with MaterialSwitch(this).apply {
            text = option.label
            textSize = 15f
            setTextColor(ideColor(R.color.ink))
            pad(12, 4)
            minimumHeight = dp(54)
            setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
            compoundDrawableTintList = ColorStateList.valueOf(ideColor(R.color.subtle))
            compoundDrawablePadding = dp(10)
            bind { isChecked = draft.enabled(option) }
            setOnCheckedChangeListener { _, checked -> select(option, if (checked) 1 else 0) }
        }
        if (option == EditorOption.WIDTH) {
            val common = listOf(2, 4, 8)
            val control = segments(option.label, listOf("2", "4", "8", "⋯"),
                { common.indexOf(draft[option]).takeIf { it >= 0 } ?: 3 }) { index, anchor ->
                if (index < common.size) select(option, common[index])
                else {
                    // Opening or cancelling the menu does not select a width.
                    update()
                    PopupMenu(this, anchor).apply {
                        for (value in option.choices) menu.add(0, value, value, option.title(value))
                        setOnMenuItemClickListener { select(option, it.itemId); true }
                        show()
                    }
                }
            }
            val more = control.getChildAt(3) as TextView
            bind {
                more.text = if (draft[option] in common) "⋯" else "${draft[option]}⌄"
                more.contentDescription = "更多 Tab 宽度，当前 ${option.title(draft[option])}"
            }
            return@with controlRow(option.label, icon, control, 192)
        }
        if (option == EditorOption.ADVICE) {
            val control = segments(option.label, option.choices.map(option::title),
                { option.choices.indexOf(draft[option]) }) { index, _ -> select(option, option.choices[index]) }
            return@with controlRow(option.label, icon, control, (246 * scale).toInt())
        }
        controlRow(option.label, icon, stepper(option), 96 + (82 * scale).toInt())
    }
}
