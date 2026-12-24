package com.nekolaska.editor

import com.nekolaska.language.ApplicationModules
import com.nekolaska.language.ModernLua
import com.nekolaska.language.NeLuaSource
import java.io.File

/** Type-only imports bind simple annotation names, never value or Java receivers. */
internal fun ModernLua.Parsed.importAt(index: Int): ModernLua.TypeImport? {
    if (tokens.getOrNull(index - 1)?.text == "." || tokens.getOrNull(index + 1)?.text in listOf(".", "<")) return null
    return typeImports[tokens[index].text]
}

/** One query, including any private recovery parse. Keep project facts out of SourceSnapshot. */
internal class ImportedTypes(private val root: File, private val file: File, private val overlays: Map<File, String>) {
    private class Module(val link: LuaModuleChain.Link, val offsets: Map<String, Int>, val names: Set<String>,
                         val shapes: Map<String, Map<String, String>>)
    private val modules = mutableMapOf<String, Module?>()
    private var remaining = ApplicationModules.MAX_BYTES

    private fun load(spec: String): Module? {
        if (spec in modules) return modules[spec]
        if (modules.size >= 16 || Thread.currentThread().isInterrupted || !LuaDefinitions.inProject(root.path, file.path)) return null
        modules[spec] = null
        val target = LuaDefinitions.moduleFile(root, file, spec) ?: return null
        if (ApplicationModules.name(target.relativeTo(root).invariantSeparatorsPath) != spec || remaining <= 0) return null
        val source = LuaDefinitions.read(target, minOf(remaining, LuaDefinitions.LIMIT), overlays) ?: return null
        remaining -= source.bytes
        val result = NeLuaSource.analyze(source.text)
        if (result.issues.isNotEmpty()) return null
        val syntax = result.parsed ?: return null
        val offsets = syntax.exportedTypes.associateWith { syntax.tokens[syntax.shapeNames.getValue(it)].start }
        return Module(LuaModuleChain.Link(spec, target, source.version), offsets,
            syntax.shapeNames.keys + syntax.typeImports.keys, result.shapes.filterKeys { it in offsets })
            .also { modules[spec] = it }
    }

    fun definition(ref: ModernLua.TypeImport): LuaDefinitions.Target? {
        val module = load(ref.module) ?: return null
        val offset = module.offsets[ref.name] ?: return null
        return LuaDefinitions.Target(module.link.file.path, offset, module.link.version)
    }

    /** Only a parsed top-level type path can request exports. Repair a missing
     * closing quote in the probe, leaving the user's quote and caret alone. */
    fun pathRows(document: SourceSnapshot, caret: Int): List<NativeCompletion.Row> {
        val text = document.source
        val path = LuaClassPath.locate(text, caret) ?: return emptyList()
        val quote = text.getOrNull(path.start - 1)
        if (quote != '\'' && quote != '"' || '.' !in path.prefix || path.end + 1 < caret) return emptyList()
        val prefix = path.prefix.substringAfterLast('.')
        val start = path.end - prefix.length
        val probe = document.sample(start, path.end, if (text.getOrNull(path.end) == quote) "_" else "_$quote")
        val parsed = probe.analysis.parsed ?: return emptyList()
        val ref = parsed.typeImports.values.firstOrNull { parsed.tokens[it.pathToken].start == path.start - 1 }
            ?: return emptyList()
        val module = load(ref.module) ?: return emptyList()
        return module.offsets.keys.asSequence().filter {
            it.startsWith(prefix, true) && it != prefix && it.length <= EditorDiagnostics.MAX_SYMBOL &&
                (ref.token != ref.pathToken || it !in parsed.shapeNames && it !in parsed.typeImports)
        }.take(EditorCompletion.MAX_CHOICES).map { name ->
            NativeCompletion.Row(name, "type", "${ref.module}.$name",
                replacement = NativeCompletion.Replacement(start, path.end, name, caret + name.length - prefix.length))
        }.toList()
    }

    fun annotationRows(document: SourceSnapshot, start: Int, caret: Int): List<NativeCompletion.Row> {
        val text = document.source
        if (caret - start !in 1..80 || text.getOrNull(caret)?.let { it.isLetterOrDigit() || it == '_' } == true)
            return emptyList()
        var before = start - 1
        while (before >= 0 && text[before].isWhitespace()) before--
        if (before < 0 || text[before] !in ":<,(>") return emptyList()
        val parsed = document.analysis.parsed ?: document.member(caret, false).balanced(false)?.analysis?.parsed
            ?: return emptyList()
        var annotation = false
        parsed.visitAnnotationNames { id, _ ->
            if (parsed.tokens[id].start == start && parsed.tokens.getOrNull(id + 1)?.text !in listOf(".", "<")) annotation = true
        }
        if (!annotation) return emptyList()
        val prefix = text.substring(start, caret)
        return parsed.typeImports.entries.asSequence().filter { (alias, ref) ->
            alias.startsWith(prefix, true) && alias != prefix && alias.length <= EditorDiagnostics.MAX_SYMBOL &&
                load(ref.module)?.offsets?.containsKey(ref.name) == true
        }.take(EditorCompletion.MAX_CHOICES).map { (alias, ref) ->
            NativeCompletion.Row(alias, "type", "${ref.module}.${ref.name}",
                replacement = NativeCompletion.Replacement(start, caret, alias, start + alias.length))
        }.toList()
    }

    fun check(other: ((Map<File, String>) -> Boolean)?): ((Map<File, String>) -> Boolean)? {
        val links = modules.values.mapNotNull { it?.link }
        if (links.isEmpty()) return other
        val project = root
        val current = file
        return { drafts -> other?.invoke(drafts) != false && links.all {
            LuaModuleChain.valid(project, current, listOf(it), drafts)
        } }
    }

    fun bind(result: ModernLua.Result): ModernLua.Result {
        val imports = result.parsed?.typeImports ?: return result
        if (imports.isEmpty() || imports.size > 128 || imports.keys.any { it.length > EditorDiagnostics.MAX_SYMBOL }) return result
        val shapes = result.shapes.toMutableMap()
        var budget = ApplicationModules.MAX_BYTES
        for ((spec, entries) in imports.entries.groupBy { it.value.module }) {
            val module = load(spec) ?: continue
            val aliases = entries.filter { it.value.name in module.offsets }.groupBy({ it.value.name }, { it.key })
            if (aliases.isEmpty()) continue
            // A sibling export is reachable through a field, but cannot be named
            // by an unqualified annotation without its own import. Use a key that
            // cannot be spelled as a source type (including pkg.Row).
            val keys = module.offsets.keys.associateWith { aliases[it]?.first() ?: "$spec::$it" }
            for ((export, fields) in module.shapes) {
                val schema = fields.mapValues { (_, type) ->
                    budget -= type.length + 1
                    if (budget < 0) return result
                    name.replace(type) { match ->
                        val key = match.value
                        val local = when {
                            key == "Map" && type.getOrNull(match.range.last + 1) == '<' -> key
                            key in keys -> keys.getValue(key)
                            key in module.names || key in result.shapes || key in imports -> "…"
                            else -> key
                        }
                        budget -= local.length
                        local
                    }
                }
                if (budget < 0) return result
                shapes[keys.getValue(export)] = schema
                for (alias in aliases[export].orEmpty()) shapes[alias] = schema
            }
        }
        return if (shapes.size == result.shapes.size) result else result.copy(shapes = shapes)
    }

    private companion object {
        val name = Regex("[\\p{L}_][\\p{L}\\p{N}_.]*")
    }
}
