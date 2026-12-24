package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource.Token

/** Inspect one provider at a time, returning a shape or exact next call. No provider
 * variables, token indices or scopes are ever mixed into the consumer. */
internal class LuaModuleResult private constructor(
    val read: LuaChunk.Read, val methodsOnly: Boolean, val fields: List<String>, val awaited: Boolean
) {
    companion object {
        // Both the editor buffer and an imported file may contain a local
        // wrapper. Only a complete, direct, single-result call can forward.
        private fun unwrap(expr: LuaValueSyntax.Expr, tokens: List<Token>, scopes: LuaScopes): LuaValueSyntax.Expr? {
            var current = expr
            var hops = 0
            while (tokens[current.start].kind == "name" && tokens.getOrNull(current.start + 1)?.text == "(" &&
                scopes.functionEnd(current.start + 1) == current.stop - 1) {
                if (++hops > 4) return null
                val id = scopes.binding(current.start) ?: return null
                val fn = scopes.flow.function(id) ?: return null
                if (fn.end >= current.start) return null
                current = scopes.flow.returns(fn)?.singleOrNull() ?: return null
            }
            return current
        }

        fun request(snapshot: LuaCompletionSyntax, member: Int, reads: List<LuaChunk.Read>): LuaModuleResult? {
            val tokens = snapshot.tokens
            val scopes = snapshot.scopes
            var use = member - 2
            if (use < 0 || !scopes.field(member)) return null
            val fields = ArrayDeque<String>()
            while (scopes.field(use)) {
                if (use < 2 || tokens[use - 1].text != "." || fields.size == 3) return null
                fields.addFirst(tokens[use].text)
                use -= 2
            }
            val id = scopes.binding(use) ?: return null
            if (id < 1 || id + 3 >= use || tokens[id - 1].text != "local" || tokens[id + 1].text != "=" ||
                scopes.conditionalImport(id)) return null
            val awaited = tokens[id + 2].text == "await" && tokens[id + 3].kind == "name"
            val start = if (awaited) id + 3 else id + 2
            if (tokens[start + 1].text !in setOf(".", "(")) return null
            val expression = scopes.syntax.expression(start)
            if (expression.stop > use || tokens[expression.stop].text == ",") return null
            val call = unwrap(expression, tokens, scopes) ?: return null
            val key = call.start + 2
            if (key + 1 >= call.stop || tokens[key - 1].text != "." ||
                scopes.functionEnd(key + 1) != call.stop - 1) return null
            val close = tokens[call.stop - 1]
            if (close.start == close.end) return null
            val read = reads.firstOrNull { it.call && it.token === tokens[key] } ?: return null
            if (!LuaTableWrites(tokens, scopes).untouched(id, use, fields.firstOrNull())) return null
            // An EOF placeholder call has zero width and does not imply a method.
            val next = tokens.getOrNull(member + 1)
            val method = tokens[member - 1].text == ":" ||
                next != null && next.text == "(" && next.end > next.start
            return LuaModuleResult(read, method, fields.toList(), awaited)
        }
    }

    sealed interface Step
    class Fields(val names: List<String>) : Step
    class Forward(val spec: String, val symbol: String) : Step

    fun inspect(symbol: String, tokens: List<Token>, scopes: LuaScopes, chunk: LuaChunk): Step? {
        // A pure module re-export must own the entire file.
        if (tokens.firstOrNull()?.text == "return" && tokens.getOrNull(1)?.text == "require") {
            val stop = tokens.size - if (tokens.last().text == ";") 1 else 0
            val expected = if (tokens.getOrNull(2)?.text == "(") 5 else 3
            if (stop != expected) return null
            return Forward(LuaDefinitions.moduleAt(tokens, 1, chunk) ?: return null, symbol)
        }
        val offset = chunk.export(symbol)?.offset ?: return null
        val key = tokens.indexOfFirst { it.start == offset }
        if (key < 0) return null
        fun at(i: Int) = tokens.getOrNull(i)?.text
        val fn = when {
            at(key - 3) == "function" && at(key - 1) == "." -> scopes.syntax.function(key - 3)
            at(key + 1) == "=" && at(key + 2) == "function" -> scopes.syntax.function(key + 2)
            else -> scopes.flow.function(key)
        } ?: return null
        val paths = scopes.flow.returns(fn)?.map { unwrap(it, tokens, scopes) ?: return null } ?: return null
        val path = paths.singleOrNull()
        if (path != null && at(path.start) != "{") {
            val start = path.start
            val inline = at(start) == "require"
            val dot = if (inline) start + (if (at(start + 1) == "(") 4 else 2) else start + 1
            if (at(dot) != "." || at(dot + 2) != "(" || scopes.functionEnd(dot + 2) != path.stop - 1)
                return null
            val keyToken = tokens[dot + 1]
            val spec = if (inline) LuaDefinitions.moduleAt(tokens, start, chunk, allowSuffix = true)
                else chunk.memberReads().singleOrNull { it.call && it.token === keyToken }?.module
            return Forward(spec ?: return null, keyToken.text)
        }
        val tables = paths.map { expr ->
            if (at(expr.start) != "{" || scopes.functionEnd(expr.start) != expr.stop - 1) return null
            scopes.syntax.table(expr.start)?.fields ?: return null
        }
        val values = LuaLocalValues(tokens, scopes)
        return Fields(tables.first().keys.filter { name ->
            tables.all { fields ->
                val expr = fields[name] ?: return@all false
                val type = values.fieldType(expr) ?: return@all false
                type != "nil" && (!methodsOnly || type == "function")
            }
        })
    }
}
