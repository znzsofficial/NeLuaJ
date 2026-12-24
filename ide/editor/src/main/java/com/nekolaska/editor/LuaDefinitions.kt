package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
import com.nekolaska.layout.LayoutSource.Token
import com.nekolaska.language.ModernLua
import com.nekolaska.io.FileMutationEngine
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64

/** Static, project-local lookup. Offsets use the editor's UTF-16 coordinate system. */
object LuaDefinitions {
    internal const val LIMIT = 512 * 1024
    private val moduleName = Regex("[A-Za-z0-9_-]+(?:[./][A-Za-z0-9_-]+)*")
    internal data class Target(val path: String, val offset: Int, val version: String? = null)

    @JvmStatic fun inProject(root: String, path: String): Boolean = try {
        val project = File(root)
        val file = File(path)
        val base = project.toPath()
        val target = file.toPath()
        project.isAbsolute && base.normalize() == base && target.normalize() == target && target.startsWith(base) &&
            file.extension == "lua" && !Files.isSymbolicLink(base) &&
            generateSequence(target) { it.parent }.takeWhile { it != base }.none { Files.isSymbolicLink(it) } &&
            file.isFile && base.toRealPath().resolve(base.relativize(target)) == target.toRealPath()
    } catch (_: Exception) { false }

    internal fun resolve(root: File, file: File, source: String, caret: Int,
                         overlays: Map<File, String> = emptyMap()): Target? = try {
        lookup(root, file, source, caret, overlays)
    } catch (_: Exception) { null }

    internal fun consistent(file: File, source: String, overlays: Map<File, String>) =
        com.nekolaska.io.EditorDocuments.fits(overlays, file) && (overlays[file]?.let { it == source } ?: true)

    private fun lookup(root: File, file: File, source: String, caret: Int, overlays: Map<File, String>): Target? {
        if (!consistent(file, source, overlays)) return null
        if (source.length > LIMIT || caret !in 0..source.length || !inProject(root.path, file.path)) return null
        val raw = LuaBufferTokens.read(source)
        val token = raw.firstOrNull { caret in it.start..it.end && (it.kind == "name" || it.kind == "string") } ?: return null
        var tokens = raw
        if ((':' in source || "import" in source && "type" in source) && EditorDialect.usesNeLua(source)) {
            val analysis = ModernLua.analyze(source)
            val parsed = analysis.parsed
            if (parsed != null) {
                val code = parsed.tokens
                val imports = ImportedTypes(root, file, overlays)
                for (ref in parsed.typeImports.values) {
                    if (code[ref.token].start == token.start || code[ref.pathToken].start == token.start)
                        return imports.definition(ref)
                }
                var annotation = false
                var target: Target? = null
                parsed.visitAnnotationNames { use, shape ->
                    if (code[use].start == token.start) {
                        annotation = true
                        target = shape?.let { Target(file.path, code[it].start) }
                            ?: parsed.importAt(use)?.let(imports::definition)
                    }
                }
                if (annotation) return target
                // Bind values after erasing annotations. Their delimiters and arrows
                // are not expressions, and editorText preserves source coordinates.
                if (analysis.annotations.isNotEmpty() || parsed.returnTypes.isNotEmpty() || parsed.shapeNames.isNotEmpty() ||
                    parsed.typeImports.isNotEmpty())
                    tokens = LuaBufferTokens.read(analysis.editorText)
            }
        }
        val index = tokens.binarySearchBy(token.start) { it.start }
        if (index < 0 || tokens[index].text != token.text) return null
        val call = when {
            token.text == "require" -> index
            token.kind == "string" -> index - if (tokens.at(index - 1) == "(") 2 else 1
            else -> -1
        }
        val symbols = LuaLocalSymbols(tokens)
        val chunk = LuaChunk(tokens, symbols.scopes)
        if (call >= 0) {
            val module = moduleAt(tokens, call, chunk) ?: return null
            return moduleTarget(root, file, module, null, overlays)
        }
        if (token.kind != "name") return null
        val member = chunk.member(index)
        val start = if (member) index - 2 else index
        if (start < 0 || chunk.member(start)) return null
        if (member) {
            val read = chunk.memberReads(token.text).firstOrNull { it.token == token } ?: return null
            return moduleTarget(root, file, read.module, token.text, overlays)
        }
        // A dynamic call has no proven implementation. Plain reads and writes
        // can still navigate to lexical storage, even after reassignment.
        fun localTarget(): Target? {
            if (tokens.at(index + 1) in listOf("(", "{") || tokens.getOrNull(index + 1)?.kind == "string") return null
            val id = symbols.declaration(index) ?: return null
            if (id == index || tokens.at(id + 1) == "=" && tokens.at(id + 2) in listOf("require", "if", "?")) return null
            return Target(file.path, tokens[id].start)
        }
        val binding = chunk.binding(start) ?: return localTarget()
        if (chunk.localFunction(binding)) {
            return Target(file.path, tokens[binding].start)
        }
        if (tokens.at(binding + 1) != "=") return localTarget()
        if (tokens.at(binding + 2) == "function") return Target(file.path, tokens[binding].start)
        val module = moduleAt(tokens, binding + 2, chunk) ?: return localTarget()
        return moduleTarget(root, file, module, null, overlays)
    }

    private fun List<Token>.at(i: Int) = getOrNull(i)?.text

    internal fun moduleAt(tokens: List<Token>, i: Int, chunk: LuaChunk, allowSuffix: Boolean = false): String? = with(tokens) {
        if (at(i) != "require" || chunk.member(i)) return null
        val grouped = at(i + 1) == "("
        val arg = i + if (grouped) 2 else 1
        val literal = getOrNull(arg) ?: return null
        if (literal.kind != "string" || grouped && at(arg + 1) != ")") return null
        if (!allowSuffix && at(arg + if (grouped) 2 else 1) in listOf("..", ":", ".", "[", "(", "or", "and")) return null
        if (!chunk.globalRequire(i)) return null
        (literal.literal as? String)?.takeIf { it.length <= 240 && moduleName.matches(it) }
    }

    internal fun moduleCandidates(root: File, file: File, module: String): List<File> {
        if (module.length > 240 || !moduleName.matches(module)) return emptyList()
        val relative = module.replace('.', '/')
        return listOfNotNull(file.parentFile, root).distinct().flatMap {
            listOf(it.resolve("$relative.lua"), it.resolve("$relative/init.lua"))
        }
    }

    internal fun moduleFile(root: File, file: File, module: String): File? {
        val target = moduleCandidates(root, file, module)
            .filter { inProject(root.path, it.path) }.singleOrNull() ?: return null
        return target.takeUnless { it == file }
    }

    internal data class Source(val text: String, val version: String, val bytes: Int = text.toByteArray().size)

    internal fun draftVersion(bytes: ByteArray): String =
        "draft:" + Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))

    /** Only pass a resolved project file. Never let a malformed or oversized draft
     * silently fall through to disk. Its token cannot validate as a disk digest. */
    internal fun read(file: File, limit: Int = LIMIT, overlays: Map<File, String> = emptyMap()): Source? {
        if (!com.nekolaska.io.EditorDocuments.fits(overlays)) return null
        overlays[file]?.let { draft ->
            if (!Files.isRegularFile(FileMutationEngine.path(file.path), java.nio.file.LinkOption.NOFOLLOW_LINKS))
                return null
            val bytes = ProjectResources.encode(file.name, draft, limit)
            return Source(draft, draftVersion(bytes), bytes.size)
        }
        val snapshot = FileMutationEngine.inspect(file.path, null, limit, allowDirectory = false)
        val bytes = snapshot.bytes ?: return null
        val text = FileMutationEngine.decodeUtf8(bytes) ?: return null
        if ('\u0000' in text || text.startsWith('\u001b')) return null
        return Source(text, snapshot.version, bytes.size)
    }

    private fun moduleTarget(root: File, file: File, module: String, symbol: String?,
                             overlays: Map<File, String>): Target? {
        val target = moduleFile(root, file, module) ?: return null
        val snapshot = read(target, overlays = overlays) ?: return null
        val offset = if (symbol == null) 0 else LuaChunk(LayoutSource.sourceTokens(snapshot.text)).exportOffset(symbol) ?: return null
        return Target(target.path, offset, snapshot.version)
    }
}
