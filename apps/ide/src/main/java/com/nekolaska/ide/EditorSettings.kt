package com.nekolaska.ide

import android.content.Context
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nekolaska.ide.EditorOption.*
import github.znzsofficial.neluaj.R

/** A dialog edits its own draft. Neither preview nor reset touches the live document. */
internal class EditorSettings(private val owner: AppCompatActivity) {
    private val prefs = owner.getSharedPreferences("editor", Context.MODE_PRIVATE)
    private var current = EditorOptions(prefs.all)
    val symbols get() = current.enabled(SYMBOLS)
    val tabs get() = current.enabled(TABS)

    fun applyToPane(target: DebugSourcePane? = null) = with(current) {
        val pane = target ?: (owner as? EditorActivity)?.pane ?: return@with
        pane.setTextSize(get(SIZE).toFloat())
        pane.applySoraIndent(get(WIDTH), tabs, enabled(GUIDES), enabled(BRACKETS))
        pane.applySoraPreferences(enabled(NUMBERS), enabled(CURRENT), enabled(ANIMATE), IdeTheme.editorAccent(owner))
        pane.applySoraMotion(enabled(FLING), enabled(OVERSCROLL), enabled(SCALE), get(SPACING), get(CURSOR), get(BLINK))
        pane.applySoraAssistance(get(DELAY), get(ADVICE))
        pane.setAutomaticCompletionEnabled(enabled(AUTO_COMPLETION))
        pane.setShowWhitespace(enabled(SPACES))
        pane.setWordwrap(enabled(EditorOption.WRAP))
        IdeTheme.applyEditor(owner, pane)
    }

    fun draft() = EditorOptions(prefs.all)

    fun save(draft: EditorOptions) {
        val next = prefs.edit()
        for (option in EditorOption.values()) {
            if (option.choices.isEmpty()) next.putBoolean(option.key, draft.enabled(option))
            else next.putInt(option.key, draft[option])
        }
        next.putBoolean("suggest", draft.enabled(ADVICE)).apply()
        current = draft
        applyToPane()
    }

    fun show(applied: () -> Unit) {
        val dialog = MaterialAlertDialogBuilder(owner).setTitle("编辑器设置")
        val draft = draft()
        dialog.setView(ScrollView(dialog.context).apply { addView(controls(context, draft)) })
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("应用") { _, _ -> save(draft); applied() }
            .show()
    }

    private fun controls(context: Context, draft: EditorOptions): View {
        val body = context.stack().apply { pad(16, 4) }
        val controls = SettingsControls(context, draft, dialog = true)
        body.place(controls.preview())
        for (group in EditorGroup.entries) {
            body.place(context.stack(true).apply {
                place(context.label(group.title, 15, R.color.primary, true), 0, WRAP, 1f)
                place(context.textAction("重置") {
                    draft.reset(group)
                    controls.update()
                }.apply { contentDescription = "重置${group.title}" }, WRAP)
            })
            val rows = EditorOption.entries.filter { it.group == group }.map { controls.option(it, it.icon()) }
            body.place(controls.section(rows))
        }
        return body
    }
}
