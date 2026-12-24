package com.nekolaska.ide

import com.nekolaska.editor.LuaDefinitions
import com.nekolaska.language.ApplicationModules
import com.nekolaska.language.LuaLexer
import com.nekolaska.language.NeLuaSource
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.TreeMap

/** Worker-only. Never enumerate the project or resolve imports through a Java class loader. */
internal object DebugSources {
    private const val MAX_UNITS = 131072
    private const val MAX_FILES = 64
    private val excluded = setOf("assets", "java")

    fun capture(root: File, entry: File, source: String, drafts: Map<File, String>): Map<String, String> {
        require(LuaDefinitions.inProject(root.path, entry.path)) { "请选择工程内非链接的 Lua 脚本" }
        val first = entry.relativeTo(root).invariantSeparatorsPath
        require(first.length in 1..240 && first.none { it == ':' || it == '\\' || it.isISOControl() }) {
            "调试入口路径无效或超过 240 个字符"
        }
        val paths = linkedSetOf(first)
        val queue = ArrayDeque<String>()
        queue.add(first)
        val result = linkedMapOf<String, String>()
        val resolved = mutableSetOf<String>()
        val names = TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER)
        ApplicationModules.name(first)?.let { names[it] = first }
        var remaining = MAX_UNITS
        while (queue.isNotEmpty()) {
            val path = queue.removeFirst()
            require(path.substringBefore('/').lowercase() !in excluded) {
                "调试不能载入资源或 Java 目录：$path"
            }
            val file = root.resolve(path)
            require(LuaDefinitions.inProject(root.path, file.path)) { "调试文件不可用或含链接：$path" }
            val text = if (path == first) source else drafts[file] ?: read(file, remaining)
            require(text.length <= remaining) { "调试源码合计不能超过 $MAX_UNITS 个 UTF-16 单元：$path" }
            require((path != first || text.isNotEmpty()) && '\u0000' !in text &&
                !text.startsWith('\u001b') && !text.startsWith("\ufeff\u001b") &&
                Charsets.UTF_8.newEncoder().canEncode(text)) { "调试源码无效：$path" }
            remaining -= text.length
            result[path] = text
            for (call in imports(path, text)) {
                val at = "$path:${call.line}"
                val name = requireNotNull(call.module) { "$at 调试只支持静态 require" }
                if (!resolved.add(name)) continue
                val dependency = resolve(root, name, at)
                val previous = names.put(name, dependency)
                require(previous == null || previous == dependency) { "$at 重复模块 $name" }
                if (paths.add(dependency)) {
                    require(paths.size <= MAX_FILES) { "$at 调试最多载入 $MAX_FILES 个脚本" }
                    queue.add(dependency)
                }
            }
        }
        return result
    }

    private fun read(file: File, remaining: Int): String = try {
        // Each well-formed UTF-16 unit needs at most three UTF-8 bytes.
        LuaDefinitions.read(file, minOf(LuaLexer.MAX_BYTES, remaining * 3))?.text ?: error("无效文本")
    } catch (e: Exception) {
        throw IllegalArgumentException("调试模块无法读取、超限或编码无效：${file.name}", e)
    }

    private fun imports(path: String, text: String): List<ApplicationModules.Import> = try {
        val analysis = NeLuaSource.analyze(text)
        analysis.issues.firstOrNull()?.let {
            throw IllegalArgumentException("$path:${NeLuaSource.line(text, it.offset)} ${it.message}")
        }
        ApplicationModules.imports(requireNotNull(analysis.parsed) { "$path 无法静态解析调试依赖" })
    } catch (e: IllegalStateException) {
        throw IllegalArgumentException("$path 无法静态解析调试依赖：${e.message}", e)
    }

    private fun resolve(root: File, name: String, at: String): String {
        val base = name.replace('.', '/')
        val candidates = listOf("$base.lua", "$base/init.lua").filter { ApplicationModules.name(it) == name }
        require('/' !in name && candidates.isNotEmpty() && base.substringBefore('/').lowercase() !in excluded) {
            "$at 非法调试模块名：${name.take(100)}"
        }
        val matches = candidates.filter { path ->
            val file = root.resolve(path)
            if (Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return@filter false
            require(LuaDefinitions.inProject(root.path, file.path)) { "$at 模块路径不可用或含链接：$path" }
            true
        }
        require(matches.isNotEmpty()) { "$at 缺少调试模块 $name" }
        require(matches.size == 1) { "$at 重复模块 $name（.lua 与 /init.lua）" }
        return matches.single()
    }
}
