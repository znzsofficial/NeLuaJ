package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource.Token
import com.nekolaska.editor.LuaValueSyntax.Expr
import com.nekolaska.editor.EditorCompletion.Row
import com.nekolaska.language.SemanticModel
import com.nekolaska.language.SemanticType
import com.nekolaska.language.ModernLua

/** Table mutations are checked per origin before intersecting fields across paths. */
internal class LuaTableCompletion(
    private val tokens: List<Token>, private val scopes: LuaScopes, private val docs: LuaDocTypes? = null,
    private val modern: ModernLua.Result? = null
) {
    private val syntax get() = scopes.syntax
    private val values = LuaLocalValues(tokens, scopes)
    private fun at(i: Int) = tokens.getOrNull(i)?.text
    private val writes = LuaTableWrites(tokens, scopes)

    // The lexical index treats ~= as a possible assignment. Exempt only reads
    // proven by the original AST to be truth tests or comparisons with nil.
    private fun guardReads(id: Int): Set<Int> {
        val parsed = modern?.parsed ?: return emptySet()
        val reads = mutableSetOf<Int>()
        fun record(expr: LuaAst.Expr?) {
            if (expr !is LuaAst.Name) return
            val token = parsed.tokens[expr.start]
            if (token.text != at(id)) return
            val use = tokens.binarySearchBy(token.start) { it.start }
            if (use >= 0 && scopes.declaration(use) == id) reads.add(use)
        }
        parsed.index.visit { node ->
            when (node) {
                is LuaAst.If -> node.branches.forEach { record(it.test) }
                is LuaAst.Unary -> if (node.op == "not") record(node.operand)
                is LuaAst.Binary -> if (node.op == "~=" || node.op == "==") {
                    if (parsed.tokens[node.right.start].text == "nil") record(node.left)
                    if (parsed.tokens[node.left.start].text == "nil") record(node.right)
                }
                else -> Unit
            }
        }
        return reads
    }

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
        }
        val id = scopes.declaration(base)
        if (id < 0) return null
        val assignment = scopes.reachingAssignment(base)
        // The legacy projection resembles a direct assignment, but its RHS is the parent table.
        val pattern = assignment == null && docs?.isPattern(id) == true
        val current = if (pattern) null else values.receiver(id, assignment)
        // Iterators, call results and indexed locals may lack their own annotation. Only borrow
        // the type at this read when both views bind it to the same declaration.
        val inferred = if (assignment == null && current == null && !pattern) {
            modern?.semanticModel?.symbolAt(tokens[base].start)?.takeIf { symbol ->
                val type = symbol.type
                symbol.origin == SemanticModel.Origin.INFERRED && symbol.declaration.first == tokens[id].start &&
                    (type is SemanticType.Named || safe && base == receiver &&
                        type is SemanticType.Nullable && type.value is SemanticType.Named)
            }?.displayType
        } else null
        val hint = if (assignment == null) docs?.hint(id, scopes) ?: inferred else null
        var schema = hint?.let { docs?.fields(it) }
        for (index in base + 2..receiver step 2) {
            schema = schema?.get(at(index))?.let { docs?.fields(it) }
        }
        // An explicitly nullable receiver can still be completed at ?. before initialization.
        val safeNil = base == receiver && safe && current?.type == "nil" && hint?.endsWith('?') == true && schema != null
        if (current != null && current.type != "table" && !safeNil) return null
        val alternatives = if (current == null || safeNil) {
            if (assignment != null) return null
            val local = syntax.local(id)
            val source = local?.values?.singleOrNull()
            val callSite = source as? LuaAst.Call
            if (callSite != null && at(callSite.start) == "setmetatable") {
                val inherited = writes.inherited(id, callSite, base) ?: return null
                listOf(descend(inherited, base, receiver) ?: return null)
            } else {
                val projected = inferred != null && (source is LuaAst.Index || source is LuaAst.Member ||
                    scopes.flow.projection(id)?.value is LuaAst.Call)
                val child = if (base < receiver) at(base + 2) else null
                if (schema == null || !pattern && !safeNil && !projected && local != null && callSite == null) return null
                val guards = if (inferred != null) guardReads(id) else emptySet()
                if (!writes.collect(id, emptyList(), null, base, child, null, guards)) return null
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
        val hints = schema.orEmpty()
        val names = alternatives.firstOrNull()?.keys.orEmpty() + hints.keys
        val rows = mutableListOf<Row>()
        for (name in names) {
            if (rows.size == EditorCompletion.MAX_CHOICES) break
            if (!name.startsWith(prefix, ignoreCase = true)) continue
            val present = alternatives.count { name in it }
            if (present > 0 && present != alternatives.size) continue
            val types = alternatives.map { it[name]?.let(values::fieldType) }
            if ("nil" in types) continue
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
