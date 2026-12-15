package com.nekolaska.editor

import com.nekolaska.editor.LuaAst.*
import org.luaj.LuaTable
import org.luaj.LuaValue

/** Structural locations only. Do not use completion recovery or resolve module files. */
object LuaOutline {
    data class Block(val start: Int, val end: Int)
    internal data class Item(val offset: Int, val line: Int, val label: String)
    private const val MAX_ITEMS = 128

    @JvmStatic fun blocks(text: String): List<Block> {
        return try {
            val session = LuaAnalysisSession.read(text) ?: return emptyList()
            val index = session.syntax?.index ?: return emptyList()
            val result = ArrayList<Block>()
            val declared = HashSet<FunctionExpr>()
            index.visit { node ->
                when (node) {
                    is FunctionDecl -> declared.add(node.function)
                    is FunctionExpr -> if (node in declared) return@visit
                    is Table, is If, is Loop, is Do, is Try, is Selection -> Unit
                    else -> return@visit
                }
                val first = session.tokens[node.start]
                val last = session.tokens[node.stop - 1]
                if (first.line < last.line) result.add(Block(first.start, last.end))
            }
            result.sortedWith(compareBy<Block> { it.start }.thenByDescending { it.end })
        } catch (_: RuntimeException) { emptyList() }
          catch (_: StackOverflowError) { emptyList() }
    }

    internal fun entries(text: String, query: String): List<Item>? {
        val session = LuaAnalysisSession.read(text) ?: return null
        val index = session.syntax?.index ?: return null
        val tokens = session.tokens
        val items = ArrayList<Item>()
        val prefixes = HashMap<Table, String>()
        val filter = query.trim()
        if (filter.length > 128) return emptyList()

        fun add(target: Expr, value: Expr, prefix: String = "") {
            if (value !is FunctionExpr && value !is Table) return
            var base = target
            while (base is Member) base = base.base
            if (base !is Name || target.stop - target.start > 31) return
            val path = prefix + (target.start until target.stop).joinToString("") { tokens[it].text }
            if (path.length > 128) return
            val token = tokens[target.stop - 1]
            val label = when (value) {
                is Table -> {
                    prefixes[value] = "$path."
                    "$path  {}"
                }
                is FunctionExpr -> {
                    val params = value.parameters.take(6).map { tokens[it.start].text.take(28) }.toMutableList()
                    if (value.parameters.size > 6) params.add("…") else if (value.vararg) params.add("...")
                    path + params.joinToString(", ", "(", ")")
                }
                else -> return
            }
            if (path.contains(filter, ignoreCase = true)) items.add(Item(token.start, token.line, label))
        }

        // The index visits parents before children. Only propagate paths into
        // literal named fields. A computed key need not be an identifier.
        index.visit { node ->
            when (node) {
                is FunctionDecl -> add(node.target, node.function)
                is Local -> node.values.forEachIndexed { i, value -> node.names.getOrNull(i)?.let { add(it, value) } }
                is Assign -> if (node.op == "=") node.values.forEachIndexed { i, value ->
                    node.targets.getOrNull(i)?.let { add(it, value) }
                }
                is Table -> for (field in node.fields) {
                    val key = field.key
                    if (!field.computed && key is Name)
                        add(key, field.value, prefixes[node].orEmpty())
                }
                else -> Unit
            }
        }
        return items.sortedBy { it.offset }.take(MAX_ITEMS + 1)
    }

    @JvmStatic fun list(text: String, query: String): LuaValue {
        return try {
            val items = entries(text, query) ?: return LuaValue.NIL
            LuaTable().apply {
                if (items.size > MAX_ITEMS) set("partial", LuaValue.TRUE)
                items.take(MAX_ITEMS).forEachIndexed { i, entry ->
                    set(i + 1, LuaTable().apply {
                        set("offset", entry.offset)
                        set("label", "L${entry.line}    ${entry.label}")
                    })
                }
            }
        } catch (_: RuntimeException) { LuaValue.NIL }
          catch (_: StackOverflowError) { LuaValue.NIL }
    }
}
