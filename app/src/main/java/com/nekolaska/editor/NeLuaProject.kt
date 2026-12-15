package com.nekolaska.editor

import com.nekolaska.io.FileMutationEngine
import com.nekolaska.language.RunSnapshot
import com.nekolaska.language.ApplicationModules
import com.nekolaska.language.LuaLexer
import com.nekolaska.language.NeLuaSource
import com.nekolaska.language.ModuleContracts
import com.nekolaska.language.SemanticChecks
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** Explicit, read-only APPLICATION preflight. Run on the editor IO queue, never per keystroke. */
object NeLuaProject {
    private fun files(root: File): Map<String, File> {
        val dirs = ArrayDeque<File>()
        val result = sortedMapOf<String, File>()
        dirs.add(root)
        var modules = 0
        var resources = 0
        var entries = 0
        while (dirs.isNotEmpty()) {
            val dir = dirs.removeFirst()
            require(!Files.isSymbolicLink(dir.toPath()) && dir.toPath().toRealPath() ==
                root.toPath().toRealPath().resolve(dir.relativeTo(root).path)) { "无法确认工程目录" }
            Files.newDirectoryStream(dir.toPath()).use { stream ->
                for (path in stream) {
                    require(++entries <= ApplicationModules.MAX_ENTRIES) { "工程超过目录扫描上限" }
                    require(!Files.isSymbolicLink(path)) { "工程包含链接" }
                    val file = path.toFile()
                    if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) dirs.add(file)
                    else {
                        val name = file.relativeTo(root).invariantSeparatorsPath
                        if (name == "nelua.json" || name.startsWith("assets/")) {
                            require(RunSnapshot.asset(name)) { "资源路径无效或与编译产物冲突 · $name" }
                            require(++resources <= RunSnapshot.ASSETS) { "资源超过 256 个" }
                            require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) { "资源不可用 · $name" }
                        } else if (file.extension == "lua") {
                            require(++modules <= ApplicationModules.MAX_MODULES) { "模块超过 128 个" }
                            require(LuaDefinitions.inProject(root.path, file.path)) { "模块路径不可用" }
                        } else continue
                        result[name] = file
                    }
                }
            }
        }
        return result
    }

    @JvmStatic fun check(root: String, path: String, buffer: String): String = try {
        inspect(File(root), File(path), buffer)
    } catch (e: IllegalArgumentException) {
        "检查未完成 · " + (e.message ?: "输入无效").take(180)
    } catch (_: Exception) {
        "检查未完成 · 文件不可读或已改变"
    } catch (_: StackOverflowError) {
        "检查未完成 · 语法嵌套过深"
    }

    internal data class Snapshot(
        val report: String, val sources: Map<String, String> = emptyMap(),
        val versions: Map<File, String> = emptyMap(), val assets: Map<String, ByteArray> = emptyMap()
    )

    private fun resource(file: File, limit: Int = RunSnapshot.ASSET_BYTES) =
        FileMutationEngine.inspect(file.path, null, limit, allowDirectory = false)

    internal fun inspect(root: File, current: File, buffer: String, beforeVerify: () -> Unit = {}): String =
        snapshot(root, current, buffer, includeAdvice = true, beforeVerify = beforeVerify).report

    internal fun snapshot(root: File, current: File, buffer: String, includeAdvice: Boolean = false,
                          beforeVerify: () -> Unit = {}): Snapshot {
        val advice = mutableListOf<String>()
        val sources = linkedMapOf<String, String>()
        require(LuaDefinitions.inProject(root.path, current.path)) { "当前文件不在工程内" }
        val inventory = files(root)
        val paths = inventory.filterKeys { !RunSnapshot.asset(it) }
        val assets = linkedMapOf<String, ByteArray>()
        require(current in paths.values) { "当前文件不在快照内" }
        val versions = mutableMapOf<File, String>()
        val modules = mutableSetOf<String>()
        val problems = mutableListOf<String>()
        fun issue(message: String) {
            if (problems.size < 32) problems.add(message.take(300))
            else if (problems.size == 32) problems.add("…")
        }
        for (path in paths.keys) {
            val name = ApplicationModules.name(path)
            if (name == null) issue("$path · 模块路径无效")
            else if (!modules.add(name)) issue("$path · 重复模块 $name")
        }
        if ("main" !in modules) issue("缺少入口模块 main")
        var remaining = ApplicationModules.MAX_BYTES
        val contracts = if (includeAdvice) ModuleContracts() else null
        var count = 0
        for ((path, file) in paths) {
            val source = if (file == current) buffer else {
                val snapshot = LuaDefinitions.read(file, LuaLexer.MAX_BYTES) ?: error("Unavailable")
                versions[file] = snapshot.version
                snapshot.text
            }
            require(source.length <= LuaLexer.MAX_BYTES) { "$path · 文件过大" }
            remaining -= source.toByteArray().size
            require(remaining >= 0) { "工程源码超过 2 MiB" }
            val modern = if (NeLuaSource.enabled(source))
                contracts?.analyze(path, source) ?: NeLuaSource.analyze(source) else null
            if (modern == null) ApplicationModules.name(path)?.let { contracts?.exclude(it) }
            if (modern != null && modern.issues.isNotEmpty()) {
                for (item in modern.issues) issue("$path:${NeLuaSource.line(source, item.offset)} · ${item.message}")
                continue
            }
            val lowered = LuaLocalLowering.lower(source, LuaLocalLowering.Dialect.APPLICATION)
            val code = lowered.code
            if (code == null) issue("$path · APPLICATION ${lowered.status}")
            else sources[path] = code
            // Keep optional analysis off the launch and pack paths.
            if (includeAdvice && advice.size < 32) {
                val findings = if (modern != null) SemanticChecks.modern(source, modern)
                    else LuaSemanticWarnings.inspect(source)
                for (item in findings.take(32 - advice.size))
                    advice.add("$path:${NeLuaSource.line(source, item.start)} · ${item.message}")
            }
            val imports = try {
                modern?.parsed?.let(ApplicationModules::imports) ?: ApplicationModules.imports(source)
            }
                catch (_: IllegalStateException) { null }
            if (imports == null) {
                issue("$path · 无法完成静态解析")
                continue
            }
            for ((module, line) in imports) {
                count++
                if (module == null) issue("$path:$line · require 需要静态模块名")
                else if (module !in modules) issue("$path:$line · 缺少模块 $module")
                else if (modern == null) contracts?.exclude(module)
            }
        }
        if (problems.isEmpty() && contracts != null) advice.addAll(contracts.warnings(32 - advice.size))
        var allowance = RunSnapshot.TOTAL_ASSETS
        for ((name, file) in inventory) {
            if (name in paths) continue
            val limit = if (name == "nelua.json") 65536 else RunSnapshot.ASSET_BYTES
            val observed = resource(file, minOf(limit, allowance))
            val bytes = requireNotNull(observed.bytes) { "无法读取资源 · $name" }
            allowance -= bytes.size
            assets[name] = bytes
            versions[file] = observed.version
        }
        beforeVerify()
        if (files(root) != inventory || versions.any { (file, version) ->
                resource(file).version != version
            }) return Snapshot("工程文件已改变，请重新检查")
        val summary = "${paths.size} 个文件 · $count 处模块调用"
        val report = summary + "\n" + if (problems.isEmpty()) "未发现静态依赖问题，已通过前端检查" else problems.joinToString("\n")
        val details = if (advice.isEmpty()) report else report + "\n提示（不影响运行，最多 32 条）\n" + advice.joinToString("\n")
        return if (problems.isEmpty()) Snapshot(details, sources, versions, assets) else Snapshot(details)
    }
}
