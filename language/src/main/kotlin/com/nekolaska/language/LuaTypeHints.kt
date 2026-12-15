package com.nekolaska.language

import com.nekolaska.language.LuaToken as Token

/** File-local hints keyed by declaration tokens, never by the spelling of a use.
 * Only read gaps in the lexer output, so quoted and long strings stay opaque. */
class LuaTypeHints(
    source: String, tokens: List<Token>, annotations: List<ModernLua.Annotation> = emptyList(),
    shapes: Map<String, Map<String, String>> = emptyMap()
) {
    private val conflictingShapes = linkedSetOf<String>()
    val shapeConflicts: Set<String> get() = conflictingShapes
    private val types = mutableMapOf<Int, String>()
    private val returns = mutableMapOf<Int, String>()
    private val classes = mutableMapOf<String, Map<String, String>?>()

    private val mismatches = mutableListOf<Int>()
    val conflicts: List<Int> get() = mismatches
    val hasReturns get() = returns.isNotEmpty()
    private val modern = NeLuaSource.enabled(source)
    fun typeOf(id: Int): String? = types[id]
    fun returnType(id: Int): String? = returns[id]
    fun fields(type: String): Map<String, String>? = classes[type]

    init {
        if (source.length <= LuaLexer.MAX_BYTES && tokens.size <= Token.MAX_TOKENS &&
            "---@" in source && !scan(source, tokens)) {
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

    private fun scan(source: String, tokens: List<Token>): Boolean {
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
                                if (line) flush(docs, tokens, null)
                                line = true
                                p++
                                if (gap.getOrNull(p) == (if (c == '\r') '\n' else '\r')) p++
                            }
                            c.isWhitespace() || c == '\uFEFF' -> p++
                            else -> {
                                val block = longComment.matchAt(gap, p)
                                if (block != null) {
                                    flush(docs, tokens, null)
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
                                    } else flush(docs, tokens, null)
                                }
                                line = false
                            }
                        }
                    }
                    flush(docs, tokens, i.takeIf { line && token != null })
                }
            }
            if (token != null) {
                if (token.end !in stop..source.length || token.end - stop != token.text.length ||
                    !source.startsWith(token.text, stop)) return false
                start = token.end
            }
        }
        return true
    }

    private fun flush(docs: MutableList<String>, tokens: List<Token>, declaration: Int?) {
        if (docs.isEmpty()) return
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
        val start = declaration ?: return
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
            val explicit = tags.filter { it[0] == "@type" }
            val hint = if (explicit.isEmpty()) className else simpleType(explicit)
            if (hint != null) types[id] = hint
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
        simpleType(tags.filter { it[0] == "@return" })?.let { returns[id] = it }
        val params = namedTypes(tags, "@param") ?: return
        for ((key, type) in params) args[key]?.let { types[it] = type }
    }

    private fun supported(type: String) = typeName.matches(if (modern) type.removeSuffix("?") else type)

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
