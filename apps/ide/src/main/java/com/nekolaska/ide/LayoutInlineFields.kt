package com.nekolaska.ide

import android.content.res.ColorStateList
import android.graphics.Color
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.textfield.TextInputEditText
import com.nekolaska.layout.LayoutSpec.Property
import github.znzsofficial.neluaj.R

/** Editors stay mounted during validation, preserving the IME selection and composing text. */
internal class LayoutInlineFields(
    private val screen: EditorActivity,
    private val draft: LayoutDraft,
    private val input: (Property, String) -> Unit,
    private val resource: (Property) -> Unit
) {
    private val errors = mutableMapOf<Property, TextView>()
    private val groups = linkedMapOf(
        "内容" to listOf(Property.text, Property.hint, Property.textSize, Property.textColor,
            Property.src, Property.scale, Property.bold, Property.checked, Property.singleLine),
        "布局" to listOf(Property.padding, Property.gap, Property.width, Property.height, Property.weight),
        "外观与交互" to listOf(Property.background, Property.style, Property.enabled),
        "标识与描述" to listOf(Property.id, Property.description)
    )
    private val availableTypes = draft.session.model.catalog?.references().orEmpty()
        .mapNotNull { Property.referenceType(it) }.toSet()

    fun content(): View = with(screen) {
        val node = draft.session.selected
        val config = resources.configuration
        val scale = config.fontScale.coerceAtLeast(1f)
        val labelWidth = ((config.screenWidthDp - 32) * .32f).toInt().coerceIn(88, 126)
        val narrow = config.screenWidthDp - 32 - labelWidth < 144 + 76 * scale || scale > 1.25f
        errors.clear()
        stack().apply {
            val titles = mutableMapOf<Property, String>()
            val ordered = groups.flatMap { (title, keys) ->
                keys.filter { it in node.properties }.also { group ->
                    group.firstOrNull()?.let { titles[it] = title }
                }
            }
            for (key in ordered + (node.properties - ordered.toSet())) {
                if (childCount > 0) titles[key]?.let { title ->
                    place(label(title, 13, R.color.primary, true).apply {
                        setPaddingRelative(0, dp(14), 0, dp(4))
                    })
                }
                val value = draft.pending[key] ?: node.values[key.name].orEmpty()
                val name = LayoutFields.name(key)
                val field = stack(true).apply {
                    background = shape(R.color.base, 8).apply { setStroke(dp(1), ideColor(R.color.line)) }
                    clipToOutline = true
                    if (key.accepts(true) || key == Property.scale) choices(key, value)
                    else editor(key, name, value)
                }
                place(stack(!narrow).apply {
                    pad(0, 4)
                    val title = label(name, 15).apply {
                        tooltipText = key.name
                        setPaddingRelative(0, 0, dp(8), 0)
                    }
                    if (narrow) {
                        title.pad(0, 4)
                        place(title)
                        place(field)
                    } else {
                        place(title, dp(labelWidth))
                        place(field, 0, WRAP, 1f)
                    }
                })
                val warning = label("", 13, R.color.error_ink).apply {
                    visibility = View.GONE
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                    pad(0, 4)
                }
                errors[key] = warning
                place(warning)
            }
        }
    }

    fun error(key: Property?, message: String?) {
        for ((field, warning) in errors) {
            val show = key == field && !message.isNullOrEmpty()
            warning.text = if (show) message else ""
            warning.visibility = if (show) View.VISIBLE else View.GONE
        }
    }

    private fun LinearLayout.choices(key: Property, initial: String) = with(screen) {
        val buttons = mutableMapOf<String, TextView>()
        fun select(value: String) {
            for ((option, button) in buttons) {
                button.isSelected = value == option
                button.setTextColor(ideColor(if (button.isSelected) R.color.primary else R.color.subtle))
                button.backgroundTintList = ColorStateList.valueOf(
                    if (button.isSelected) ideColor(R.color.muted) else Color.TRANSPARENT)
                button.text = (if (button.isSelected) "✓ " else "") + button.tag
            }
        }
        pad(2, 2)
        for (choice in LayoutFields.choices(key)) {
            val title = when (choice) {
                "true" -> "是"
                "false" -> "否"
                "fit" -> "适应"
                "crop" -> "裁剪"
                "center" -> "居中"
                else -> choice
            }
            val button = textAction(title) { select(choice); input(key, choice) }
            button.tag = title
            button.pad(2, 0)
            button.contentDescription = "${LayoutFields.name(key)}设为$title"
            buttons[choice] = button
            place(button, 0, WRAP, 1f)
        }
        select(initial)
    }

    private fun LinearLayout.editor(key: Property, name: String, value: String) = with(screen) {
        val type = key.resourceType()
        val numeric = type == "dimen" || key == Property.weight
        val swatch = if (type == "color") View(screen) else null
        val container = this@editor
        val field = TextInputEditText(screen).apply {
            background = null
            textSize = 15f
            minimumHeight = dp(48)
            setTextColor(ideColor(R.color.ink))
            setHintTextColor(ideColor(R.color.subtle))
            contentDescription = name
            hint = when (key) {
                Property.text, Property.hint, Property.description -> "输入$name"
                Property.textColor, Property.background -> "#RRGGBB"
                Property.id -> "控件 ID"
                Property.width, Property.height -> "wrap / match"
                else -> if (numeric) "默认" else key.detail
            }
            tooltipText = LayoutFields.hint(key)
            if (type == "string") {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                maxLines = 4
            } else {
                setSingleLine()
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                // Request a number keyboard without filtering pasted resource names.
                if (numeric && key != Property.width && key != Property.height &&
                    Property.referenceType(value) == null) setRawInputType(InputType.TYPE_CLASS_NUMBER)
            }
            if (numeric) {
                gravity = Gravity.CENTER
                minimumWidth = dp(48)
            }
            pad(if (numeric) 2 else 10, 6)
            setText(value)
            setOnFocusChangeListener { _, focused ->
                container.background = shape(if (focused) R.color.paper else R.color.base, 8).apply {
                    setStroke(dp(if (focused) 2 else 1), ideColor(if (focused) R.color.primary else R.color.line))
                }
            }
        }
        val stepBase = if (key == Property.textSize) 14 else 0
        fun step(delta: Int): TextView =
            textAction(if (delta > 0) "+" else "−") {
                val raw = field.text.toString().trim()
                val number = raw.toIntOrNull()
                if (number == null && raw.isNotEmpty()) {
                    note("请先输入数值，或使用资源选择")
                } else {
                    val next = (number ?: stepBase) + delta
                    if (key.accepts(next)) {
                        field.setText(next.toString())
                        field.setSelection(field.length())
                    } else note(key.detail)
                }
            }.apply {
                textSize = 21f
                contentDescription = (if (delta > 0) "增加" else "减少") + name
            }
        fun divider() = View(screen).apply { setBackgroundColor(ideColor(R.color.line)) }
        val minus = if (numeric) step(-1) else null
        val plus = if (numeric) step(1) else null
        val left = if (numeric) divider() else null
        val right = if (numeric) divider() else null
        minus?.let { place(it, dp(48)) }
        left?.let { place(it, dp(1), dp(24)) }
        if (swatch != null) addView(swatch, LinearLayout.LayoutParams(dp(24), dp(24)).apply {
            marginStart = dp(10)
        })
        val unit = key.resourceUnit()?.let { label(it, 13, R.color.subtle) }
        if (numeric) place(stack(true).apply {
            gravity = Gravity.CENTER
            place(field, WRAP)
            unit?.let { place(it, WRAP) }
            setOnClickListener { field.requestFocus(); field.performClick() }
        }, 0, WRAP, 1f) else place(field, 0, WRAP, 1f)
        right?.let { place(it, dp(1), dp(24)) }
        plus?.let { place(it, dp(48)) }
        if (type != null && type in availableTypes) place(iconButton(R.drawable.ic_folder, "为$name 选择资源", R.color.subtle) {
            resource(key)
        }, dp(48), dp(48))
        fun adornments(text: String) {
            if (numeric) {
                val amount = text.trim().toIntOrNull()
                unit?.visibility = if (amount == null) View.GONE else View.VISIBLE
                val visible = if (amount != null || text.isBlank()) View.VISIBLE else View.GONE
                for (part in listOfNotNull(minus, plus, left, right)) part.visibility = visible
                val current = amount ?: stepBase
                minus?.isEnabled = key.accepts(current - 1)
                plus?.isEnabled = key.accepts(current + 1)
            }
            if (swatch == null) return
            val raw = text.trim()
            swatch.background = shape(R.color.muted, 6).apply {
                if (key.accepts(raw)) setColor(Color.parseColor(raw))
                setStroke(dp(1), ideColor(R.color.line))
            }
        }
        adornments(value)
        field.doAfterTextChanged {
            val raw = it.toString()
            adornments(raw)
            input(key, raw)
        }
        Unit
    }
}
