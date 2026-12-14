package com.nekolaska.editor

import com.androlua.layout.LayoutSource
import com.nekolaska.editor.LuaDefinitions.LIMIT
import com.nekolaska.io.FileMutationEngine
import org.luaj.LuaTable
import org.luaj.LuaValue
import java.io.File

/** Snapshot of one imported module. These queries never walk the project tree. */
object LuaMembers {
    private const val MAX_CHOICES = 12
    private const val MAX_NAME = 128
    private const val MAX_IMPORTS = 16
    private const val MAX_ISSUES = 64

    private class Module(val file: File, val version: String, val exports: LuaChunk.Exports) {
        fun identity(spec: String) = LuaTable().apply {
            set("spec", spec)
            set("module", file.path)
            set("version", version)
        }
    }

    private fun load(root: File, current: File, spec: String): Module? {
        return try {
            val file = LuaDefinitions.moduleFile(root, current, spec) ?: return null
            val source = LuaDefinitions.read(file) ?: return null
            val exports = LuaChunk(LayoutSource.sourceTokens(source.text)).exports() ?: return null
            Module(file, source.version, exports)
        } catch (_: Exception) { null }
    }

    @JvmStatic fun valid(root: String, path: String, item: LuaTable): Boolean = try {
        val module = LuaDefinitions.moduleFile(File(root), File(path), item.get("spec").checkjstring())
        module != null && LuaDefinitions.inProject(root, path) &&
            module.path == item.get("module").checkjstring() &&
            LuaDefinitions.read(module)?.version == item.get("version").checkjstring()
    } catch (_: Exception) { false }

    @JvmStatic fun complete(root: String, path: String, text: String, caret: Int): LuaValue {
        if (text.length > LIMIT || caret !in 2..text.length || !LuaDefinitions.inProject(root, path)) return LuaValue.NIL
        var start = caret
        while (start > 0 && (text[start - 1].isLetterOrDigit() || text[start - 1] == '_')) start--
        if (start < 2 || text[start - 1] !in ".:" || caret - start > 80) return LuaValue.NIL
        return try {
            FileMutationEngine.path(path)
            // Give a trailing dot a temporary identifier. Require an exact token span
            // so comments, strings, numeric prefixes and mid-word edits cannot match.
            val prefix = text.substring(start, caret)
            val input = if (prefix.isEmpty()) text.replaceRange(caret, caret, "_") else text
            val end = if (prefix.isEmpty()) caret + 1 else caret
            // A statement lambda needs a call, even while its last member is still
            // being typed. Only extend EOF in the analysis copy, never the buffer.
            val sample = if (end == input.length) input + "()" else input
            val reads = LuaChunk(LayoutSource.sourceTokens(sample)).memberReads()
            val read = reads.firstOrNull { it.token.start == start && it.token.end == end } ?: return LuaValue.NIL
            val module = load(File(root), File(path), read.module) ?: return LuaValue.NIL
            val names = module.exports.functions().filter { it.length <= MAX_NAME && it.startsWith(prefix) && it != prefix }
                .sorted().take(MAX_CHOICES).toList()
            if (names.isEmpty()) return LuaValue.NIL
            module.identity(read.module).apply {
                set("start", start)
                names.forEachIndexed { index, name -> set(index + 1, LuaValue.valueOf(name)) }
            }
        } catch (_: Exception) { LuaValue.NIL }
    }

    /** Report only direct calls against fully understood static function tables. */
    @JvmStatic fun diagnose(root: String, path: String, text: String): LuaValue {
        if (text.length > LIMIT || !LuaDefinitions.inProject(root, path)) return LuaValue.NIL
        return try {
            FileMutationEngine.path(path)
            val result = LuaTable()
            val modules = mutableMapOf<String, Module?>()
            var count = 0
            var checked = 0
            for (read in LuaChunk(LayoutSource.sourceTokens(text)).memberReads()) {
                if (!read.call) continue
                val spec = read.module
                if (spec !in modules) {
                    if (modules.size >= MAX_IMPORTS) {
                        result.set("partial", LuaValue.TRUE)
                        continue
                    }
                    modules[spec] = load(File(root), File(path), spec)?.takeIf { it.exports.complete }
                }
                val module = modules[spec]
                if (module == null || read.token.text.length > MAX_NAME) {
                    result.set("partial", LuaValue.TRUE)
                    continue
                }
                checked++
                val key = read.token
                if (module.exports[key.text] != null) continue
                if (count == MAX_ISSUES) {
                    result.set("partial", LuaValue.TRUE)
                    break
                }
                result.set(++count, module.identity(spec).apply {
                    set("relative", module.file.relativeTo(File(root)).invariantSeparatorsPath)
                    set("symbol", key.text)
                    set("offset", key.start)
                    set("line", key.line)
                    set("column", key.column)
                })
            }
            result.set("checked", checked)
            result
        } catch (_: Exception) { LuaValue.NIL }
    }
}
