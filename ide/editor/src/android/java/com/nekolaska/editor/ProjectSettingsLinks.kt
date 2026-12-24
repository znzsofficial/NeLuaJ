package com.nekolaska.editor

import android.content.DialogInterface
import android.text.TextUtils
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import github.znzsofficial.neluaj.R
import com.google.android.material.R as MaterialR

/** Keep keys separate from values. Route names and HTTPS query strings can both contain '='. */
internal class ProjectSettingsLinks(private val host: LinearLayout, initial: ProjectSettingsDraft.Fields) {
    val pages = initial.pages.toMutableMap()
    val endpoints = initial.endpoints.toMutableMap()
    private val context = host.context
    private val inset = (16 * context.resources.displayMetrics.density).toInt()
    private var editor: DialogInterface? = null

    fun show() {
        if (host.childCount != 0) return
        section(pages, R.string.nelua_settings_pages, R.string.nelua_settings_module)
        section(endpoints, R.string.nelua_settings_endpoints, R.string.nelua_settings_https)
    }

    fun dismiss() { editor?.dismiss() }

    private fun section(entries: MutableMap<String, String>, title: Int, hint: Int) {
        host.addView(TextView(context).apply {
            setPadding(0, inset, 0, 0)
            setTextAppearance(MaterialR.style.TextAppearance_Material3_TitleSmall)
            setText(title)
        })
        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        host.addView(rows)
        val add = MaterialButton(context, null, MaterialR.attr.materialButtonOutlinedStyle).apply {
            setText(R.string.nelua_settings_add)
        }
        host.addView(add)
        fun refresh() {
            rows.removeAllViews()
            for ((key, value) in entries) {
                rows.addView(MaterialButton(context, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
                    text = "$key\n$value"
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    isAllCaps = false
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setOnClickListener { edit(entries, key, title, hint, ::refresh) }
                })
            }
            add.isEnabled = entries.size < 128
        }
        add.setOnClickListener { edit(entries, null, title, hint, ::refresh) }
        refresh()
    }

    private fun edit(entries: MutableMap<String, String>, key: String?, title: Int, hint: Int, update: () -> Unit) {
        val builder = MaterialAlertDialogBuilder(context)
        val fields = LinearLayout(builder.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(inset, inset, inset, 0)
        }
        fun field(label: Int, initial: String): TextInputEditText {
            val box = TextInputLayout(builder.context).apply { this.hint = context.getString(label) }
            fields.addView(box)
            return TextInputEditText(box.context).apply {
                setSingleLine(true)
                // Some Android releases impose a 500-character single-line limit.
                // Preserve existing long URLs and let ProjectConfig enforce each limit.
                filters = emptyArray()
                setText(initial)
                box.addView(this)
            }
        }
        val name = field(R.string.nelua_settings_key, key.orEmpty())
        val value = field(hint, key?.let(entries::get).orEmpty())
        builder.setTitle(title).setView(fields).setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null)
        if (key != null) builder.setNeutralButton(R.string.nelua_settings_remove) { _, _ ->
            entries.remove(key)
            update()
        }
        val dialog = builder.show()
        editor = dialog
        dialog.setOnDismissListener { if (editor === dialog) editor = null }
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val next = name.text.toString()
            if (next.isBlank() || next != key && next in entries) {
                name.error = context.getString(R.string.nelua_settings_unique)
                name.requestFocus()
            } else if (value.text.isNullOrBlank()) {
                value.error = context.getString(hint)
                value.requestFocus()
            } else {
                if (key != null && key != next) entries.remove(key)
                entries[next] = value.text.toString()
                update()
                dialog.dismiss()
            }
        }
    }
}
