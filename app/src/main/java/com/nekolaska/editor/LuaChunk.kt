package com.nekolaska.editor

import com.androlua.layout.LayoutSource.Token

/** Conservative facts about a single token stream. Ambiguous bindings never fall back to globals. */
internal class LuaChunk(private val tokens: List<Token>) {
    private fun at(i: Int) = tokens.getOrNull(i)?.text
    private fun name(i: Int) = tokens.getOrNull(i)?.takeIf { it.kind == "name" }?.text
    fun member(i: Int) = scopes.field(i)
    private fun assignment(i: Int) = at(i) == "=" && at(i + 1) != "="
    private val scopes = LuaScopes(tokens)
    private val depth = scopes.depth

    fun globalRequire(i: Int) = scopes.globalRequire(i)

    fun localFunction(id: Int) = when {
        at(id + 1) == "(" -> at(id - 1) == "local" || at(id - 1) == "function" && at(id - 2) == "local"
        else -> at(id - 1) == "local" && assignment(id + 1) && directLambda(id + 2)
    }

    private fun directLambda(i: Int) = scopes.lambdaEnd(i)?.let { at(it) == ";" || endsValue(it + 1) } == true

    fun binding(i: Int): Int? {
        val id = scopes.binding(i) ?: return null
        return id.takeIf { at(it - 1) == "local" || at(it - 2) == "local" && at(it - 1) == "function" }
    }

    private fun writesMember(i: Int, symbol: String): Boolean {
        if (at(i + 1) == "[") return true
        return member(i + 2) && at(i + 2) == symbol &&
            (at(i - 1) == "function" || scopes.assignmentAt(i + 3) || scopes.possibleAssignmentComma(i + 3))
    }

    data class Read(val token: Token, val module: String, val call: Boolean)

    // Unlike a jump at one caret, a project query must not rescan every prefix for every use.
    // Invalidate the whole binding even for later writes (a closure may run after them).
    fun memberReads(symbol: String? = null): List<Read> {
        val imports = mutableMapOf<Int, String>()
        val unsafe = mutableSetOf<String>()
        val reads = mutableListOf<Read>()
        for (i in tokens.indices) {
            val owner = name(i) ?: continue
            if (member(i)) continue
            if (owner == "require" && i - 2 !in imports) {
                // A second literal import may escape through a wrapper or be indexed directly.
                LuaDefinitions.moduleAt(tokens, i, this, allowSuffix = true)?.let { unsafe.add(it.replace('.', '/')) }
            }
            if (at(i - 1) == "local" && assignment(i + 1) && !scopes.conditionalImport(i)) {
                val module = LuaDefinitions.moduleAt(tokens, i + 2, this) ?: continue
                val next = i + if (at(i + 3) == "(") 6 else 4
                if (endsValue(next)) imports[i] = module.replace('.', '/')
            } else {
                // Two direct imports can point to the same mutable module table.
                val receiver = scopes.possibleReceiver(i)
                val spec = imports[receiver ?: scopes.declaration(i)] ?: continue
                val key = name(i + 2)
                if (!member(i + 2) || key == null || writesMember(i, symbol ?: key)) unsafe.add(spec)
                else if (receiver == null && (symbol == null || key == symbol)) {
                    reads.add(Read(tokens[i + 2], spec, at(i + 3) == "("))
                }
            }
        }
        return reads.filterNot { it.module in unsafe }
    }

    // After a literal require or lambda, accept a proven question statement or
    // a name that does not continue the expression as a logical operator.
    private fun endsValue(next: Int) = next == tokens.size || at(next) == ";" || scopes.questionStatement(next) ||
        name(next) != null && at(next) !in listOf("and", "or")

    data class Export(val key: Int, val offset: Int)

    // A key with an unknown value is distinct from an absent key. A second
    // assignment never reinstates an ambiguous definition.
    class Exports {
        private val fields = mutableMapOf<String, Export?>()
        fun add(key: String, position: Int, offset: Int?) {
            fields[key] = if (key in fields || offset == null) null else Export(position, offset)
        }
        operator fun get(key: String) = fields[key]
        fun functions() = fields.asSequence().filter { it.value != null }.map { it.key }
        val complete get() = fields.values.none { it == null }
    }

    fun exportOffset(symbol: String) = export(symbol)?.offset
    fun export(symbol: String) = exports()?.get(symbol)

    fun exports(): Exports? {
        val last = tokens.lastIndex - if (at(tokens.lastIndex) == ";") 1 else 0
        val ret = scopes.moduleReturns.singleOrNull()?.takeIf { depth[it] == 0 } ?: return null
        if (at(ret + 1) == "{" && at(last) == "}") return tableExports(ret, last)
        if (ret + 1 != last) return null
        if (name(last) == null) return null
        val declaration = binding(last) ?: return null
        if (!assignment(declaration + 1) || at(declaration + 2) != "{" || at(declaration + 3) != "}") return null
        if (at(declaration + 4) in listOf("and", "or", ".", "[", "(", "..")) return null
        val result = Exports()
        for (i in declaration + 4 until ret) {
            if (scopes.declaration(i) != declaration && scopes.possibleReceiver(i) != declaration) continue
            // Escaping the table through an alias or a call can introduce invisible writes.
            if (!member(i + 2) || at(i + 1) == "[") return null
            val symbol = name(i + 2) ?: return null
            if (!writesMember(i, symbol)) continue
            val method = at(i - 1) == "function"
            val offset = when {
                depth[if (method) i - 1 else i] != 0 -> null
                method && at(i + 3) == "(" && scopes.functionEnd(i - 1) != null -> tokens[i + 2].start
                at(i + 1) != "." || !assignment(i + 3) -> null
                directLambda(i + 4) -> tokens[i + 2].start
                at(i + 4) == "function" && at(i + 5) == "(" -> {
                    val end = scopes.functionEnd(i + 4) ?: return null
                    tokens[i + 2].start.takeIf { endsStatement(end + 1) }
                }
                endsStatement(i + 5) -> functionOffset(i + 4)
                else -> null
            }
            result.add(symbol, tokens[i + 2].start, offset)
        }
        return result
    }

    private fun endsStatement(i: Int) = scopes.questionStatement(i) || at(i) == ";" || at(i) == "return" || at(i) == "local" ||
        at(i) == "function" || name(i) != null && at(i) !in listOf("or", "and") &&
        (assignment(i + 1) || at(i + 1) == ".")

    // Only accept flat, named fields. A computed key could overwrite any preceding field.
    private fun tableExports(ret: Int, last: Int): Exports? {
        val result = Exports()
        var i = ret + 2
        while (i < last) {
            val key = name(i) ?: return null
            val position = tokens[i].start
            val value = i + 2
            if (!assignment(i + 1) || value >= last) return null
            if (at(value) == "function") {
                // Skip the paired body, including nested returns and field separators.
                // An anonymous function has no other declaration to navigate to.
                if (at(value + 1) != "(") return null
                val end = scopes.functionEnd(value) ?: return null
                if (end >= last) return null
                result.add(key, position, position)
                i = end + 1
            } else {
                if (tokens[value].kind !in listOf("name", "number", "string")) return null
                result.add(key, position, functionOffset(value))
                i = value + 1
            }
            if (i == last) break
            if (at(i) != "," && at(i) != ";") return null
            i++
        }
        return result
    }

    private fun functionOffset(value: Int): Int? {
        val declaration = binding(value) ?: return null
        if (!localFunction(declaration)) return null
        return tokens[declaration].start
    }
}
