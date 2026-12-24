package com.nekolaska.language

import com.nekolaska.editor.LuaAst.Binary
import com.nekolaska.editor.LuaAst.Interpolated
import com.nekolaska.editor.LuaAst.Conditional
import com.nekolaska.editor.LuaAst.Selection
import com.nekolaska.editor.LuaAst.FunctionExpr
import com.nekolaska.editor.LuaAst.Call
import com.nekolaska.editor.LuaAst.Member
import com.nekolaska.editor.LuaAstParser

/** Only compatibility consumers allocate rewrite fragments, output and a source map. */
internal object ModernCompatibility {
    // Keep default expressions at their original source locations. Only the parameter
    // names are copied into a generated signature. Nested edits remain independent.
    private fun emitFunction(
        syntax: LuaAstParser.ModernSyntax.FunctionSyntax, parsed: ModernLua.Parsed,
        edits: MutableMap<Int, String>, suffixes: MutableMap<Int, MutableList<String>>
    ) {
        val fn = syntax.node
        val tokens = parsed.tokens
        val arrow = fn.arrow
        val names = fn.parameters.map { tokens[it.start].text }
        if (fn.defaults.isNotEmpty()) {
            val args = if (fn.vararg) names + "..." else names
            val head = if (arrow != null) "function" else ""
            edits[syntax.opening] = head + args.joinToString(",", "(", ") ")
            var cursor = syntax.opening + 1
            for ((id, expr) in fn.defaults) {
                for (i in cursor until expr.start) edits[i] = ""
                val key = tokens[id].text
                edits[id] = " if $key == nil then $key = "
                suffixes.getOrPut(expr.stop - 1) { mutableListOf() }.add(" end ")
                cursor = expr.stop
            }
            for (i in cursor..syntax.closing) edits[i] = ""
        } else if (arrow != null) {
            edits[syntax.opening] = if (syntax.opening == syntax.closing) "function(${names.single()})"
                else "function("
        }
        if (arrow != null) {
            if (syntax.blockArrow) {
                edits[arrow] = " "
                edits[arrow + 1] = ""
            } else {
                edits[arrow] = " return "
                suffixes.getOrPut(fn.stop - 1) { mutableListOf() }.add(" end ")
            }
        }
    }

    fun render(projection: String, parsed: ModernLua.Parsed, syntax: LuaAstParser.ModernSyntax,
               cleanup: ModernCleanup.Analysis?): ModernLua.Expansion {
        val tokens = parsed.tokens
        val edits = mutableMapOf<Int, String>()
        ModernImports.emit(tokens, syntax.imports, edits)
        // Capture the left value just once, including false. Both branches return exactly one
        // value. Use a fresh local so names in the lazy right operand never bind to it.
        val names = tokens.mapTo(HashSet()) { it.text }
        val temp = generateSequence(0) { it + 1 }.map { "__nl$it" }.first { it !in names }
        val prefixes = mutableMapOf<Int, MutableList<String>>()
        val suffixes = mutableMapOf<Int, MutableList<String>>()
        for (node in syntax.operations) {
            if (node is Interpolated) {
                for ((i, id) in node.fragments.withIndex()) {
                    val text = tokens[id].literal as String
                    val prefix = if (i == 0) "(" else ")) .. "
                    val suffix = if (i == node.holes.size) ")" else " .. _ENV.tostring(("
                    edits[id] = prefix + "\"" + text + "\"" + suffix
                }
                continue
            }
            if (node is FunctionExpr) {
                val fn = syntax.functions.getValue(node)
                emitFunction(fn, parsed, edits, suffixes)
                if (node.async && node.arrow != null) {
                    // The async modifier owns its token; emitFunction owns the parameters
                    // and the synthetic end of an expression body must precede this close.
                    edits[node.start] = "_ENV.__nl_async("
                } else if (node.async) {
                    val decl = syntax.asyncDeclarations[node]
                    // Leave the identifier and any comments in place. Declare the
                    // cell before building the wrapper so recursion captures it.
                    edits[node.start - 1] = if (decl?.local == true && decl.start == node.start - 1) "local " else ""
                    edits[node.start] = if (decl == null) "_ENV.__nl_async(function" else ""
                    if (decl != null) {
                        val id = decl.target.stop - 1
                        val repeat = if (decl.local) "; " + tokens[id].text else ""
                        suffixes.getOrPut(id) { mutableListOf() }.add("$repeat = _ENV.__nl_async(function")
                    }
                }
                if (node.async) suffixes.getOrPut(node.stop - 1) { mutableListOf() }.add(")")
                continue
            }
            if (node is Call && node.prefixAwait) {
                // A task constructor can return other values. Consume one task,
                // preserving the entire list returned by its execution.
                edits[node.start] = "_ENV.__nl_await(("
                suffixes.getOrPut(node.stop - 1) { mutableListOf() }.add("))")
                continue
            }
            if (node is Conditional) {
                edits[node.start] = "((function() if "
                edits[node.test.stop] = " then return ("
                edits[node.yes.single().stop] = ") else return ("
                suffixes.getOrPut(node.stop - 1) { mutableListOf() }.add(") end end)())")
                continue
            }
            if (node is Selection) {
                edits[node.start] = "((function() local $temp = ("
                for ((index, arm) in node.cases.withIndex()) {
                    edits[arm.start] = when {
                        index == 0 -> ") if $temp == ("
                        arm.labels.isEmpty() -> ") else return ("
                        else -> ") elseif $temp == ("
                    }
                    for ((i, label) in arm.labels.withIndex())
                        edits[label.stop] = if (i == arm.labels.lastIndex) ") then return (" else ") or $temp == ("
                }
                edits[node.stop - 1] = ") end end)())"
                continue
            }
            val prefix = when {
                node !is Call -> "((function() local $temp = ("
                node in syntax.discarded -> "do (function() local $temp = ("
                else -> "(function() local $temp = ("
            }
            prefixes.getOrPut(node.start) { mutableListOf() }.add(prefix)
            val tail = suffixes.getOrPut(node.stop - 1) { mutableListOf() }
            when (node) {
                is Member, is Call -> {
                    val member = if (node is Call) node.callee as Member else node as Member
                    val op = member.base.stop
                    edits[op] = ") if $temp == nil then return nil end return $temp"
                    tail.add(when {
                        node !is Call -> " end)())"
                        node in syntax.discarded -> " end)() end "
                        else -> " end)()"
                    })
                }
                is Binary -> {
                    val op = node.left.stop
                    edits[op] = ") if $temp ~= nil then return $temp end return ("
                    edits[op + 1] = ""
                    tail.add(") end)())")
                }
                else -> error("Unexpected modern operator")
            }
        }
        for (pattern in syntax.patterns) {
            val rhs = pattern.values.single()
            // Separate statements make __index side effects run in pattern order.
            val getter = buildString {
                append("(function($temp) ")
                val slots = mutableListOf<String>()
                val reserved = pattern.names.mapTo(hashSetOf()) { tokens[it.start].text }
                var next = 0
                fun fresh(): String {
                    var slot: String
                    do { slot = "__field${next++}" } while (slot in reserved)
                    return slot
                }
                for (read in pattern.destructure) {
                    val key = read.key
                    val slot = read.binding?.let { tokens[pattern.names[it].start].text } ?: fresh()
                    val base = read.parent?.let { slots[it] } ?: temp
                    slots.add(slot)
                    append("local ").append(slot).append(" = ").append(base)
                    if (key.first() in '0'..'9') append("[$key]") else append(".$key")
                    append("; ")
                }
                append("return ").append(pattern.names.joinToString(",") { tokens[it.start].text })
                append(" end)((")
            }
            prefixes.getOrPut(rhs.start) { mutableListOf() }.add(getter)
            suffixes.getOrPut(rhs.stop - 1) { mutableListOf() }.add("))")
        }
        if (cleanup != null) ModernCleanup(parsed, edits, suffixes, temp, names).emit(cleanup)
        // Parser records children before parents. Prefixes coincide only for left operands,
        // and suffixes at a shared end position must close the innermost operation first.
        val segments = mutableListOf<Triple<Int, Int, Int>>()
        val text = buildString {
            var offset = 0
            fun copyTo(to: Int) {
                if (offset == to) return
                segments.add(Triple(length, offset, to))
                append(projection, offset, to)
                offset = to
            }
            for ((index, token) in tokens.withIndex()) {
                prefixes[index]?.let { head ->
                    copyTo(token.start)
                    head.asReversed().forEach { append(it) }
                }
                edits[index]?.let {
                    copyTo(token.start)
                    append(it)
                    offset = token.end
                }
                suffixes[index]?.let { tail ->
                    copyTo(token.end)
                    tail.forEach { append(it) }
                }
            }
            copyTo(projection.length)
        }
        if (text.length > LuaLexer.MAX_BYTES || text.toByteArray().size > LuaLexer.MAX_BYTES)
            return ModernLua.Expansion(null)
        val offsets = IntArray(text.length + 1) { -1 }
        for ((generated, start, stop) in segments)
            for (i in start until stop) offsets[generated + i - start] = i
        offsets[text.length] = projection.length
        return ModernLua.Expansion(text, offsets)
    }
}
