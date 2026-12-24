package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource.Token
import com.nekolaska.editor.LuaValueSyntax.Expr

/** Shared mutation checks for literal tables, prototypes and factory results. */
internal class LuaTableWrites(private val tokens: List<Token>, private val scopes: LuaScopes) {
    private val syntax get() = scopes.syntax
    private fun at(i: Int) = tokens.getOrNull(i)?.text
    private fun kind(i: Int) = tokens.getOrNull(i)?.kind

    fun untouched(id: Int, use: Int, child: String? = null) = collect(id, emptyList(), null, use, child, null)

    // Track the entire alias family, including sibling aliases. Unknown calls can
    // mutate a table. Only collect unique static writes to the original fresh table.
    fun collect(id: Int, origins: List<LuaLocalValues.Origin>, assignment: LuaScopes.Assignment?, use: Int,
                        child: String?, fields: MutableMap<String, Expr>?, links: Set<Int> = emptySet()): Boolean {
        val initial = fields?.size ?: 0
        val written = fields?.keys.orEmpty().toMutableSet()
        var hasJump = false
        val family = mutableSetOf(id)
        val source = assignment?.paths?.singleOrNull()
        var root = source?.let { scopes.binding(it.start) } ?: id
        family.add(root)
        while (origins.isNotEmpty() && (assignment == null || root != id) && at(root - 1) == "local" && at(root + 1) == "=" && at(root + 3) != "(") {
            root = scopes.binding(root + 2) ?: break
            if (!family.add(root)) return false
        }
        // Validate all origins in a single pass. Returning a fresh local to its
        // caller is the only permitted escape for a factory-created table.
        val returns = mutableSetOf<Int>()
        for ((table, returnedAt) in origins) {
            if (at(table - 1) == "=" && at(table - 3) == "local") family.add(table - 2)
            if (returnedAt >= 0) returns.add(returnedAt)
        }
        for (i in tokens.indices) {
            if (at(i) == "goto" || at(i) == "::" || at(i) == "defer") hasJump = true
            if (scopes.possibleReceiver(i) in family) return false
            val owner = scopes.declaration(i)
            if (owner !in family || i in returns || i in links) continue
            if (assignment != null) {
                if (owner == id && at(i + 1) == "=") continue
                if (i == source?.start && source.stop == i + 1) continue
            }
            when {
                scopes.field(i + 2) -> {
                    val method = at(i - 1) == "function"
                    val key = at(i + 2)
                    // A later unfinished dot is not a write to this binding.
                    if (key == null && !method && at(i + 1) == ".") continue
                    if (key == null || kind(i + 2) != "name") return false
                    if (scopes.possibleAssignmentComma(i + 3)) return false
                    if (!method && !scopes.assignmentAt(i + 3)) {
                        // A nested table can escape through a field read.
                        if (child == key && i != use) return false
                        continue
                    }
                    if (fields == null || owner != id || !written.add(key) ||
                        written.size > 256 || at(i - 1) == "," ||
                        !scopes.directStatement(id, if (method) i - 1 else i)) return false
                    val expr = if (method) {
                        if (at(i + 3) != "(") return false
                        Expr(i - 1, (scopes.functionEnd(i - 1) ?: return false) + 1)
                    } else {
                        if (at(i + 1) != "." || at(i + 3) != "=" || at(i + 4) == "nil") return false
                        syntax.expression(i + 4)
                    }
                    if (at(expr.stop) == "," || !scopes.sameLevel(id, use))
                        return false
                    if (expr.stop <= use) fields[key] = expr
                }
                at(i - 3) == "local" && at(i - 1) == "=" && syntax.expression(i).stop == i + 1 &&
                    at(i + 1) != "," && scopes.stable(i - 2) -> family.add(i - 2)
                else -> return false
            }
        }
        return !hasJump || written.size == initial
    }

    // Only the two static forms setmetatable({}, {__index=P}) and
    // P.__index=P; setmetatable({}, P) can expose a known prototype.
    fun inherited(id: Int, call: LuaAst.Call, use: Int): Map<String, Expr>? {
        if (!scopes.stable(id) || call.callee !is LuaAst.Name || at(call.start) != "setmetatable" ||
            scopes.declaration(call.start) >= 0 || call.arguments.size != 2 || call.stop > use) return null
        if (tokens.indices.any { at(it) == "_ENV" || at(it) == "_G" ||
                it != call.start && at(it) == "setmetatable" && !scopes.field(it) }) return null
        val literal = call.arguments.first() as? LuaAst.Table ?: return null
        val own = syntax.table(literal.start)?.fields ?: return null
        val meta = call.arguments.last()
        val parent = when (meta) {
            is LuaAst.Table -> {
                val field = meta.fields.singleOrNull() ?: return null
                val key = field.key as? LuaAst.Name ?: return null
                if (field.computed || at(key.start) != "__index") return null
                field.value
            }
            is LuaAst.Name -> meta
            else -> return null
        }
        val inherited = when (parent) {
            is LuaAst.Table -> syntax.table(parent.start)?.fields
            is LuaAst.Name -> prototype(parent.start, meta === parent, call.start)
            else -> null
        } ?: return null
        val instance = own.toMutableMap()
        if (!collect(id, emptyList(), null, use, null, instance)) return null
        return inherited.filterKeys { !it.startsWith("__") } + instance
    }

    private fun prototype(link: Int, selfIndex: Boolean, before: Int): Map<String, Expr>? {
        val id = scopes.binding(link) ?: return null
        val decl = syntax.local(id) ?: return null
        val literal = decl.values.singleOrNull() as? LuaAst.Table ?: return null
        if (decl.names.size != 1 || !scopes.sameLevel(id, link)) return null
        val fields = syntax.table(literal.start)?.fields?.toMutableMap() ?: return null
        val allowed = mutableSetOf(link)
        if (selfIndex) {
            // Prove the exact self-link before exempting its RHS from escape checks.
            val rhs = (decl.stop until before).singleOrNull { i ->
                scopes.declaration(i) == id && i >= 4 && at(i - 1) == "=" &&
                    at(i - 2) == "__index" && at(i - 3) == "." && scopes.declaration(i - 4) == id
            } ?: return null
            if (syntax.expression(rhs).stop != rhs + 1) return null
            allowed.add(rhs)
        }
        val origins = listOf(LuaLocalValues.Origin(literal.start))
        if (!collect(id, origins, null, before, null, fields, allowed)) return null
        if (selfIndex && ("__index" !in fields || "__newindex" in fields)) return null
        return fields
    }
}
