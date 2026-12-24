package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource.Token
import com.nekolaska.editor.LuaValueSyntax.Expr

/** Shallow, query-local facts. Never evaluate an initializer or follow a global name. */
internal class LuaLocalValues(private val tokens: List<Token>, private val scopes: LuaScopes) {
    data class Origin(val start: Int, val returnedAt: Int = -1)
    data class Value(val inferred: LuaType, val origins: List<Origin>) {
        val type get() = inferred.label
        constructor(type: String, start: Int) : this(LuaType.of(type), listOf(Origin(start)))
    }

    fun receiver(id: Int, assignment: LuaScopes.Assignment?): Value? =
        if (assignment == null) local(id, 4) else merge(assignment.paths) {
            // Branch aliases would require tracking mutations in each separate family.
            if (assignment.paths.size > 1 && at(it.start) != "{") return null
            value(it.start, it.stop, 4)
        }

    fun fieldType(expr: Expr): String? {
        val type = value(expr.start, expr.stop, 4)?.inferred ?: return null
        return if (type.nullable) "nil" else type.label
    }

    private inline fun merge(paths: List<Expr>, resolve: (Expr) -> Value?): Value? {
        var type: LuaType? = null
        val origins = mutableListOf<Origin>()
        for (path in paths) {
            if (--remaining < 0) return null
            val current = resolve(path) ?: return null
            if (origins.size + current.origins.size > LuaValueSyntax.MAX_PATHS) return null
            type = if (type == null) current.inferred else type.join(current.inferred) ?: return null
            origins.addAll(current.origins)
        }
        return Value(type ?: return null, origins.distinct())
    }

    private val syntax get() = scopes.syntax
    private fun at(i: Int) = tokens.getOrNull(i)?.text
    private fun kind(i: Int) = tokens.getOrNull(i)?.kind

    private var remaining = 128

    fun describe(id: Int): String? = local(id, 4)?.type

    data class Read(val type: String?, val source: String?)

    fun describeRead(index: Int): Read? {
        val assignment = scopes.reachingAssignment(index) ?: return null
        val path = assignment.paths.singleOrNull()
        // A branch result can start at an if, or at an earlier overwritten
        // assignment. Only label the exact right hand side reaching this read.
        val origin = if (path?.start == assignment.target + 2) source(assignment.target) else null
        return Read(merge(assignment.paths) { value(it.start, it.stop, 4) }?.type, origin)
    }

    // Display identifiers only. Never copy literal contents into the results.
    fun source(index: Int): String? {
        if (at(index - 1) == "," || at(index + 1) == ",") {
            val (value, slot, width) = scopes.flow.projection(index) ?: return null
            val target = if (value is LuaAst.Call) value.callee else value
            if (target !is LuaAst.Name || width > 1 && value !is LuaAst.Call) return null
            val name = tokens[target.start].text.takeIf { it.length <= 64 } ?: return null
            return if (value !is LuaAst.Call) name else if (width == 1) "$name()" else "$name() #${slot + 1}"
        }
        if (at(index + 1) != "=" || at(index - 1) == ",") return null
        val rhs = index + 2
        if (kind(rhs) != "name" || at(rhs) in setOf("true", "false", "nil", "function", "if", "when")) return null
        val name = tokens[rhs].text.takeIf { it.length <= 64 } ?: return null
        val end = runCatching { syntax.expression(rhs).stop }.getOrNull() ?: return null
        if (at(end) == ",") return null
        return when {
            end == rhs + 1 -> name
            at(rhs + 1) == "(" && scopes.functionEnd(rhs + 1) == end - 1 -> "$name()"
            else -> null
        }
    }

    // A shallower read must not inherit a result obtained with more alias hops.
    private val resolved = mutableMapOf<Pair<Int, Int>, Value>()

    private fun local(id: Int, hops: Int): Value? {
        if (hops < 0) return null
        val key = id to hops
        resolved[key]?.let { return it }
        if (--remaining < 0 || !scopes.stable(id)) return null
        return resolveLocal(id, hops)?.also { resolved[key] = it }
    }

    private fun resolveLocal(id: Int, hops: Int): Value? {
        if (at(id - 2) == "local" && at(id - 1) == "function") return Value("function", id - 1)
        if (at(id - 1) == "local" && at(id + 1) == "(") return Value("function", id - 1)
        if (at(id - 1) == "," || at(id + 1) == ",") {
            val slots = scopes.flow.multiple(id)
            if (slots != null) return merge(slots) { expr ->
                val part = value(expr.start, expr.stop, hops - 1) ?: return null
                if (!part.inferred.scalar && at(expr.start) != "{") return null
                part
            }
        }
        if (at(id - 1) != "local" || at(id + 1) != "=") {
            val args = scopes.flow.parameter(id) ?: return null
            return merge(args) { arg ->
                // Never specialize through an argument aliasing a caller's mutable table.
                val part = value(arg.start, arg.stop, hops - 1) ?: return null
                if (!part.inferred.scalar && at(arg.start) != "{") return null
                part
            }
        }
        val stop = syntax.expression(id + 2).stop
        if (at(stop) == ",") return null
        return value(id + 2, stop, hops)
    }

    private fun value(i: Int, stop: Int, hops: Int): Value? {
        if (i >= stop || hops < 0 || --remaining < 0) return null
        if (stop == i + 1) {
            when (at(i)) {
                "nil" -> return Value("nil", i)
                "true", "false" -> return Value("boolean", i)
            }
            if (kind(i) == "string" || kind(i) == "number") return Value(tokens[i].kind, i)
            return scopes.binding(i)?.let { local(it, hops - 1) }
        }
        if (scopes.functionEnd(i) == stop - 1) {
            if (at(i) == "{") return Value("table", i)
            if (at(i) == "function") return Value("function", i)
        }
        val node = syntax.node(i, stop)
        if (node is LuaAst.Unary || node is LuaAst.Binary || node is LuaAst.Group || node is LuaAst.Conditional) {
            val type = LuaType.infer(node, 16) { part ->
                value(part.start, part.stop, hops)?.inferred
            } ?: return null
            return Value(type, listOf(Origin(i)))
        }
        if (at(i + 1) != "(" || scopes.functionEnd(i + 1) != stop - 1) return null
        val fn = local(scopes.binding(i) ?: return null, hops - 1) ?: return null
        if (fn.type != "function") return null
        val function = syntax.function(fn.origins.singleOrNull()?.start ?: return null) ?: return null
        if (function.end >= i) return null
        val argument = scopes.flow.returnedArgument(function, i + 1)
        if (argument != null) {
            val part = value(argument.start, argument.stop, hops - 1) ?: return null
            return part.takeIf { it.inferred.scalar || at(argument.start) == "{" }
        }
        return merge(scopes.flow.returns(function) ?: return null) { result ->
            val resolved = value(result.start, result.stop, hops - 1) ?: return null
            if (resolved.type != "table" || result.stop != result.start + 1) return@merge resolved
            // Only a fresh local created by this factory may escape via its return.
            val id = scopes.binding(result.start) ?: return null
            val origin = resolved.origins.singleOrNull() ?: return null
            if (id < function.body || origin.start != id + 2) return null
            Value(resolved.inferred, listOf(origin.copy(returnedAt = result.start)))
        }
    }
}
