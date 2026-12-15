package com.nekolaska.editor

import com.androlua.layout.LayoutSource.Token
import com.nekolaska.editor.LuaValueSyntax.Expr
import com.nekolaska.editor.EditorCompletion.Row

/** Table mutations are checked per origin before intersecting fields across paths. */
internal class LuaTableCompletion(
    private val tokens: List<Token>, private val scopes: LuaScopes, private val docs: LuaDocTypes? = null
) {
    private val syntax get() = scopes.syntax
    private val values = LuaLocalValues(tokens, scopes)
    private fun at(i: Int) = tokens.getOrNull(i)?.text
    private val writes = LuaTableWrites(tokens, scopes)

    private fun descend(root: Map<String, Expr>, base: Int, receiver: Int): Map<String, Expr>? {
        var fields = root
        for (index in base + 2..receiver step 2) {
            val expr = fields[at(index)] ?: return null
            if (scopes.functionEnd(expr.start) != expr.stop - 1) return null
            fields = syntax.table(expr.start)?.fields ?: return null
        }
        return fields
    }

    fun complete(receiver: Int, prefix: String, start: Int, colon: Boolean, call: Boolean, safe: Boolean = false): EditorCompletion.Result? {
        var base = receiver
        while (base >= 2 && at(base - 1) == ".") {
            base -= 2
            if (receiver - base > 8) return null
        }
        val id = scopes.declaration(base)
        if (id < 0) return null
        val assignment = scopes.reachingAssignment(base)
        // The legacy projection resembles a direct assignment, but its RHS is the parent table.
        val pattern = assignment == null && docs?.isPattern(id) == true
        val current = if (pattern) null else values.receiver(id, assignment)
        val hint = if (assignment == null) docs?.hint(id, scopes) else null
        val schema = hint?.let { docs?.fields(it) }
        // An explicitly nullable receiver can still be completed at ?. before initialization.
        val safeNil = safe && current?.type == "nil" && hint?.endsWith('?') == true && schema != null
        if (current != null && current.type != "table" && !safeNil) return null
        val alternatives = if (current == null || safeNil) {
            if (base != receiver || assignment != null) return null
            val local = syntax.local(id)
            val callSite = local?.values?.singleOrNull() as? LuaAst.Call
            if (callSite != null && at(callSite.start) == "setmetatable") {
                listOf(writes.inherited(id, callSite, base) ?: return null)
            } else {
                // Only guarded nil, parameters and opaque factory calls may rely on annotations alone.
                if (schema == null || !pattern && !safeNil && local != null && callSite == null || !writes.untouched(id, base)) return null
                emptyList()
            }
        } else {
            val origins = current.origins
            val roots = origins.map { syntax.table(it.start)?.fields ?: return null }
            val direct = assignment == null && origins.singleOrNull()?.start == id + 2 && at(id - 1) == "local"
            val writable = if (direct) roots.single().toMutableMap() else null
            val child = if (base < receiver) at(base + 2) else null
            if (!writes.collect(id, origins, assignment, base, child, writable)) return null
            roots.map { descend(writable ?: it, base, receiver) ?: return null }
        }
        val hints = if (base == receiver) schema.orEmpty() else emptyMap()
        val names = alternatives.firstOrNull()?.keys.orEmpty() + hints.keys
        val rows = mutableListOf<Row>()
        for (name in names) {
            if (rows.size == EditorCompletion.MAX_CHOICES) break
            if (!name.startsWith(prefix, ignoreCase = true)) continue
            val types = alternatives.map { it[name]?.let(values::fieldType) }
            if ("nil" in types) continue
            val present = alternatives.count { name in it }
            if (present > 0 && present != alternatives.size) continue
            if (types.size > 1 && null in types && present > 0) continue
            val type = if (present == 0) hints[name] else types.distinct().singleOrNull()
            if (type == "nil") continue
            val method = type == "function"
            val insert = if (method && !call) "$name()" else name
            if ((method || !colon && !call) && insert != prefix) {
                rows.add(Row(if (method) "$name()" else name, type ?: "field", insert,
                    if (method && !call) insert.length - 1 else insert.length))
            }
        }
        return if (rows.isEmpty()) null else EditorCompletion.Result(start, rows)
    }
}
