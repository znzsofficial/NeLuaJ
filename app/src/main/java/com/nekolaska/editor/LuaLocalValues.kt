package com.nekolaska.editor

import com.androlua.layout.LayoutSource.Token
import org.luaj.LuaTable

/** Shallow, query-local facts. Never evaluate an initializer or follow a global name. */
internal class LuaLocalValues(private val tokens: List<Token>, private val scopes: LuaScopes) {
    private data class Value(val type: String, val start: Int)
    private fun at(i: Int) = tokens.getOrNull(i)?.text
    private fun kind(i: Int) = tokens.getOrNull(i)?.kind

    private var remaining = 128

    fun describe(id: Int): String? = local(id, 4)?.type

    // Display identifiers only. Never copy literal contents into the results.
    fun source(index: Int): String? {
        if (at(index + 1) != "=" || at(index - 1) == ",") return null
        val rhs = index + 2
        if (kind(rhs) != "name" || at(rhs) in setOf("true", "false", "nil", "function", "if", "when")) return null
        val name = tokens[rhs].text.takeIf { it.length <= 64 } ?: return null
        val end = runCatching { scopes.valueEnd(rhs) }.getOrNull() ?: return null
        if (at(end) == ",") return null
        return when {
            end == rhs + 1 -> name
            at(rhs + 1) == "(" && scopes.functionEnd(rhs + 1) == end - 1 -> "$name()"
            else -> null
        }
    }

    private fun local(id: Int, hops: Int): Value? {
        if (--remaining < 0 || hops < 0 || !scopes.stable(id)) return null
        if (at(id - 2) == "local" && at(id - 1) == "function") return Value("function", id - 1)
        if (at(id - 1) != "local" || at(id + 1) != "=") return null
        val stop = scopes.valueEnd(id + 2)
        if (at(stop) == ",") return null
        return value(id + 2, stop, hops)
    }

    private fun value(i: Int, stop: Int, hops: Int): Value? {
        if (i >= stop || hops < 0) return null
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
        if (at(i + 1) != "(" || scopes.functionEnd(i + 1) != stop - 1) return null
        val fn = local(scopes.binding(i) ?: return null, hops - 1) ?: return null
        if (fn.type != "function") return null
        val open = fn.start + if (at(fn.start + 1) == "(") 1 else 2
        val body = (scopes.functionEnd(open) ?: return null) + 1
        if (at(body) != "return") return null
        val end = scopes.functionEnd(fn.start) ?: return null
        return value(body + 1, if (at(end - 1) == ";") end - 1 else end, hops - 1)
    }

    // Track the entire alias family, including sibling aliases. Unknown calls can
    // mutate a table, so abandon its shape when it escapes or any key is written.
    private fun intact(id: Int, table: Int): Boolean {
        val family = mutableSetOf(id)
        var root = id
        while (at(root - 1) == "local" && at(root + 1) == "=" && at(root + 3) != "(") {
            root = scopes.binding(root + 2) ?: break
            if (!family.add(root) || family.size > 5) return false
        }
        if (at(table - 1) == "=" && at(table - 3) == "local") family.add(table - 2)
        for (i in tokens.indices) {
            if (scopes.declaration(i) !in family) continue
            when {
                scopes.field(i + 2) && at(i - 1) != "function" -> {
                    if (scopes.assignmentAt(i + 3) || scopes.possibleAssignmentComma(i + 3)) return false
                }
                at(i - 3) == "local" && at(i - 1) == "=" && scopes.valueEnd(i) == i + 1 &&
                    at(i + 1) != "," && scopes.stable(i - 2) -> family.add(i - 2)
                else -> return false
            }
        }
        return true
    }

    fun complete(receiver: Int, prefix: String, start: Int, colon: Boolean, call: Boolean): LuaTable? {
        val id = scopes.binding(receiver) ?: return null
        val table = local(id, 4)?.takeIf { it.type == "table" }?.start ?: return null
        if (!intact(id, table)) return null
        val end = scopes.functionEnd(table) ?: return null
        val names = mutableSetOf<String>()
        val list = LuaJavaCompletion.result(start)
        var i = table + 1
        while (i < end) {
            if (kind(i) != "name" || at(i + 1) != "=") return null
            val name = tokens[i].text
            if (!names.add(name) || names.size > 256) return null
            val stop = scopes.valueEnd(i + 2)
            if (stop != end && at(stop) != "," && at(stop) != ";") return null
            if (name.startsWith(prefix, ignoreCase = true) && list.length() < 12) {
                val type = value(i + 2, stop, 4)?.type
                val method = type == "function"
                val insert = if (method && !call) "$name()" else name
                if (type != "nil" && (method || !colon && !call) && insert != prefix) {
                    list.set(list.length() + 1, LuaTable().apply {
                        set("label", if (method) "$name()" else name)
                        set("detail", type ?: "field")
                        set("insert", insert)
                        set("caret", if (method && !call) insert.length - 1 else insert.length)
                    })
                }
            }
            i = stop + 1
        }
        return list.takeIf { it.length() > 0 }
    }
}
