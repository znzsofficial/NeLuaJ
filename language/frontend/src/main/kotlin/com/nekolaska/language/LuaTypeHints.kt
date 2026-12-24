package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*
import com.nekolaska.language.LuaToken as Token

/** File-local hints keyed by declaration tokens, never by the spelling of a use.
 * Only read gaps in the lexer output, so quoted and long strings stay opaque. */
class LuaTypeHints private constructor(
    source: String, tokens: List<Token>, annotations: List<ModernLua.Annotation>,
    shapes: Map<String, Map<String, String>>, syntax: ModernLua.Parsed?
) {
    constructor(source: String, tokens: List<Token>, annotations: List<ModernLua.Annotation> = emptyList(),
        shapes: Map<String, Map<String, String>> = emptyMap()) : this(source, tokens, annotations, shapes, null)

    internal constructor(result: ModernLua.Result, syntax: ModernLua.Parsed) :
        this(result.editorText, syntax.tokens, result.annotations, result.shapes, syntax)

    private val conflictingShapes = linkedSetOf<String>()
    val shapeConflicts: Set<String> get() = conflictingShapes
    private val types = mutableMapOf<Int, String>()
    private val returns = mutableMapOf<Int, String>()
    private val classes = mutableMapOf<String, Map<String, String>?>()

    private val mismatches = mutableListOf<Int>()
    val conflicts: List<Int> get() = mismatches
    val hasReturns get() = returns.isNotEmpty()
    fun typeOf(id: Int): String? = types[id]
    fun returnType(id: Int): String? = returns[id]
    fun fields(type: String): Map<String, String>? = classes[type]

    init {
        if (source.length <= LuaLexer.MAX_BYTES && tokens.size <= Token.MAX_TOKENS &&
            "---@" in source && !scan(source, tokens, syntax)) {
            // A later duplicate could invalidate an earlier hint. Never keep a partial index.
            types.clear()
            returns.clear()
            classes.clear()
        }
        for ((name, fields) in shapes) {
            val doc = classes[name]
            if (name in classes && (doc == null || doc.size != fields.size || fields.any { (key, type) ->
                doc[key]?.let(LuaPrimitives::canonical) != LuaPrimitives.canonical(type)
            })) {
                conflictingShapes.add(name)
                classes[name] = null
            } else classes[name] = fields
        }
        if (annotations.isNotEmpty()) {
            val byPosition = annotations.associateBy { it.offset }
            for ((id, token) in tokens.withIndex()) {
                val annotation = byPosition[token.start] ?: continue
                if (annotation.name != token.text) continue
                val doc = types.put(id, annotation.type)
                if (doc != null && LuaPrimitives.canonical(doc) != LuaPrimitives.canonical(annotation.type)) {
                    mismatches.add(id)
                    types.remove(id)
                }
            }
        }
    }

    private class Doc(val tags: List<List<String>>, val className: String?)

    private fun scan(source: String, tokens: List<Token>, syntax: ModernLua.Parsed?): Boolean {
        // Projection masks comments inside defaults, shapes and interpolations. Only its gaps
        // are read; token spelling and declaration identities belong to the original parse.
        val pending = mutableMapOf<Int, Doc>()
        var start = 0
        var budget = 512
        for (i in 0..tokens.size) {
            val token = tokens.getOrNull(i)
            val stop = token?.start ?: source.length
            if (stop !in start..source.length) return false
            if (stop - start >= 4) {
                val gap = source.substring(start, stop)
                if ("---" in gap) {
                    val docs = mutableListOf<String>()
                    var line = i == 0
                    var p = 0
                    while (p < gap.length) {
                        val c = gap[p]
                        when {
                            c == '\r' || c == '\n' -> {
                                if (line) flush(docs)
                                line = true
                                p++
                                if (gap.getOrNull(p) == (if (c == '\r') '\n' else '\r')) p++
                            }
                            c.isWhitespace() || c == '\uFEFF' -> p++
                            else -> {
                                val block = longComment.matchAt(gap, p)
                                if (block != null) {
                                    flush(docs)
                                    val equals = block.groupValues[1]
                                    if (equals.length > 64) return false
                                    val close = "]$equals]"
                                    val end = gap.indexOf(close, block.range.last + 1)
                                    if (end < 0) return false
                                    p = end + close.length
                                } else {
                                    val from = p
                                    while (p < gap.length && gap[p] != '\r' && gap[p] != '\n') p++
                                    if (line && gap.startsWith("---", from)) {
                                        if (--budget < 0 || p - from > 512) return false
                                        docs.add(gap.substring(from + 3, p).trim())
                                    } else flush(docs)
                                }
                                line = false
                            }
                        }
                    }
                    val doc = flush(docs)
                    if (doc != null && line && token != null) {
                        if (syntax == null) attachLegacy(doc, tokens, i) else pending[i] = doc
                    }
                }
            }
            if (token != null) {
                if (token.end !in stop..source.length || token.end - stop != token.text.length ||
                    (syntax == null && !source.startsWith(token.text, stop))) return false
                start = token.end
            }
        }
        if (syntax != null && pending.isNotEmpty()) syntax.index.visit { node ->
            val doc = pending[node.start] ?: return@visit
            when (node) {
                is Local -> {
                    if (node.capture) return@visit
                    val id = node.names.singleOrNull()?.start ?: return@visit
                    attachType(doc, id)
                    val fn = node.values.firstOrNull() as? FunctionExpr ?: return@visit
                    if (fn.arrow == null && !fn.async) attachFunction(doc, tokens, id, fn)
                }
                is FunctionDecl -> {
                    if (node.function.async) return@visit
                    val id = (node.target as? Member)?.key?.start ?: node.target.start
                    if (node.local && tokens[id - 1].text == "local") attachType(doc, id)
                    attachFunction(doc, tokens, id, node.function)
                }
                is Import -> node.alias?.let { attachType(doc, it.start) }
                else -> Unit
            }
        }
        return true
    }

    private fun flush(docs: MutableList<String>): Doc? {
        if (docs.isEmpty()) return null
        val tags = docs.filter { it.startsWith('@') }.map { it.split(space, limit = 4) }
        docs.clear()
        val headers = tags.filter { it[0] == "@class" }
        val className = headers.singleOrNull()?.getOrNull(1)?.takeIf(typeName::matches)
        if (headers.isNotEmpty()) {
            val members = namedTypes(tags, "@field")
            for (header in headers) {
                val key = header.getOrNull(1) ?: continue
                classes[key] = if (key == className && key !in classes) members else null
            }
        }
        return if (tags.isEmpty()) null else Doc(tags, className)
    }

    private fun attachType(doc: Doc, id: Int) {
        val explicit = doc.tags.filter { it[0] == "@type" }
        val hint = if (explicit.isEmpty()) doc.className else simpleType(explicit)
        if (hint != null) types[id] = hint
    }

    private fun attachFunction(doc: Doc, tokens: List<Token>, id: Int, fn: FunctionExpr) {
        val args = mutableMapOf<String, Int>()
        for (param in fn.parameters) if (args.put(tokens[param.start].text, param.start) != null) return
        attachSignature(doc, id, args)
    }

    private fun attachLegacy(doc: Doc, tokens: List<Token>, start: Int) {
        fun at(i: Int) = tokens.getOrNull(i)?.text
        fun name(i: Int) = tokens.getOrNull(i)?.kind == "name"
        val local = at(start) == "local"
        val head = if (local) start + 1 else start
        val id: Int
        val open: Int
        if (at(head) == "function") {
            var key = head + 1
            if (!name(key)) return
            if (!local) {
                while (at(key + 1) == "." && name(key + 2)) key += 2
                if (at(key + 1) == ":" && name(key + 2)) key += 2
            }
            id = key
            open = key + 1
        } else {
            if (!local || !name(head) || at(head + 1) == ",") return
            id = head
            attachType(doc, id)
            open = if (at(id + 1) == "=" && at(id + 2) == "function") id + 3 else id + 1
        }
        if (at(open) != "(") return
        val args = mutableMapOf<String, Int>()
        var p = open + 1
        while (at(p) != ")") {
            if (at(p) == "..." && at(p + 1) == ")") break
            if (!name(p) || args.put(tokens[p].text, p) != null) return
            p++
            if (at(p) == ")") break
            if (at(p++) != "," || at(p) == ")") return
        }
        attachSignature(doc, id, args)
    }

    private fun attachSignature(doc: Doc, id: Int, args: Map<String, Int>) {
        simpleType(doc.tags.filter { it[0] == "@return" })?.let { returns[id] = it }
        val params = namedTypes(doc.tags, "@param") ?: return
        for ((key, type) in params) args[key]?.let { types[it] = type }
    }

    private fun supported(type: String) = typeName.matches(type.removeSuffix("?"))

    private fun simpleType(tags: List<List<String>>): String? {
        val tag = tags.singleOrNull() ?: return null
        return tag.getOrNull(1)?.takeIf { supported(it) && !continued(tag.getOrNull(2)) }
    }

    private fun namedTypes(tags: List<List<String>>, kind: String): Map<String, String>? {
        val result = linkedMapOf<String, String>()
        for (tag in tags) {
            if (tag[0] != kind) continue
            if (tag.size < 3 || !identifier.matches(tag[1]) || !supported(tag[2]) ||
                continued(tag.getOrNull(3)) || result.put(tag[1], tag[2]) != null) return null
        }
        return result.toMap()
    }

    private fun continued(text: String?) = text != null && text.isNotEmpty() && text[0] in "|,<[]?&"

    private companion object {
        val longComment = Regex("""--\[(=*)\[""")
        val space = Regex("""\s+""")
        val identifier = Regex("[a-zA-Z_][a-zA-Z_0-9]*")
        val typeName = Regex("""[a-zA-Z_][a-zA-Z_0-9]*(?:\.[a-zA-Z_][a-zA-Z_0-9]*)*""")
    }
}
