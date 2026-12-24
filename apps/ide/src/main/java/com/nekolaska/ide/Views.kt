package com.nekolaska.ide

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.R as MaterialR
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textview.MaterialTextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import github.znzsofficial.neluaj.R
import kotlin.math.roundToInt

internal const val FILL = ViewGroup.LayoutParams.MATCH_PARENT
internal const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
internal fun Context.dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()
internal fun Context.shape(color: Int, radius: Int = 14) = GradientDrawable().apply {
    setColor(ideColor(color))
    cornerRadius = dp(radius).toFloat()
}
internal fun Context.stack(horizontal: Boolean = false) = LinearLayout(this).apply {
    orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
    if (horizontal) gravity = Gravity.CENTER_VERTICAL
}
internal fun LinearLayout.place(view: View, width: Int = FILL, height: Int = WRAP, weight: Float = 0f) =
    addView(view, LinearLayout.LayoutParams(width, height, weight))

internal fun View.pad(x: Int, y: Int) = setPadding(context.dp(x), context.dp(y), context.dp(x), context.dp(y))
internal fun Context.label(value: String, sp: Int = 14, color: Int = R.color.ink, bold: Boolean = false) =
    MaterialTextView(this).apply {
        text = value
        textSize = sp.toFloat()
        setTextColor(ideColor(color))
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
internal fun TextView.oneLine() = apply {
    setSingleLine()
    ellipsize = TextUtils.TruncateAt.END
}
internal fun View.ripple() {
    val attr = TypedValue()
    if (context.theme.resolveAttribute(android.R.attr.selectableItemBackground, attr, true))
        setBackgroundResource(attr.resourceId)
}
internal fun Context.iconButton(icon: Int, title: String, color: Int = R.color.ink,
                                filled: Boolean = false, click: () -> Unit) =
    MaterialButton(this, null, if (filled) MaterialR.attr.materialIconButtonFilledStyle
        else MaterialR.attr.materialIconButtonStyle).apply {
        setIconResource(icon)
        iconTint = ColorStateList.valueOf(ideColor(color))
        iconSize = dp(24)
        iconPadding = 0
        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        minWidth = dp(48)
        minHeight = dp(48)
        pad(0, 0)
        contentDescription = title
        tooltipText = title
        setOnClickListener { click() }
    }

internal fun Context.textAction(title: String, click: () -> Unit) =
    MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
        text = title
        isAllCaps = false
        minWidth = dp(48)
        minHeight = dp(48)
        textSize = 14f
        letterSpacing = 0f
        pad(8, 0)
        setOnClickListener { click() }
    }

/** Compact one-line field for a search row. Forms with validation use TextInputLayout. */
internal fun Context.inlineInput(placeholder: String) = TextInputEditText(this).apply {
    hint = placeholder
    setSingleLine()
    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    textSize = 14f
    minimumHeight = dp(48)
    setTextColor(ideColor(R.color.ink))
    setHintTextColor(ideColor(R.color.subtle))
    background = shape(R.color.muted, 12)
    pad(12, 0)
}

/** A single filter stays checked even when the selected chip is tapped again. */
internal fun <T> Context.filterStrip(
    options: List<T>, selected: T, label: (T) -> String, choose: (T) -> Unit
): HorizontalScrollView {
    val group = ChipGroup(this).apply {
        isSingleLine = true
        isSingleSelection = true
        isSelectionRequired = true
        pad(16, 0)
    }
    val chips = options.map { option ->
        Chip(this).apply {
            id = View.generateViewId()
            isCheckable = true
            text = label(option)
            group.addView(this)
        }
    }
    val active = chips[options.indexOf(selected)]
    group.check(active.id)
    group.setOnCheckedStateChangeListener { _, ids ->
        val index = chips.indexOfFirst { it.id == ids.firstOrNull() }
        if (index >= 0) choose(options[index])
    }
    return HorizontalScrollView(this).apply {
        addView(group)
        post { scrollTo((active.left - (width - active.width) / 2).coerceAtLeast(0), 0) }
    }
}

internal fun Context.busyIndicator(height: Int) = LinearProgressIndicator(this).apply {
    trackThickness = dp(height)
    isIndeterminate = true
    visibility = View.INVISIBLE
}

internal fun Context.primary(title: String, icon: Int, click: () -> Unit) = MaterialButton(this).apply {
    text = title
    isAllCaps = false
    setIconResource(icon)
    setOnClickListener { click() }
}
internal fun Context.note(value: String) = Toast.makeText(this, value, Toast.LENGTH_SHORT).show()
internal fun AppCompatActivity.message(title: String, detail: String) {
    if (!isFinishing && !isDestroyed)
        MaterialAlertDialogBuilder(this).setTitle(title).setMessage(detail)
            .setPositiveButton(android.R.string.ok, null).show()
}

internal fun Throwable.summary() = (message?.takeIf { it.isNotBlank() } ?: javaClass.simpleName).take(600)
internal data class Input(val label: String, val value: String = "", val number: Boolean = false,
                          val preserveSpaces: Boolean = false)

/** Keep fields and validation feedback in the same dialog on submission failure. */
internal class Form(owner: AppCompatActivity, title: String, action: String, description: String,
                    fields: List<Input>, submit: (Form, List<String>) -> Unit) {
    private val panel = MaterialAlertDialogBuilder(owner)
    private val context = panel.context
    private val body = context.stack().apply { pad(22, 8) }
    private val boxes = mutableListOf<TextInputEditText>()
    private val issue = context.label("", 13, R.color.error_ink)
    private val dialog: AlertDialog

    init {
        if (description.isNotBlank())
            body.place(context.label(description, 14, R.color.subtle).apply { pad(0, 8) })
        for (field in fields) {
            val group = TextInputLayout(context).apply {
                boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
                hint = field.label
            }
            val input = TextInputEditText(context).apply {
                setSingleLine()
                inputType = if (field.number) InputType.TYPE_CLASS_NUMBER
                    else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                setText(field.value)
                setSelection(length())
            }
            group.addView(input, FILL, WRAP)
            boxes.add(input)
            body.place(group.apply { pad(0, 5) })
        }
        body.place(issue.apply { visibility = View.GONE })
        dialog = panel.setTitle(title).setView(ScrollView(context).apply { addView(body) })
            .setPositiveButton(action, null).setNegativeButton(android.R.string.cancel, null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                submit(this, boxes.mapIndexed { i, box ->
                    val value = box.text.toString()
                    if (fields[i].preserveSpaces) value else value.trim()
                })
            }
        }
        dialog.show()
    }

    fun busy(working: Boolean) {
        for (box in boxes) box.isEnabled = !working
        for (id in intArrayOf(AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_POSITIVE))
            dialog.getButton(id).isEnabled = !working
        dialog.setCancelable(!working)
        issue.visibility = View.GONE
    }
    fun error(text: String) {
        busy(false)
        issue.text = text
        issue.visibility = View.VISIBLE
        issue.post { issue.requestRectangleOnScreen(android.graphics.Rect(0, 0, issue.width, issue.height)) }
    }
    fun close() = dialog.dismiss()
}
