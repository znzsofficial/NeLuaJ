package com.nekolaska.editor

import com.androlua.layout.LayoutSource
import com.nekolaska.editor.LuaDefinitions.LIMIT
import com.nekolaska.io.FileMutationEngine
import org.luaj.LuaTable
import org.luaj.LuaValue
import java.io.File

/** Direct export queries and bounded factory delegation. Never walk the project tree. */
object LuaMembers {
    private const val MAX_CHOICES = 12
    private const val MAX_NAME = EditorDiagnostics.MAX_SYMBOL
    private const val MAX_IMPORTS = 16

    private class Module(val file: File, val version: String, val exports: LuaChunk.Exports) {
        fun identity(spec: String) = LuaModuleChain.identity(spec, file, version)
    }

    private fun load(root: File, current: File, spec: String): Module? {
        return try {
            val file = LuaDefinitions.moduleFile(root, current, spec) ?: return null
            val source = LuaDefinitions.read(file) ?: return null
            val tokens = LayoutSource.sourceTokens(source.text)
            val scopes = LuaScopes(tokens)
            val exports = LuaChunk(tokens, scopes).exports() ?: return null
            Module(file, source.version, exports)
        } catch (_: Exception) { null }
    }

    @JvmStatic fun valid(root: String, path: String, item: LuaTable): Boolean = try {
        LuaModuleChain.valid(File(root), File(path), item)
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
            val raw = LuaBufferTokens.read(input)
            val member = raw.indexOfLast { it.start == start && it.end == end && it.kind == "name" }
            if (member < 0) return LuaValue.NIL
            val tokens = if (end == input.length) LuaCompletionSyntax.pendingCall(raw, member) else raw
            val snapshot = LuaCompletionSyntax.parse(tokens, text.substring(caret).isBlank(), end)
            val chunk = LuaChunk(snapshot.tokens, snapshot.scopes)
            val reads = chunk.memberReads()
            val direct = reads.firstOrNull { it.token === raw[member] }
            val (identity, candidates) = if (direct != null) {
                val module = load(File(root), File(path), direct.module) ?: return LuaValue.NIL
                module.identity(direct.module) to module.exports.functions()
            } else {
                val request = LuaModuleResult.request(snapshot, member, reads) ?: return LuaValue.NIL
                val result = LuaModuleChain(File(root), File(path))
                    .resolve(request, snapshot.tokens, chunk) ?: return LuaValue.NIL
                result.identity to result.fields.asSequence()
            }
            val names = candidates.filter { it.length <= MAX_NAME && it.startsWith(prefix) && it != prefix }
                .sorted().take(MAX_CHOICES).toList()
            if (names.isEmpty()) return LuaValue.NIL
            identity.apply {
                set("start", start)
                names.forEachIndexed { index, name -> set(index + 1, LuaValue.valueOf(name)) }
            }
        } catch (_: Exception) { LuaValue.NIL }
    }

    /** Report only direct calls against fully understood static function tables. */
    @JvmStatic fun diagnose(root: String, path: String, text: String): LuaValue =
        LegacyDiagnostics.report(scanCalls(root, path, text))

    @JvmStatic fun scanCalls(root: String, path: String, text: String): EditorDiagnostics.Report? {
        if (text.length > LIMIT || !LuaDefinitions.inProject(root, path)) return null
        return try {
            FileMutationEngine.path(path)
            val findings = mutableListOf<EditorDiagnostics.Finding>()
            val modules = mutableMapOf<String, Module?>()
            var partial = false
            var checked = 0
            for (read in LuaChunk(LuaBufferTokens.read(text)).memberReads()) {
                if (!read.call) continue
                val spec = read.module
                if (spec !in modules) {
                    if (modules.size >= MAX_IMPORTS) {
                        partial = true
                        continue
                    }
                    modules[spec] = load(File(root), File(path), spec)?.takeIf { it.exports.complete }
                }
                val module = modules[spec]
                if (module == null || read.token.text.length > MAX_NAME) {
                    partial = true
                    continue
                }
                checked++
                val key = read.token
                if (module.exports[key.text] != null) continue
                if (findings.size == EditorDiagnostics.MAX_MODULE_ISSUES) {
                    partial = true
                    break
                }
                val member = EditorDiagnostics.MissingMember(key.start, key.line, key.text,
                    module.file.relativeTo(File(root)).invariantSeparatorsPath)
                findings.add(EditorDiagnostics.Finding(member, key.column, spec, module.file.path, module.version))
            }
            EditorDiagnostics.Report(java.util.Collections.unmodifiableList(findings), checked, partial)
        } catch (_: Exception) { null }
    }
}
