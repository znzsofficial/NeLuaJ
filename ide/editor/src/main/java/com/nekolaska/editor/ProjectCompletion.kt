package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
import com.nekolaska.editor.LuaDefinitions.LIMIT
import com.nekolaska.io.FileMutationEngine
import java.io.File

/** Direct export queries and bounded factory delegation. Never walk the project tree. */
internal object ProjectCompletion {
    data class Result(val items: EditorCompletion.Result, val dependencies: List<LuaModuleChain.Link> = emptyList(),
                      val resourceKeys: Set<String> = emptySet(),
                      val resourceDrafts: Map<File, String> = emptyMap()) {
        /** Re-resolve from the requesting path; never validate from the suggestion cache. */
        fun valid(root: File, current: File, overlays: Map<File, String> = emptyMap()): Boolean = when {
            !com.nekolaska.io.EditorDocuments.fits(overlays) -> false
            dependencies.isNotEmpty() -> LuaModuleChain.valid(root, current, dependencies, overlays)
            resourceKeys.isNotEmpty() -> LuaDefinitions.inProject(root.path, current.path) &&
                resourceDrafts == ProjectResources.drafts(root, overlays) &&
                ProjectResources.references(root, overlays).containsAll(resourceKeys)
            else -> false
        }
    }
    private const val MAX_CHOICES = EditorCompletion.MAX_CHOICES
    private const val MAX_NAME = EditorDiagnostics.MAX_SYMBOL
    private const val MAX_IMPORTS = 16

    private class Module(val file: File, val version: String, val functions: Sequence<String>,
                         val exports: LuaChunk.Exports? = null) {
        fun identity(spec: String) = listOf(LuaModuleChain.Link(spec, file, version))
    }

    private fun load(root: File, current: File, spec: String, overlays: Map<File, String> = emptyMap()): Module? {
        return try {
            val file = LuaDefinitions.moduleFile(root, current, spec) ?: return null
            val source = LuaDefinitions.read(file, overlays = overlays) ?: return null
            if (com.nekolaska.editor.EditorDialect.usesNeLua(source.text)) {
                val name = spec.replace('/', '.')
                val contracts = LuaModuleChain.contracts(root, file, name, source.text) ?: return null
                // Function signatures do not prove the absence of other table members.
                return Module(file, source.version, contracts.exportedFunctions(name).asSequence())
            }
            val tokens = LayoutSource.sourceTokens(source.text)
            val scopes = LuaScopes(tokens)
            val exports = LuaChunk(tokens, scopes).exports() ?: return null
            Module(file, source.version, exports.functions(), exports)
        } catch (_: Exception) { null }
    }

    fun complete(root: String, path: String, text: String, caret: Int,
                 overlays: Map<File, String> = emptyMap()): Result? {
        if (!LuaDefinitions.consistent(File(path), text, overlays)) return null
        if (text.length > LIMIT || caret !in 2..text.length || !LuaDefinitions.inProject(root, path)) return null
        if (LayoutAssistance.resourcePrefix(text, caret) != null) {
            return try {
                val project = File(root)
                if (!File(path).toPath().startsWith(project.toPath().resolve("res/layout"))) return null
                val result = LayoutAssistance.resources(text, caret) { references(project, overlays) } ?: return null
                Result(result, resourceKeys = result.rows.mapTo(linkedSetOf()) { it.label },
                    resourceDrafts = ProjectResources.drafts(project, overlays))
            } catch (_: Exception) { null }
            catch (_: StackOverflowError) { null }
        }
        var start = caret
        while (start > 0 && (text[start - 1].isLetterOrDigit() || text[start - 1] == '_')) start--
        if (start < 2 || text[start - 1] !in ".:" || caret - start > 80) return null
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
            if (member < 0) return null
            val tokens = if (end == input.length) LuaCompletionSyntax.pendingCall(raw, member) else raw
            val snapshot = LuaCompletionSyntax.parse(tokens, text.substring(caret).isBlank(), end)
            if (member >= 4 && raw[member - 4].text == "res" && raw[member - 3].text == "." &&
                raw[member - 1].text == "." && com.nekolaska.editor.EditorDialect.usesNeLua(text) &&
                snapshot.scopes.index.globalResources(member - 4)) {
                val type = raw[member - 2].text
                val key = "@$type/"
                val rows = references(File(root), overlays).asSequence().filter { it.startsWith(key + prefix) }
                    .map { it.substring(key.length) }.filter { it != prefix }
                    .sorted().take(MAX_CHOICES).map { EditorCompletion.Row(it, "res.$type", it, it.length) }.toList()
                if (rows.isNotEmpty()) return Result(EditorCompletion.Result(start, rows),
                    resourceKeys = rows.mapTo(linkedSetOf()) { key + it.label },
                    resourceDrafts = ProjectResources.drafts(File(root), overlays))
            }
            val chunk = LuaChunk(snapshot.tokens, snapshot.scopes)
            val reads = chunk.memberReads()
            val direct = reads.firstOrNull { it.token === raw[member] }
            var details = emptyMap<String, String>()
            val (identity, candidates) = if (direct != null) {
                val module = load(File(root), File(path), direct.module, overlays) ?: return null
                module.identity(direct.module) to module.functions
            } else {
                val request = LuaModuleResult.request(snapshot, member, reads) ?: return null
                val result = LuaModuleChain(File(root), File(path))
                    .resolve(request, snapshot.tokens, chunk, overlays) ?: return null
                details = result.types
                result.identity to result.fields.asSequence()
            }
            val names = candidates.filter { it.length <= MAX_NAME && it.startsWith(prefix) && it != prefix }
                .filter { name ->
                    // Bracket keys may be valid type facts but invalid after a dot.
                    name.isNotEmpty() && name.all { it == '_' || it.isLetterOrDigit() } &&
                        !name.first().isDigit() && !LuaAstParser.reserved(name)
                }
                .sorted().take(MAX_CHOICES).toList()
            if (names.isEmpty()) return null
            Result(EditorCompletion.Result(start, names.map {
                EditorCompletion.Row(it, details[it].orEmpty(), it, it.length)
            }), identity)
        } catch (_: Exception) { null }
    }

    // One short-lived suggestion snapshot per typing burst. Never used to validate a build.
    private data class Suggestions(val project: File, val time: Long, val names: Set<String>)
    @Volatile private var recent: Suggestions? = null
    private fun references(project: File, overlays: Map<File, String>): Set<String> {
        if (overlays.isNotEmpty()) return ProjectResources.references(project, overlays)
        val now = System.nanoTime()
        recent?.let { if (project == it.project && now - it.time < 750_000_000L) return it.names }
        val names = ProjectResources.references(project)
        recent = Suggestions(project, now, names)
        return names
    }

    /** Report only direct calls against fully understood static function tables. */
    @JvmOverloads fun scanCalls(root: String, path: String, text: String,
                                overlays: Map<File, String> = emptyMap()): EditorDiagnostics.Report? {
        if (text.length > LIMIT || !LuaDefinitions.inProject(root, path)) return null
        if (!LuaDefinitions.consistent(File(path), text, overlays)) return null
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
                    modules[spec] = load(File(root), File(path), spec, overlays)?.takeIf { it.exports?.complete == true }
                }
                val module = modules[spec]
                if (module == null || read.token.text.length > MAX_NAME) {
                    partial = true
                    continue
                }
                checked++
                val key = read.token
                val exports = module.exports ?: continue
                if (exports[key.text] != null) continue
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
