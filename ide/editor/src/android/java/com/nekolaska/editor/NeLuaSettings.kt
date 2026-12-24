package com.nekolaska.editor

import android.content.DialogInterface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.graphics.Rect
import android.widget.LinearLayout
import android.widget.EditText
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputLayout
import com.nekolaska.config.ProjectConfig
import com.nekolaska.layout.RuntimeProfile
import github.znzsofficial.neluaj.R
import java.util.function.Consumer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Native form over a validated buffer. The owner retains control of navigation, undo and save. */
class NeLuaSettings private constructor(
    private val draft: ProjectSettingsDraft?, val error: String?, val line: Int?, internal val offset: Int? = null
) {
    companion object {
        internal fun prepare(text: String): NeLuaSettings = try {
            NeLuaSettings(ProjectSettingsDraft(text), null, null)
        } catch (invalid: ProjectConfig.Invalid) {
            val issue = invalid.locate(text)
            NeLuaSettings(null, invalid.message, issue.line, issue.start)
        }
    }

    fun show(owner: ComponentActivity, apply: Consumer<SettingsEdit>) {
        if (draft == null) return
        if (owner.isFinishing || owner.isDestroyed) return
        val density = owner.resources.displayMetrics.density
        val inset = (6 * density).toInt()
        val builder = MaterialAlertDialogBuilder(owner)
            .setBackgroundInsetStart(inset).setBackgroundInsetEnd(inset)
            .setBackgroundInsetTop(inset).setBackgroundInsetBottom(inset)
        val form = LayoutInflater.from(builder.context).inflate(R.layout.nelua_settings, null)
        val dialog = builder.setTitle(R.string.nelua_settings_title).setView(form)
            .setNegativeButton(R.string.nelua_settings_source, null)
            .setPositiveButton(R.string.nelua_settings_apply, null)
            .show()
        val width = if (owner.resources.configuration.screenWidthDp > 640) (640 * density).toInt() else MATCH_PARENT
        dialog.window?.setLayout(width, MATCH_PARENT)
        val lifetime = object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) = dialog.dismiss()
        }
        owner.lifecycle.addObserver(lifetime)
        bind(owner, form, dialog.getButton(DialogInterface.BUTTON_POSITIVE), null, { dispose ->
            dialog.setOnDismissListener {
                owner.lifecycle.removeObserver(lifetime)
                dispose()
            }
        }) { change ->
            dialog.dismiss()
            if (change != null) apply.accept(change)
        }
    }

    internal fun bind(owner: ComponentActivity, form: View, confirm: View, saved: android.os.Bundle?,
                      cleanup: (() -> Unit) -> Unit, accept: (SettingsEdit?) -> Unit): (android.os.Bundle) -> Unit {
        val model = requireNotNull(draft)
        fun restored(key: String, fallback: Map<String, String>): Map<String, String> =
            saved?.getBundle(key)?.let { values -> values.keySet().associateWith { values.getString(it).orEmpty() } } ?: fallback
        val initial = model.initial.copy(pages = restored("pages", model.initial.pages),
            endpoints = restored("endpoints", model.initial.endpoints),
            permissions = saved?.getStringArrayList("grants")?.toSet() ?: model.initial.permissions)
        val links = ProjectSettingsLinks(form.findViewById(R.id.nelua_links), initial)
        val sections = ProjectSettingsSections(form, initial.permissions, links::show)
        val tabs = form.findViewById<com.google.android.material.tabs.TabLayout>(R.id.nelua_settings_tabs)
        saved?.let { tabs.getTabAt(it.getInt("tab"))?.select() }
        val boxes = mutableMapOf<String, TextInputLayout>()
        fun field(key: String, id: Int, value: String): EditText {
            val box = form.findViewById<TextInputLayout>(id)
            boxes[key] = box
            return requireNotNull(box.editText).apply {
                setText(value)
                doAfterTextChanged { if (box.error != null) box.error = null }
            }
        }
        val name = field("appName", R.id.nelua_name_box, model.initial.name)
        val pkg = field("packageName", R.id.nelua_package_box, model.initial.packageName)
        val version = field("versionName", R.id.nelua_version_box, model.initial.version)
        val code = field("versionCode", R.id.nelua_code_box, model.initial.code)
        val icon = field("icon", R.id.nelua_icon_box, model.initial.icon)
        val minSdk = field("minSdk", R.id.nelua_min_sdk_box, model.initial.minSdk.toString())
        val targetSdk = field("targetSdk", R.id.nelua_target_sdk_box, model.initial.targetSdk.toString())
        val edge = form.findViewById<MaterialSwitch>(R.id.nelua_edge_to_edge)
        edge.isChecked = model.initial.edgeToEdge
        val directions = mapOf(R.id.nelua_system to "system", R.id.nelua_portrait to "portrait",
            R.id.nelua_landscape to "landscape")
        val orientation = form.findViewById<MaterialButtonToggleGroup>(R.id.nelua_orientation)
        orientation.check(directions.entries.single { it.value == model.initial.orientation }.key)
        orientation.stackWhenNarrow(270)
        val profiles = mapOf(R.id.nelua_lite to RuntimeProfile.LITE,
            R.id.nelua_androidx to RuntimeProfile.ANDROIDX, R.id.nelua_material to RuntimeProfile.MATERIAL)
        val runtime = form.findViewById<MaterialButtonToggleGroup>(R.id.nelua_runtime)
        runtime.check(profiles.entries.single { it.value == model.initial.runtime }.key)
        runtime.stackWhenNarrow(270)
        form.findViewById<LinearLayout>(R.id.nelua_version_row).stackWhenNarrow(248)
        form.findViewById<LinearLayout>(R.id.nelua_sdk_row).stackWhenNarrow(248)
        val mode = form.findViewById<android.widget.RadioGroup>(R.id.nelua_page_mode)
        mode.check(when {
            model.initial.experimentalSyncUi -> R.id.nelua_sync_ui
            model.initial.trustedJava -> R.id.nelua_trusted_java
            else -> R.id.nelua_page_plain
        })
        val strategy = form.findViewById<android.widget.RadioGroup>(R.id.nelua_strategy)
        strategy.check(when (model.modules) {
            ProjectSettingsDraft.Modules.AUTOMATIC -> R.id.nelua_auto
            ProjectSettingsDraft.Modules.VM_ONLY -> R.id.nelua_vm
            ProjectSettingsDraft.Modules.EXPLICIT -> R.id.nelua_explicit
        })
        val modules = field("jvmModules", R.id.nelua_modules_box, model.initial.jvmModules.orEmpty().joinToString("\n"))
        val compilation = form.findViewById<TextView>(R.id.nelua_compilation)
        val entry = form.findViewById<TextView>(R.id.nelua_page_entry)
        fun updateEntry() {
            val native = mode.checkedRadioButtonId == R.id.nelua_sync_ui
            val explicit = strategy.checkedRadioButtonId == R.id.nelua_explicit
            entry.setText(if (native) R.string.nelua_settings_entry_native
                else R.string.nelua_settings_entry_task)
            mode.findViewById<View>(R.id.nelua_sync_ui).isEnabled = !explicit
            strategy.findViewById<View>(R.id.nelua_explicit).isEnabled = !native
            boxes.getValue("jvmModules").visibility = if (explicit) View.VISIBLE else View.GONE
            compilation.setText(when (strategy.checkedRadioButtonId) {
                R.id.nelua_explicit -> R.string.nelua_settings_modules_explicit
                R.id.nelua_vm -> R.string.nelua_settings_modules_vm
                else -> R.string.nelua_settings_modules_auto
            })
        }
        mode.setOnCheckedChangeListener { _, _ -> updateEntry() }
        strategy.setOnCheckedChangeListener { _, _ -> updateEntry() }
        updateEntry()
        val problem = form.findViewById<TextView>(R.id.nelua_settings_error)
        // Zero cannot be a valid SDK. Keep range checks and field errors in ProjectConfig.
        fun fields() = ProjectSettingsDraft.Fields(
            name = name.text.toString(), packageName = pkg.text.toString(),
            version = version.text.toString(), code = code.text.toString(), permissions = sections.permissions,
            icon = icon.text.toString().trim(), runtime = profiles.getValue(runtime.checkedButtonId),
            trustedJava = mode.checkedRadioButtonId == R.id.nelua_trusted_java || mode.checkedRadioButtonId == R.id.nelua_sync_ui,
            experimentalSyncUi = mode.checkedRadioButtonId == R.id.nelua_sync_ui,
            minSdk = minSdk.text.toString().toIntOrNull() ?: 0,
            targetSdk = targetSdk.text.toString().toIntOrNull() ?: 0,
            orientation = directions.getValue(orientation.checkedButtonId), edgeToEdge = edge.isChecked,
            pages = links.pages.toMap(), endpoints = links.endpoints.toMap(),
            jvmModules = when (strategy.checkedRadioButtonId) {
                R.id.nelua_auto -> null
                R.id.nelua_vm -> emptyList()
                else -> modules.text.toString().lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            })

        var pending: Job? = null
        cleanup {
            pending?.cancel()
            links.dismiss()
        }
        confirm.setOnClickListener {
            val input = fields()
            if (strategy.checkedRadioButtonId == R.id.nelua_explicit && input.jvmModules.isNullOrEmpty()) {
                sections.reveal("jvmModules")
                boxes.getValue("jvmModules").error = owner.getString(R.string.nelua_settings_need_module)
                modules.requestFocus()
                return@setOnClickListener
            }
            confirm.isEnabled = false
            problem.visibility = View.GONE
            boxes.values.forEach { if (it.error != null) it.error = null }
            pending = owner.lifecycleScope.launch {
                try {
                    val change = withContext(Dispatchers.Default) { model.edit(input) }
                    if (!owner.isFinishing && !owner.isDestroyed && fields() == input) {
                        accept(change)
                    }
                } catch (invalid: ProjectConfig.Invalid) {
                    if (!owner.isFinishing && !owner.isDestroyed && fields() == input) {
                        sections.reveal(invalid.field())
                        val box = invalid.field()?.let(boxes::get)
                        val target = if (box == null) {
                            problem.text = invalid.message
                            problem.visibility = View.VISIBLE
                            problem
                        } else {
                            box.error = invalid.message
                            box.editText?.requestFocus()
                            box
                        }
                        target.post { target.requestRectangleOnScreen(Rect(0, 0, target.width, target.height)) }
                    }
                } finally {
                    confirm.isEnabled = true
                }
            }
        }
        return { state ->
            state.putInt("tab", tabs.selectedTabPosition)
            state.putStringArrayList("grants", ArrayList(sections.permissions))
            state.putBundle("pages", android.os.Bundle().apply { links.pages.forEach { (k,v) -> putString(k,v) } })
            state.putBundle("endpoints", android.os.Bundle().apply { links.endpoints.forEach { (k,v) -> putString(k,v) } })
        }
    }
}

/** Use the actual content width after dialog insets and font scaling, including split-screen. */
private fun LinearLayout.stackWhenNarrow(minimumDp: Int) {
    val limit = minimumDp * resources.displayMetrics.density * resources.configuration.fontScale.coerceAtLeast(1f)
    addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
        val stack = right - left < limit
        val next = if (stack) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        if (orientation != next) {
            orientation = next
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                val params = child.layoutParams as LinearLayout.LayoutParams
                params.width = if (stack) LinearLayout.LayoutParams.MATCH_PARENT else 0
                params.weight = if (stack) 0f else 1f
                child.layoutParams = params
            }
        }
    }
}
