package com.nekolaska.ide

import android.content.Context
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.RadioGroup
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ContextThemeWrapper
import com.google.android.material.color.DynamicColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.radiobutton.MaterialRadioButton
import com.nekolaska.ide.IdeTheme.Palette
import github.znzsofficial.neluaj.R

/** Only the small sample changes while the dialog is open, including on reset. */
internal class ThemePicker(
    private val activity: AppCompatActivity,
    private var palette: Palette,
    private var code: EditorPalette,
    private val editorOnly: Boolean
) {
    private val builder = MaterialAlertDialogBuilder(activity)
    private val ui = builder.context
    private val dynamic = DynamicColors.isDynamicColorAvailable()
    private val choices = IdeTheme.palettes()
    private val themes = RadioGroup(ui)
    private val editors = RadioGroup(ui)
    private val filename = ui.label("main.lua", 13, bold = true).apply { pad(14, 8) }
    private val sample = ui.label("", 13).apply { typeface = Typeface.MONOSPACE; pad(14, 10) }
    private val panel = ui.settingsCard(ui.stack().apply { place(filename); place(sample) })
    private var reset = false

    private fun themed(choice: Palette): Context =
        if (choice == Palette.SYSTEM) DynamicColors.wrapContextIfAvailable(activity)
        else ContextThemeWrapper(activity, choice.style)

    private fun RadioGroup.option(title: String, color: Int, select: () -> Unit) {
        val button = MaterialRadioButton(ui).apply {
            id = View.generateViewId()
            text = title
            textSize = 15f
            minHeight = ui.dp(48)
            setTextColor(ui.ideColor(R.color.ink))
            buttonTintList = ColorStateList.valueOf(color)
            setOnCheckedChangeListener { _, checked -> if (checked) select() }
        }
        addView(button, FILL, WRAP)
    }

    private fun preview() {
        val theme = themed(palette)
        val colors = code.colors(theme)
        filename.setTextColor(theme.ideColor(R.color.primary))
        filename.setBackgroundColor(theme.ideColor(R.color.muted))
        panel.setCardBackgroundColor(colors.paper)
        panel.setStrokeColor(theme.ideColor(R.color.line))
        sample.setTextColor(colors.ink)
        sample.text = SpannableStringBuilder().apply {
            fun token(value: String, color: Int) {
                val start = length
                append(value)
                setSpan(ForegroundColorSpan(color), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            token("-- NeLua\n", colors.comment)
            token("local ", colors.keyword)
            append("n = ")
            token("42\n", colors.number)
            token("print", colors.accent)
            append("(")
            token("\"你好\"", colors.string)
            append(", n)")
        }
        val linked = editors.getChildAt(EditorPalette.THEME.ordinal) as? MaterialRadioButton
        linked?.buttonTintList = ColorStateList.valueOf(theme.ideColor(R.color.primary))
    }

    private fun checkChoices() {
        if (!editorOnly) themes.check(themes.getChildAt(choices.indexOf(palette)).id)
        editors.check(editors.getChildAt(code.ordinal).id)
        preview()
    }

    fun show(applyChoice: (Palette, EditorPalette, Boolean) -> Unit) {
        val content = ui.stack().apply { pad(22, 8) }
        if (!editorOnly) {
            content.place(ui.label("界面主题", 13, R.color.subtle, true))
            for (choice in choices) themes.option(choice.label, IdeTheme.swatch(activity, choice)) {
                palette = choice
                reset = false
                preview()
            }
            content.place(themes)
        }
        content.place(panel)
        if (!editorOnly) content.place(ui.label("代码配色", 13, R.color.subtle, true).apply { pad(0, 8) })
        for (choice in EditorPalette.entries) editors.option(choice.label, choice.colors(ui).accent) {
            code = choice
            preview()
        }
        content.place(editors)
        checkChoices()
        val dialog = builder.setTitle(if (editorOnly) "编辑器配色" else "主题与配色")
            .setView(ScrollView(ui).apply { addView(content) })
            .setNeutralButton("重置", null)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("应用") { _, _ -> applyChoice(palette, code, reset) }
            .show()
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
            if (!editorOnly) palette = IdeTheme.resolve(null, dynamic)
            code = EditorPalette.THEME
            checkChoices()
            reset = true
        }
    }
}
