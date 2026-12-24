package com.nekolaska.ide

import android.text.InputFilter
import android.view.View
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.nekolaska.editor.MavenLock
import com.nekolaska.home.MavenResolver
import github.znzsofficial.neluaj.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

private class MavenPreview(val plan: MavenResolver.Plan, repository: MavenRepository) {
    val lock = MavenLock.create(repository.name, plan.artifacts.associate { it.path to (it.coordinate to it.sha256) })
    val details = buildString {
        appendLine(repository.label)
        appendLine("${plan.files.size} 个依赖，共 ${(plan.files.values.sumOf { it.size } + 1023) / 1024} KiB")
        append("请核对来源。SHA-256 标识本次下载内容，无法证明作者身份。库代码可使用应用权限。")
        for (item in plan.artifacts) {
            append("\n\n").appendLine(item.coordinate)
            appendLine(item.path)
            append("SHA-256  ").append(item.sha256)
        }
    }
}

/** No requests until the explicit preview action. Publication consumes only the reviewed bytes. */
internal fun EditorActivity.importMaven() {
    if (!ready()) return
    val builder = MaterialAlertDialogBuilder(this).setTitle("从 Maven 导入")
    val c = builder.context
    var repository = MavenRepository.CENTRAL
    var preview: MavenPreview? = null
    var download: Job? = null
    val input = TextInputEditText(c).apply {
        filters = arrayOf(InputFilter.LengthFilter(4096))
        setSingleLine(false)
        minLines = 2
        maxLines = 5
        textSize = 14f
    }
    val form = c.stack().apply {
        place(c.filterStrip(MavenRepository.values().toList(), repository, { it.label }) { repository = it })
        place(TextInputLayout(c).apply {
            pad(16, 6)
            hint = "groupId:artifactId:version"
            addView(input)
        })
        place(c.label("每行一个固定版本。预览将从所选仓库下载依赖及其传递依赖，最多 16 个库，共 8 MiB。" +
            "确认后保存到 libs，不覆盖文件，不自动开启 Java。编译始终离线。", 13, R.color.subtle).apply { pad(16, 6) })
    }
    val status = c.label("", 13).apply {
        pad(16, 6)
        setTextIsSelectable(true)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    val scroll = ScrollView(c).apply { addView(c.stack().apply { place(form); place(status) }) }
    val dialog = builder.setView(scroll).setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton("解析并预览", null).show()
    val confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
    val cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
    dialog.setOnDismissListener {
        download?.cancel()
        preview = null
    }
    fun fail(error: Exception) {
        preview = null
        form.visibility = View.VISIBLE
        status.text = error.summary()
        status.setTextColor(c.ideColor(R.color.error_ink))
        cancel.isEnabled = true
        dialog.setCancelable(true)
        confirm.isEnabled = true
        confirm.text = "重新预览"
    }
    confirm.setOnClickListener {
        if (!ready()) return@setOnClickListener
        confirm.isEnabled = false
        val checked = preview
        if (checked != null) {
            cancel.isEnabled = false
            dialog.setCancelable(false)
            confirm.text = "正在导入"
            operation("导入 Maven 依赖", failure = ::fail) {
                val (name, bytes) = checked.lock
                val added = session.importMaven(checked.plan.files, name, bytes)
                dialog.dismiss()
                if (added.isNotEmpty()) projectChanged(root.resolve("libs"), removed = false)
                note(if (added.isEmpty()) "依赖及锁文件已存在" else "已锁定 ${checked.plan.files.size} 个依赖")
                pane.post { if (ready()) manageDependencies() }
            }
        } else {
            val roots = input.text.toString().lines().filter { it.isNotBlank() }
            val selected = repository
            form.visibility = View.GONE
            status.setTextColor(c.ideColor(R.color.ink))
            status.text = "正在从 ${selected.label} 解析并下载，取消后不会写入工程。"
            download = lifecycleScope.launch {
                try {
                    val inactive = { !isActive }
                    val result = runInterruptible(Dispatchers.IO) {
                        val request = MavenDownload(selected, inactive)
                        MavenPreview(MavenResolver(request::read, inactive).resolve(roots), selected)
                    }
                    if (!dialog.isShowing) return@launch
                    preview = result
                    status.text = result.details
                    scroll.scrollTo(0, 0)
                    confirm.text = "确认导入"
                    confirm.isEnabled = true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (dialog.isShowing) fail(error)
                }
            }
        }
    }
}
