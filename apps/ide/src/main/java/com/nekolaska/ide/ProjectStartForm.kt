package com.nekolaska.ide

import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputLayout
import com.nekolaska.data.InitConfigContract
import com.nekolaska.home.NeLuaTemplate.Preset
import com.nekolaska.home.ProjectTree
import com.nekolaska.layout.RuntimeProfile
import github.znzsofficial.neluaj.R

/** Creation has its own page. The shorter ZIP flow shares its fields and validation. */
internal class ProjectStartForm(private val owner: AppCompatActivity, private val shared: Boolean) {
    private val panel = MaterialAlertDialogBuilder(owner)
    private val c = panel.context
    private val body = c.stack().apply { pad(20, 8) }
    private val inputs = mutableListOf<View>()
    private val issue = c.label("", 13, R.color.error_ink).apply {
        visibility = View.GONE
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        pad(0, 6)
    }
    private lateinit var dialog: android.app.Dialog
    private lateinit var createButton: MaterialButton

    private inner class Field(title: String, value: String = "") {
        val box = (LayoutInflater.from(c).inflate(R.layout.ide_project_field, body, false)
            as TextInputLayout).apply { hint = title }
        val input = requireNotNull(box.editText).apply {
            setText(value)
            doAfterTextChanged { box.error = null }
        }
        val text get() = input.text.toString().trim()
        init {
            inputs.add(input)
        }
        fun invalid(reason: String) {
            box.error = reason
            input.requestFocus()
        }
    }

    fun create(submit: (Preset, RuntimeProfile, String, String, String) -> Unit) {
        var preset = Preset.COUNTER
        var profile = RuntimeProfile.LITE
        val app = Field("应用名")
        val pkg = Field("包名", preset.packageName)
        val folder = Field("目录名")
        val summary = c.label("", 13, R.color.subtle).apply { pad(0, 6) }
        fun select(next: Preset) {
            if (pkg.text == preset.packageName) pkg.input.setText(next.packageName)
            preset = next
            summary.text = next.summary
        }
        body.place(c.label("工程模板", 15, R.color.primary, true).apply { pad(0, 10) })
        body.place(TemplateGallery(c, preset, ::select).also { inputs.add(it) })
        summary.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        select(preset)
        body.place(summary)
        body.place(c.label("运行底包", 15, R.color.primary, true).apply {
            setPaddingRelative(0, c.dp(12), 0, c.dp(4))
        })
        val runtimeHint = c.label("", 13, R.color.subtle).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        body.place(ChipGroup(c).apply {
            isSingleSelection = true
            isSelectionRequired = true
            chipSpacingVertical = 0
            for (option in RuntimeProfile.values()) {
                val (title, detail) = when (option) {
                    RuntimeProfile.LITE -> "Lite" to "使用 Android 系统控件"
                    RuntimeProfile.ANDROIDX -> "AndroidX" to "包含 AppCompat、Core 和 RecyclerView"
                    RuntimeProfile.MATERIAL -> "Material" to "包含 AndroidX 和 Material 控件"
                }
                val chip = Chip(c).apply {
                    id = View.generateViewId()
                    isCheckable = true
                    text = title
                    setOnCheckedChangeListener { _, checked ->
                        if (checked) {
                            profile = option
                            runtimeHint.text = detail
                        }
                    }
                }
                addView(chip)
                inputs.add(chip)
                if (option == RuntimeProfile.LITE) check(chip.id)
            }
        })
        body.place(runtimeHint)
        body.place(c.label("应用信息", 15, R.color.primary, true).apply {
            setPaddingRelative(0, c.dp(16), 0, c.dp(6))
        })
        body.place(app.box)
        body.place(pkg.box)
        pkg.box.helperText = "发布前请使用自己的唯一包名"
        body.place(folder.box)
        folder.box.helperText = "留空使用应用名"
        show(folder, creation = true) {
            val destination = folder.text.ifEmpty { app.text }
            when {
                app.text.isEmpty() -> app.invalid("请输入应用名")
                pkg.text.length > 126 || !InitConfigContract.validPackageName(pkg.text) ->
                    pkg.invalid("请输入有效的包名，例如 com.example.app")
                !validFolder(destination) -> folder.invalid("请填写有效目录名，或调整应用名")
                else -> {
                    busy(true)
                    submit(preset, profile, app.text, pkg.text, destination)
                }
            }
        }
    }

    fun importZip(export: (() -> Unit)?, select: (String) -> Unit) {
        val folder = Field("新目录名")
        body.place(folder.box)
        folder.box.helperText = "导入到新目录，不覆盖已有工程"
        body.place(c.label("压缩包内容", 14, R.color.primary, true).apply { pad(0, 8) })
        body.place(c.label("需要 main.lua 和 nelua.json。旧工程可使用 init.lua，导入后再迁移。", 14))
        body.place(c.label("不会运行工程代码。隐藏文件、缓存、常见签名文件和空目录将跳过。", 13, R.color.subtle)
            .apply { pad(0, 6) })
        if (export != null) body.place(c.textAction("导出为 ZIP") {
            close()
            export()
        }.apply {
            setIconResource(R.drawable.ic_transfer)
            iconSize = c.dp(20)
        }, WRAP)
        show(folder, creation = false) {
            if (validFolder(folder.text)) {
                close()
                select(folder.text)
            } else folder.invalid("请输入有效的新目录名")
        }
    }

    private fun validFolder(value: String) = ProjectTree.validName(value) && value.toByteArray().size <= 180

    private fun show(last: Field, creation: Boolean, submit: () -> Unit) {
        body.place(c.label(if (shared) "保存到共享目录 LuaJ/Projects" else "保存到本机工程，卸载 IDE 时会删除",
            13, R.color.subtle).apply { pad(0, 8) })
        body.place(issue)
        val scroll = ScrollView(c).apply { addView(body) }
        dialog = if (creation) creationPage(scroll) else panel.setTitle("从 ZIP 导入").setView(scroll)
            .setPositiveButton("选择 ZIP", null).setNegativeButton("取消", null).create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.show()
        val confirm = if (creation) createButton else (dialog as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE)
        confirm.setOnClickListener { submit() }
        last.input.imeOptions = EditorInfo.IME_ACTION_DONE
        last.input.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_DONE && confirm.isEnabled) confirm.performClick() else false
        }
    }

    private fun creationPage(scroll: ScrollView): android.app.Dialog = with(owner) {
        val page = android.app.Dialog(owner, R.style.ProjectCreationPage)
        page.setContentView(stack().apply {
            page.window?.fitContent(this)
            setBackgroundColor(ideColor(R.color.base))
            place(stack(true).apply {
                pad(6, 4)
                val back = iconButton(R.drawable.ic_back, "取消新建") { page.cancel() }
                inputs.add(back)
                place(back, dp(48), dp(48))
                place(label("新建工程", IdeSize.HEADING, bold = true).oneLine(), 0, WRAP, 1f)
            })
            place(scroll, FILL, 0, 1f)
            place(stack().apply {
                pad(20, 10)
                setBackgroundColor(ideColor(R.color.paper))
                place(label("原生页面会启用 Java 访问和同步界面，仅运行可信代码", 13, R.color.subtle)
                    .apply { pad(0, 5) })
                createButton = primary("创建", R.drawable.ic_plus) {}.apply {
                    iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
                }
                place(createButton, FILL, dp(56))
            })
        })
        page
    }

    private fun busy(active: Boolean) {
        for (view in inputs) view.isEnabled = !active
        dialog.setCancelable(!active)
        createButton.apply {
            isEnabled = !active
            text = if (active) "正在创建…" else "创建"
        }
        issue.visibility = View.GONE
    }

    fun error(message: String) {
        busy(false)
        issue.text = message
        issue.visibility = View.VISIBLE
        issue.post { issue.requestRectangleOnScreen(android.graphics.Rect(0, 0, issue.width, issue.height)) }
    }

    fun close() = dialog.dismiss()
}
