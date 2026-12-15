package com.nekolaska.editor

import com.androlua.layout.LayoutSource
import com.androlua.layout.LayoutSource.Token
import org.luaj.LuaTable
import java.io.File

/** Query-local dependency trace. A forwarder has one proven target. Every
 * resolution and subsequent recheck starts from the actual importing file. */
internal class LuaModuleChain(private val root: File, private val current: File) {
    class Result(val identity: LuaTable, val fields: List<String>)

    companion object {
        private const val MAX_FILES = 4

        fun identity(spec: String, file: File, version: String) = LuaTable().apply {
            set("spec", spec)
            set("module", file.path)
            set("version", version)
        }

        fun valid(root: File, current: File, item: LuaTable): Boolean {
            if (!LuaDefinitions.inProject(root.path, current.path)) return false
            val seen = mutableSetOf(current)
            var importer = current
            var link = item
            repeat(MAX_FILES) {
                val file = LuaDefinitions.moduleFile(root, importer, link.get("spec").checkjstring()) ?: return false
                if (!seen.add(file) || file.path != link.get("module").checkjstring() ||
                    LuaDefinitions.read(file)?.version != link.get("version").checkjstring()) return false
                val next = link.get("dependency")
                if (next.isnil()) return true
                link = next.checktable()
                importer = file
            }
            return false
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
            val relative = name.replace('.', '/') + ".lua"
            val local = importer.parentFile?.resolve(relative) ?: return false
            val shared = root.resolve(relative)
            if (target == local || target == shared) matches++
            possibleImports.add(local)
            possibleImports.add(shared)
            if (possibleImports.size > 128) return false
        }
        return matches == 1
    }

    fun resolve(request: LuaModuleResult, consumer: List<Token>, caller: LuaChunk): Result? {
        var importer = current
        var spec = request.read.module
        var symbol = request.read.token.text
        var tokens = consumer
        var chunk = caller
        var first: LuaTable? = null
        var previous: LuaTable? = null
        repeat(MAX_FILES) {
            val file = LuaDefinitions.moduleFile(root, importer, spec) ?: return null
            if (!seen.add(file) || !uniqueImport(importer, tokens, chunk, file)) return null
            val source = LuaDefinitions.read(file) ?: return null
            val link = identity(spec, file, source.version)
            if (first == null) first = link
            previous?.set("dependency", link)
            previous = link
            importer = file
            tokens = LayoutSource.sourceTokens(source.text)
            val scopes = LuaScopes(tokens)
            chunk = LuaChunk(tokens, scopes)
            val forward = request.inspect(symbol, tokens, scopes, chunk) ?: return null
            when (forward) {
                is LuaModuleResult.Fields -> return Result(checkNotNull(first), forward.names)
                is LuaModuleResult.Forward -> {
                    spec = forward.spec
                    symbol = forward.symbol
                }
            }
        }
        return null
    }
}
