package com.nekolaska.home

import com.nekolaska.config.ProjectConfig
import com.nekolaska.data.InitConfigContract
import com.nekolaska.io.AuthorizedProjectDirectory
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException

/** Blocking, passive migration. The preview retains content versions, never executable state. */
object LegacyProjectCopy {
    class Preview internal constructor(
        internal val directory: AuthorizedProjectDirectory,
        internal val versions: Map<String, String>,
        internal val archiveInit: Boolean,
        internal val copyIcon: Boolean,
        val appName: String,
        val packageName: String,
        val versionName: String,
        val versionCode: String,
        val warnings: List<String>,
        private val checks: List<String>
    ) {
        val source = directory.root.toFile()
        internal val workspace = AuthorizedProjectDirectory(requireNotNull(source.parentFile).path)
        val folderName = source.name + "-NeLua"
        val fileCount get() = versions.size
        val outputCount get() = fileCount + if (copyIcon) 2 else 1
        val summary get() = buildString {
            append("复制完成，已创建 $outputCount 个文件，原工程未改动。\n")
            append(if (archiveInit) "旧配置已归档为 init.lua.txt。" else "副本保留 init.lua，应用配置使用 nelua.json。")
            if (copyIcon) append("\n应用图标使用 assets/icon.png。")
            append("\n\n检查结果\n已静态扫描旧源码，副本尚未编译。")
            if (checks.isEmpty()) append("\n未发现明确的待修改项，请在编辑器中检查工程。")
            else {
                append("\n\n待修改（${checks.size} 项）\n请核对以下提示，修改后重新检查工程。")
                checks.forEachIndexed { i, check -> append("\n\n${i + 1}. ").append(check) }
            }
            append("\n\n副本未运行、未安装，也未自动改写代码或授权。")
        }
    }

    fun inspect(source: File): Preview {
        val directory = AuthorizedProjectDirectory(source.path)
        val review = LegacyProjectReview()
        val inventory = ProjectInventory(directory, legacy = true)
        val versions = inventory.read { name, bytes, _ -> review.accept(name, bytes) }
        return review.preview(directory, versions, inventory.skipped)
    }

    fun create(
        preview: Preview,
        folderName: String = preview.folderName,
        appName: String = preview.appName,
        packageName: String = preview.packageName,
        versionName: String = preview.versionName,
        versionCode: String = preview.versionCode,
        cancelled: () -> Boolean = { false }
    ): File {
        fun active() {
            if (Thread.currentThread().isInterrupted || cancelled()) throw CancellationException("已取消迁移")
        }
        val source = preview.directory
        source.requireActive()
        preview.workspace.requireActive()
        // A case-sensitive phone can otherwise create two projects that merge
        // into one folder when copied to a case-insensitive workstation.
        Files.newDirectoryStream(preview.workspace.root).use { siblings ->
            var count = 0
            for (entry in siblings) {
                active()
                require(++count <= 8192) { "工程目录过大，请分组存放" }
                require(!entry.fileName.toString().equals(folderName, true)) { "目标目录同名或大小写冲突，请更换目录名" }
            }
        }
        val config = config(appName, packageName, versionName, versionCode, preview.copyIcon)
        val inventory = ProjectInventory(source, legacy = true, active = ::active)
        val verify = {
            check(inventory.read() == preview.versions) { "工程已改变，请重新预览" }
        }
        return ProjectTree.publish(preview.workspace, folderName, cancelled, verify) { stage ->
            val budget = ProjectFileBudget()
            fun write(path: String, bytes: ByteArray) {
                budget.admit(path, bytes.size.toLong())
                stage.write(path, bytes)
            }
            write("nelua.json", config)
            val current = inventory.read { name, bytes, version ->
                check(version == preview.versions[name]) { "工程已改变，请重新预览：$name" }
                val path = if (name == INIT && preview.archiveInit) ARCHIVE else name
                write(path, bytes)
                if (name == "icon.png" && preview.copyIcon) write(ICON, bytes)
            }
            check(current == preview.versions) { "工程已改变，请重新预览" }
        }
    }

    private fun config(name: String, pkg: String, version: String, code: String, icon: Boolean): ByteArray {
        require(name.length <= 100 && version.length <= 100 && pkg.length <= 126 &&
            Charsets.UTF_8.newEncoder().canEncode(name + version)) { "应用名、版本名或包名无效" }
        require(InitConfigContract.validPackageName(pkg)) { "请填写有效的应用包名" }
        require(code.matches(Regex("[1-9][0-9]{0,9}"))) { "versionCode 需要正整数" }
        val json = JSONObject()
            .put("appName", name.trim())
            .put("packageName", pkg)
            .put("versionName", version)
            .put("versionCode", code.toLong())
        if (icon) json.put("icon", ICON)
        val bytes = (json.toString(2) + "\n").toByteArray()
        ProjectConfig.parse(bytes)
        return bytes
    }

    internal const val INIT = "init.lua"
    internal const val MAIN = "main.lua"
    internal const val ARCHIVE = "init.lua.txt"
    internal const val ICON = "assets/icon.png"
}
