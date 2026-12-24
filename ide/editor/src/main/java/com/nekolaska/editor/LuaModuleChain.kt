package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
import com.nekolaska.layout.LayoutSource.Token
import com.nekolaska.language.ApplicationModules
import com.nekolaska.language.ModuleContracts
import com.nekolaska.language.NeLuaSource
import java.io.File

/** Query-local dependency trace. A forwarder has one proven target. Every
 * resolution and subsequent recheck starts from the actual importing file. */
internal class LuaModuleChain(private val root: File, private val current: File) {
    data class Link(val spec: String, val file: File, val version: String)
    class Result(val identity: List<Link>, val fields: List<String>, val types: Map<String, String> = emptyMap())

    companion object {
        const val MAX_FILES = 4

        fun contracts(root: File, file: File, name: String, source: String): ModuleContracts? {
            val path = file.relativeTo(root).invariantSeparatorsPath
            if (ApplicationModules.name(path) != name) return null
            return ModuleContracts().apply { analyze(path, source) }
        }

        fun valid(root: File, current: File, links: List<Link>, overlays: Map<File, String> = emptyMap()): Boolean {
            if (links.size !in 1..MAX_FILES || !LuaDefinitions.inProject(root.path, current.path)) return false
            val seen = mutableSetOf(current)
            var importer = current
            for (link in links) {
                val file = LuaDefinitions.moduleFile(root, importer, link.spec) ?: return false
                if (!seen.add(file) || file != link.file ||
                    LuaDefinitions.read(file, overlays = overlays)?.version != link.version) return false
                importer = file
            }
            return true
        }
    }

    private val seen = mutableSetOf(current)
    private val possibleImports = mutableSetOf<File>()

    // An extra require may expose the same mutable table under a different
    // spelling. Record candidate paths without touching any unrelated files.
    private fun uniqueImport(importer: File, tokens: List<Token>, chunk: LuaChunk, target: File): Boolean {
        if (target in possibleImports) return false
        var matches = 0
        for (i in tokens.indices) {
            if (tokens[i].text != "require" || chunk.member(i) || !chunk.globalRequire(i)) continue
            val name = LuaDefinitions.moduleAt(tokens, i, chunk, allowSuffix = true) ?: return false
            val candidates = LuaDefinitions.moduleCandidates(root, importer, name)
            if (target in candidates) matches++
            possibleImports.addAll(candidates)
            if (possibleImports.size > 128) return false
        }
        return matches == 1
    }

    fun resolve(request: LuaModuleResult, consumer: List<Token>, caller: LuaChunk,
                overlays: Map<File, String> = emptyMap()): Result? {
        var importer = current
        var spec = request.read.module
        var symbol = request.read.token.text
        var tokens = consumer
        var chunk = caller
        val links = ArrayList<Link>(MAX_FILES)
        repeat(MAX_FILES) {
            val file = LuaDefinitions.moduleFile(root, importer, spec) ?: return null
            if (!seen.add(file) || !uniqueImport(importer, tokens, chunk, file)) return null
            val source = LuaDefinitions.read(file, overlays = overlays) ?: return null
            links.add(Link(spec, file, source.version))
            // A modern provider owns its return contract. Do not fall through to
            // the legacy literal-table heuristic on a rejected or async call.
            if (EditorDialect.usesNeLua(source.text)) {
                val name = spec.replace('/', '.')
                val index = contracts(root, file, name, source.text) ?: return null
                val types = index.returnFields(name, symbol, request.fields, awaited = request.awaited)
                val fields = types.keys.filter { !request.methodsOnly || types[it] == "function" }
                return Result(links, fields, types)
            }
            if (request.awaited || request.fields.isNotEmpty()) return null
            importer = file
            tokens = LayoutSource.sourceTokens(source.text)
            val scopes = LuaScopes(tokens)
            chunk = LuaChunk(tokens, scopes)
            val forward = request.inspect(symbol, tokens, scopes, chunk) ?: return null
            when (forward) {
                is LuaModuleResult.Fields -> return Result(links, forward.names)
                is LuaModuleResult.Forward -> {
                    spec = forward.spec
                    symbol = forward.symbol
                }
            }
        }
        return null
    }
}
