package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
import com.nekolaska.editor.LuaDefinitions.LIMIT
import com.nekolaska.editor.LuaDefinitions.inProject
import com.nekolaska.editor.LuaDefinitions.moduleFile
import com.nekolaska.io.FileMutationEngine
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** Lexical references in the live buffer or direct reads of a statically exported member. */
object LuaReferences {
    private const val MAX_ENTRIES = 2048
    private const val MAX_FILES = 256
    private const val MAX_BYTES = 4 * 1024 * 1024
    internal const val MAX_HITS = 128

    internal data class Hit(val file: File, val version: String?, val spec: String,
                            val offset: Int, val line: Int, val column: Int, val role: String? = null, val source: String? = null)
    internal class Result(val module: File, val version: String?, val origin: String?, val symbol: String,
                          val requester: File, val draft: String?) {
        val hits = mutableListOf<Hit>()
        var partial = false
    }

    // Check the module again when the user chooses a hit. The document service
    // verifies the target version as part of the actual read.
    internal fun confirm(root: File, current: File, module: File, origin: String?,
                         version: String?, file: File, spec: String, overlays: Map<File, String> = emptyMap()): Boolean {
        if (!inProject(root.path, current.path)) return false
        if (spec.isEmpty()) return file == current && module == file
        return inProject(root.path, module.path) && inProject(root.path, file.path) &&
            moduleFile(root, file, spec) == module && (module == current ||
                origin != null && version != null && moduleFile(root, current, origin) == module &&
                LuaDefinitions.read(module, overlays = overlays)?.version == version)
    }

    /** A click must still refer to both the same exporter and the same caller. */
    internal fun confirm(root: File, current: File, result: Result, hit: Hit,
                         overlays: Map<File, String> = emptyMap()): Boolean = try {
        current == result.requester && overlays[current] == result.draft && com.nekolaska.io.EditorDocuments.fits(overlays) &&
            result.hits.any { it === hit } &&
            confirm(root, current, result.module, result.origin, result.version, hit.file, hit.spec, overlays) &&
            (hit.file == current || hit.version != null && LuaDefinitions.read(hit.file, overlays = overlays)?.version == hit.version)
    } catch (_: Exception) { false }

    internal fun find(root: File, file: File, text: String, caret: Int,
                      overlays: Map<File, String> = emptyMap()): Result? = try {
        query(root, file, text, caret, overlays)
    } catch (_: Exception) { null }

    private fun query(root: File, file: File, text: String, caret: Int, overlays: Map<File, String>): Result? {
        if (!LuaDefinitions.consistent(file, text, overlays)) return null
        if (text.length > LIMIT || caret !in 0..text.length || !inProject(root.path, file.path)) return null
        FileMutationEngine.path(file.path)
        val tokens = LuaBufferTokens.read(text)
        val index = tokens.indexOfFirst { it.kind == "name" && caret in it.start..it.end }
        val token = tokens.getOrNull(index) ?: return null
        val symbols = LuaLocalSymbols(tokens)
        val chunk = LuaChunk(tokens, symbols.scopes)
        val symbol = token.text
        val result = if (chunk.export(symbol)?.key == token.start) {
            Result(file, null, null, symbol, file, overlays[file])
        } else if (!chunk.member(index)) {
            return symbols.references(file, index, overlays[file])
        } else {
            val reads = chunk.memberReads(symbol)
            val spec = reads.firstOrNull { it.token == token }?.module ?: return null
            val module = moduleFile(root, file, spec) ?: return null
            val source = LuaDefinitions.read(module, overlays = overlays) ?: return null
            LuaChunk(LayoutSource.sourceTokens(source.text)).exportOffset(symbol) ?: return null
            Result(module, source.version, spec, symbol, file, overlays[file]).apply { collect(root, file, null, reads) }
        }
        if (!result.partial) result.scan(root, file, overlays)
        return result
    }

    private fun Result.collect(root: File, file: File, version: String?, reads: List<LuaChunk.Read>) {
        val matches = mutableMapOf<String, Boolean>()
        for ((token, spec) in reads) {
            if (!matches.getOrPut(spec) {
                module in LuaDefinitions.moduleCandidates(root, file, spec) && moduleFile(root, file, spec) == module
            }) continue
            if (hits.size == MAX_HITS) {
                partial = true
                return
            }
            hits.add(Hit(file, version, spec, token.start, token.line, token.column))
        }
    }

    private fun Result.scan(root: File, current: File, overlays: Map<File, String>) {
        var entries = 0
        var files = 0
        var remaining = MAX_BYTES
        val dirs = ArrayDeque<File>()
        dirs.add(root)
        while (dirs.isNotEmpty()) {
            val dir = dirs.removeFirst()
            val children = mutableListOf<File>()
            try {
                FileMutationEngine.path(dir.path)
                Files.newDirectoryStream(dir.toPath()).use { stream ->
                    for (child in stream) {
                        if (++entries > MAX_ENTRIES) {
                            partial = true
                            break
                        }
                        children.add(child.toFile())
                    }
                }
            } catch (_: Exception) {
                partial = true
                continue
            }
            for (child in children.sortedBy { it.name }) {
                if (child == current || child == module) continue
                if (Files.isDirectory(child.toPath(), NOFOLLOW_LINKS)) {
                    dirs.add(child)
                    continue
                }
                if (child.extension != "lua" || !inProject(root.path, child.path)) continue
                if (++files > MAX_FILES || remaining == 0) {
                    partial = true
                    return
                }
                try {
                    // Charge even malformed input. Never read beyond the size we charged.
                    val draft = overlays[child]
                    val size = when {
                        draft == null -> child.length()
                        draft.length > LIMIT -> draft.length.toLong()
                        else -> draft.toByteArray().size.toLong()
                    }
                    if (size > minOf(LIMIT, remaining)) {
                        partial = true
                        continue
                    }
                    remaining -= size.toInt()
                    val source = LuaDefinitions.read(child, size.toInt(), overlays)
                    if (source == null) {
                        partial = true
                        continue
                    }
                    if (symbol !in source.text) continue
                    val reads = LuaChunk(LayoutSource.sourceTokens(source.text)).memberReads(symbol)
                    collect(root, child, source.version, reads)
                    if (hits.size == MAX_HITS && partial) return
                } catch (_: Exception) {
                    partial = true
                }
            }
            if (entries > MAX_ENTRIES) return
        }
    }
}
