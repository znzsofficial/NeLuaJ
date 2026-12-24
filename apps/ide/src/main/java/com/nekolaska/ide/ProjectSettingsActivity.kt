package com.nekolaska.ide

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import com.nekolaska.editor.NeLuaSettings
import github.znzsofficial.neluaj.R

/** Edit a frozen document. Only the originating editor can accept or save the result. */
class ProjectSettingsActivity : AppCompatActivity() {
    private var release: (() -> Unit)? = null
    private var saveForm: ((Bundle) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        IdeTheme.apply(this)
        super.onCreate(savedInstanceState)
        val source = intent.getStringExtra("source") ?: return finish()
        val settings = NeLuaSettings.prepare(source)
        if (settings.error != null) return finish()
        val page = stack().apply {
            fitContent(this)
            setBackgroundColor(ideColor(R.color.base))
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val width = if (windowTier() == WindowTier.EXPANDED) dp(700) else FILL
        val applyButton = primary(getString(R.string.nelua_settings_apply_short), R.drawable.ic_check) {}
        val header = stack(true).apply {
            gravity = Gravity.CENTER_VERTICAL
            pad(6, 6)
            place(iconButton(R.drawable.ic_back, getString(R.string.nelua_settings_back)) { finish() }, dp(48), dp(48))
            place(stack().apply {
                place(label(getString(R.string.nelua_settings_title), IdeSize.TITLE, bold = true).oneLine())
                place(label(intent.getStringExtra("title").orEmpty(), 12, R.color.subtle).oneLine())
            }, 0, WRAP, 1f)
            place(applyButton, WRAP, dp(50))
        }
        page.place(header, width, WRAP)
        val form = layoutInflater.inflate(R.layout.nelua_settings, page, false)
        for (id in listOf(R.id.nelua_tab_app, R.id.nelua_tab_runtime, R.id.nelua_tab_permissions, R.id.nelua_tab_links)) {
            val scroll = form.findViewById<ScrollView>(id)
            scroll.setPadding(dp(12), dp(12), dp(12), dp(24))
            scroll.getChildAt(0).apply {
                background = shape(R.color.paper, IdeSize.CARD)
                setPadding(dp(16), dp(12), dp(16), dp(20))
            }
        }
        page.place(form, width, 0, 1f)
        setContentView(page)
        saveForm = settings.bind(this, form, applyButton, savedInstanceState, { release = it }) { change ->
            if (change != null) {
                val edited = source.replaceRange(change.start, change.start + change.length, change.replacement)
                setResult(RESULT_OK, Intent().putExtra("source", source).putExtra("edited", edited))
            }
            finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        saveForm?.invoke(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        release?.invoke()
        super.onDestroy()
    }
}
