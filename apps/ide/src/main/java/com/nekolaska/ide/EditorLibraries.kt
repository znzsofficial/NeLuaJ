package com.nekolaska.ide

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Keep the transient URI on the Activity. The session only receives bounded bytes. */
internal class EditorLibraries(private val screen: EditorActivity) {
    private var pending: Uri? = null
    private val picker = screen.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        pending = uri
        receive()
    }

    fun pick() {
        if (!screen.ready()) return
        // Android providers disagree on MIME types for both JAR and AAR.
        try { picker.launch(arrayOf("*/*")) }
        catch (error: Exception) { screen.message("无法打开系统文件选择器", error.summary()) }
    }

    fun receive() {
        val uri = pending ?: return
        if (!screen.ready()) return
        pending = null
        val resolver = screen.contentResolver
        screen.operation("读取本地依赖") {
            require(uri.scheme == "content" && !uri.authority.isNullOrEmpty() &&
                uri.authority != screen.packageName + ".fileprovider") { "请通过系统文件选择器选择依赖" }
            val (suggestion, bytes) = withContext(Dispatchers.IO) {
                val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
                val data = requireNotNull(resolver.openInputStream(uri)) { "无法读取所选文件" }.use { stream ->
                    LibraryImport.read(stream) { coroutineContext.ensureActive() }
                }
                name?.takeIf(LibraryImport::validName).orEmpty() to data
            }
            Form(screen, "导入 JAR / AAR", "导入到 libs",
                "已读取 ${(bytes.size + 1023) / 1024} KiB。请确认依赖来源可信。库代码在运行时可使用应用权限。" +
                    "导入只会新增文件，不会覆盖已有库或开启 Java 访问。",
                listOf(Input("文件名（含 .jar 或 .aar）", suggestion))) { form, fields ->
                if (!screen.ready()) return@Form
                val name = fields.single()
                if (!LibraryImport.validName(name)) return@Form form.error("请输入有效的 .jar 或 .aar 文件名，不含目录")
                form.busy(true)
                screen.operation("导入本地依赖", failure = { form.error(it.summary()) }) {
                    val file = screen.session.importLibrary(name, bytes)
                    form.close()
                    screen.projectChanged(file, removed = false)
                    screen.note("已导入 libs/$name")
                    screen.pane.post { if (screen.ready()) screen.manageDependencies() }
                }
            }
        }
    }
}
