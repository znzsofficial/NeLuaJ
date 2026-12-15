package com.nekolaska.editor

import com.androlua.layout.LayoutSource
import com.nekolaska.editor.LuaDefinitions.LIMIT
import com.nekolaska.editor.LuaDefinitions.inProject
import com.nekolaska.editor.LuaDefinitions.moduleFile
import com.nekolaska.io.FileMutationEngine
import org.luaj.LuaTable
import org.luaj.LuaValue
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
    internal class Result(val module: File, val version: String?, val origin: String?, val symbol: String) {
        val hits = mutableListOf<Hit>()
        var partial = false

        fun toLua(root: File) = LuaTable().apply {
            set("module", module.path)
            set("symbol", symbol)
            version?.let { set("moduleVersion", it) }
            origin?.let { set("origin", it) }
            if (partial) set("partial", LuaValue.TRUE)
            hits.forEachIndexed { i, hit ->
                set(i + 1, LuaTable().apply {
                    set("path", hit.file.path)
                    set("spec", hit.spec)
                    set("offset", hit.offset)
                    val location = "${hit.file.relativeTo(root).invariantSeparatorsPath}:${hit.line}:${hit.column}"
                    set("label", location)
                    hit.role?.let { set("role", it.substringBefore(' ')) }
                    hit.role?.substringAfter(" · ", "")?.takeIf { it.isNotEmpty() }?.let { set("type", it) }
                    hit.source?.let { set("source", it) }
                    hit.version?.let { set("version", it) }
                })
            }
        }
    }

    @JvmStatic fun search(root: String, path: String, text: String, caret: Int): LuaValue =
        find(File(root), File(path), text, caret)?.toLua(File(root)) ?: LuaValue.NIL

    // Recheck both module resolutions after the dialog. EditorUtil.load checks the hit's
    // version on the actual read. Session identity protects the live buffer in both roles.
    @JvmStatic fun confirm(root: String, path: String, list: LuaTable, hit: LuaTable): Boolean = try {
        val base = File(root)
        val module = File(list.get("module").checkjstring())
        val file = File(hit.get("path").checkjstring())
        if (hit.get("spec").checkjstring().isEmpty()) {
            // Only lexical hits use an empty spec. They never open another file.
            file == File(path) && module == file && inProject(root, path)
        } else inProject(root, path) && inProject(root, module.path) && inProject(root, file.path) &&
            moduleFile(base, file, hit.get("spec").checkjstring()) == module &&
            (module == File(path) ||
                moduleFile(base, File(path), list.get("origin").checkjstring()) == module &&
                LuaDefinitions.read(module)?.version == list.get("moduleVersion").checkjstring())
    } catch (_: Exception) { false }

    internal fun find(root: File, file: File, text: String, caret: Int): Result? = try {
        query(root, file, text, caret)
    } catch (_: Exception) { null }

    private fun query(root: File, file: File, text: String, caret: Int): Result? {
        if (text.length > LIMIT || caret !in 0..text.length || !inProject(root.path, file.path)) return null
        FileMutationEngine.path(file.path)
        val tokens = LuaBufferTokens.read(text)
        val index = tokens.indexOfFirst { it.kind == "name" && caret in it.start..it.end }
        val token = tokens.getOrNull(index) ?: return null
        val symbols = LuaLocalSymbols(tokens)
        val chunk = LuaChunk(tokens, symbols.scopes)
        val symbol = token.text
        val result = if (chunk.export(symbol)?.key == token.start) {
            Result(file, null, null, symbol)
        } else if (!chunk.member(index)) {
            return symbols.references(file, index)
        } else {
            val reads = chunk.memberReads(symbol)
            val spec = reads.firstOrNull { it.token == token }?.module ?: return null
            val module = moduleFile(root, file, spec) ?: return null
            val source = LuaDefinitions.read(module) ?: return null
            LuaChunk(LayoutSource.sourceTokens(source.text)).exportOffset(symbol) ?: return null
            Result(module, source.version, spec, symbol).apply { collect(root, file, null, reads) }
        }
        if (!result.partial) result.scan(root, file)
        return result
    }

    private fun Result.collect(root: File, file: File, version: String?, reads: List<LuaChunk.Read>) {
        val matches = mutableMapOf<String, Boolean>()
        for ((token, spec) in reads) {
            if (!matches.getOrPut(spec) {
                module.toPath().endsWith(spec.replace('.', '/') + ".lua") && moduleFile(root, file, spec) == module
            }) continue
            if (hits.size == MAX_HITS) {
                partial = true
                return
            }
            hits.add(Hit(file, version, spec, token.start, token.line, token.column))
        }
    }

    private fun Result.scan(root: File, current: File) {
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
                    val size = child.length()
                    if (size > minOf(LIMIT, remaining)) {
                        partial = true
                        continue
                    }
                    remaining -= size.toInt()
                    val source = LuaDefinitions.read(child, size.toInt())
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
