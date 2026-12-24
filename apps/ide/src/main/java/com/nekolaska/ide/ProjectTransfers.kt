package com.nekolaska.ide

import android.content.Context
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nekolaska.home.ProjectTree
import com.nekolaska.io.AuthorizedProjectDirectory
import kotlinx.coroutines.*
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/** Only the system picker receives a document URI. No storage grant is needed
 * to transfer a private project. Never send a raw project path to another app. */
internal class ProjectTransfers(
    private val owner: AppCompatActivity,
    private val working: (Boolean) -> Unit,
    private val refresh: (File?) -> Unit
) {
    private val model = ViewModelProvider(owner)[TransferModel::class.java]
    private val importPicker = owner.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        model.receive(owner.applicationContext, uri)
    }
    private val export = owner.registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        model.send(owner.applicationContext, uri)
    }

    init {
        model.state.observe(owner) { state ->
            when (state) {
                is Transfer.Work -> working(true)
                is Transfer.Review -> review(state)
                is Transfer.Completed -> {
                    model.clear()
                    working(false)
                    refresh(state.created)
                    if (state.error != null) owner.message("工程传输未完成", state.error)
                    else if (state.warning != null) owner.message(state.notice ?: "工程传输", state.warning)
                    else state.notice?.let(owner::note)
                }
                else -> Unit
            }
        }
    }

    fun selectImport(parent: AuthorizedProjectDirectory, shared: Boolean, rows: List<ProjectWorkspace.Row> = emptyList()) {
        if (model.state.value != null) return
        val projects = rows.filter { it.kind == ProjectWorkspace.Kind.NELUA || it.kind == ProjectWorkspace.Kind.BOTH }
        val exportAction: (() -> Unit)? = if (projects.isEmpty()) null else ({ selectExport(projects) })
        ProjectStartForm(owner, shared).importZip(exportAction) { name ->
            if (model.state.value != null) return@importZip
            model.state.value = Transfer.Open(parent, name)
            launch { importPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }
        }
    }

    fun exportProject(root: File) {
        if (model.state.value == null) model.prepare(owner.applicationContext, root)
    }

    fun duplicate(parent: AuthorizedProjectDirectory, root: File) {
        if (model.state.value != null) return
        Form(owner, "创建工程副本", "创建副本",
            "复制 ${root.name} 已保存的源码与资源，跳过草稿、隐藏目录和常见签名文件。副本保留原包名，试运行数据独立。并排安装需要不同包名。",
            listOf(Input("新目录名", "${root.name}-副本"))) { form, fields ->
            val name = fields.single()
            if (!ProjectTree.validName(name) || name.toByteArray().size > 180 || name.equals(root.name, true)) {
                form.error("请输入不同的有效目录名")
                return@Form
            }
            form.close()
            model.duplicate(parent, root, name)
        }
    }

    private fun selectExport(projects: List<ProjectWorkspace.Row>) {
        val paths = projects.map { if (it.title == it.root.name) it.title else "${it.title}（${it.root.name}）" }
        MaterialAlertDialogBuilder(owner).setTitle("选择要导出的工程")
            .setItems(paths.toTypedArray()) { _, index ->
                exportProject(projects[index].root)
            }.show()
    }

    private fun review(data: Transfer.Review) {
        working(false)
        val summary = data.prepared.summary
        MaterialAlertDialogBuilder(owner).setTitle("导出 ${data.name}？")
            .setMessage("将导出磁盘上的 ${summary.files} 个文件，已跳过 ${summary.skipped} 个条目。草稿、空目录、隐藏目录和常见签名文件不导出。请确认源码及资源中没有口令等敏感内容。")
            .setPositiveButton("选择保存位置") { _, _ ->
                model.state.value = Transfer.Save(data.archive, data.prepared)
                launch { export.launch(data.name + ".zip") }
            }.setNegativeButton(android.R.string.cancel) { _, _ -> model.clear() }
            .setOnCancelListener { model.clear() }.show()
    }

    private fun launch(open: () -> Unit) {
        try { open() }
        catch (e: Exception) {
            model.clear()
            owner.message("无法打开系统文件选择器", e.summary())
        }
    }
}

internal sealed interface Transfer {
    data object Work : Transfer
    data class Open(val parent: AuthorizedProjectDirectory, val name: String) : Transfer
    data class Review(val name: String, val archive: File, val prepared: ProjectArchive.Prepared) : Transfer
    data class Save(val archive: File, val prepared: ProjectArchive.Prepared) : Transfer
    data class Completed(val notice: String? = null, val error: String? = null, val created: File? = null,
                         val warning: String? = null) : Transfer
}

/** Configuration changes retain only the pending operation, never an Activity or a stream. */
internal class TransferModel : ViewModel() {
    val state = MutableLiveData<Transfer?>()

    fun clear() {
        when (val current = state.value) {
            is Transfer.Save -> current.archive.delete()
            is Transfer.Review -> current.archive.delete()
            else -> Unit
        }
        state.value = null
    }

    override fun onCleared() = clear()

    private fun execute(cleanup: () -> Unit = {}, work: (() -> Boolean) -> Transfer) {
        state.value = Transfer.Work
        viewModelScope.launch {
            var retained = false
            try {
                val result = withContext(Dispatchers.IO) {
                    val job = coroutineContext.job
                    work { !job.isActive }
                }
                retained = result is Transfer.Review
                state.value = result
            } catch (e: CancellationException) {
                if (!isActive) throw e
                state.value = Transfer.Completed(notice = "工程传输已取消")
            }
            catch (e: Exception) { state.value = Transfer.Completed(error = e.summary()) }
            finally { if (!retained) cleanup() }
        }
    }

    private fun launch(context: Context, archive: File? = null,
                       work: (File, () -> Boolean) -> Transfer) {
        var temp = archive
        execute(cleanup = { temp?.delete() }) { cancelled ->
            val file = archive ?: scratch(context).also { temp = it }
            work(file, cancelled)
        }
    }

    fun duplicate(parent: AuthorizedProjectDirectory, root: File, name: String) = execute { cancelled ->
        val created = ProjectShelf.duplicate(parent, root, name, cancelled)
        Transfer.Completed("已创建副本 ${created.name}", created = created)
    }

    private fun scratch(context: Context): File {
        val dir = ProjectArchive.scratchDirectory(context.cacheDir)
        val expiry = System.currentTimeMillis() - 86_400_000L
        dir.listFiles()?.forEach { if (it.name.startsWith("transfer-") && it.lastModified() < expiry) it.delete() }
        return File.createTempFile("transfer-", ".zip", dir)
    }

    fun prepare(context: Context, root: File) = launch(context) { temp, cancelled ->
        Transfer.Review(root.name, temp, ProjectArchive.prepare(root, temp, cancelled))
    }

    fun receive(context: Context, uri: Uri?) {
        val target = state.value as? Transfer.Open ?: return expired(uri)
        if (uri == null) return clear()
        launch(context) { temp, cancelled ->
            target.parent.requireActive()
            requireDocument(context, uri)
            requireNotNull(context.contentResolver.openInputStream(uri)) { "无法读取所选文件" }.use { input ->
                temp.outputStream().use { output -> copy(input, output, cancelled) }
            }
            val (created, summary, legacy) = ProjectArchive.restore(temp, target.parent, target.name, cancelled)
            val warning = if (summary.skipped == 0) null else
                "已跳过 ${summary.skipped} 个文件，包括隐藏路径、缓存或常见签名文件。请保留原 ZIP，核对工程内容。"
            val next = if (legacy) "\n打开旧工程即可创建迁移副本" else ""
            Transfer.Completed("已导入 「${created.name}」，共 ${summary.files} 个文件$next", created = created, warning = warning)
        }
    }

    fun send(context: Context, uri: Uri?) {
        val target = state.value as? Transfer.Save ?: return expired(uri)
        if (uri == null) return clear()
        launch(context, target.archive) { temp, cancelled ->
            requireDocument(context, uri)
            require(target.prepared.verify(cancelled) { temp.inputStream() } == ProjectArchive.Verification.MATCH) {
                "导出缓存已变化，请重新导出"
            }
            temp.inputStream().use { input ->
                requireNotNull(context.contentResolver.openOutputStream(uri, "wt")) { "无法写入所选位置" }.use { output ->
                    copy(input, output, cancelled)
                }
            }
            when (target.prepared.verify(cancelled) { context.contentResolver.openInputStream(uri) }) {
                ProjectArchive.Verification.MATCH -> Transfer.Completed("已导出并核验工程 ZIP")
                ProjectArchive.Verification.DIFFERENT -> Transfer.Completed(error =
                    "保存位置返回的 ZIP 与导出的内容不一致。请保留原工程，换一个位置重新导出。")
                ProjectArchive.Verification.UNAVAILABLE -> Transfer.Completed("ZIP 已写入，尚未核验", warning =
                    "无法从所选位置重新读取文件。删除原工程或卸载 IDE 前，请先用“从 ZIP 导入”还原到新目录并核对内容。")
            }
        }
    }

    private fun requireDocument(context: Context, uri: Uri) {
        require(uri.scheme == "content" && !uri.authority.isNullOrEmpty() &&
            uri.authority != context.packageName + ".fileprovider") { "请使用系统文件选择器" }
    }

    private fun expired(uri: Uri?) {
        if (uri != null) state.value = Transfer.Completed(error = "传输上下文已失效，请重新选择文件")
    }

    private fun copy(input: InputStream, output: OutputStream, cancelled: () -> Boolean) {
        val bytes = ByteArray(32 * 1024)
        var total = 0
        while (true) {
            if (cancelled()) throw CancellationException()
            val read = input.read(bytes)
            if (read < 0) break
            check(read > 0) { "读取文档失败" }
            total += read
            require(total <= ProjectArchive.MAX_ZIP_BYTES) { "ZIP 超过导入上限" }
            output.write(bytes, 0, read)
        }
        require(total > 0) { "所选 ZIP 为空" }
    }
}
