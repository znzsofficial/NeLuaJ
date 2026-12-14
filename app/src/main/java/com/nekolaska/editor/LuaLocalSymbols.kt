package com.nekolaska.editor

import com.androlua.layout.LayoutSource.Token
import java.io.File

/** Declaration identity is local to this token stream, including captured names. */
internal class LuaLocalSymbols(private val tokens: List<Token>) {
    // -1 is a global, -2 means no name callback (e.g. a named table key).
    private val owners = IntArray(tokens.size) { -2 }
    private val scopes = LuaScopes(tokens) { i, id, _ -> owners[i] = id }
    private fun at(i: Int) = tokens.getOrNull(i)?.text

    fun declaration(index: Int): Int? {
        val id = owners[index]
        // An implicit self or a string import has no explicit name to select.
        return id.takeIf { it >= 0 && owners[it] == it && !scopes.conditionalImport(it) }
    }

    fun references(file: File, index: Int): LuaReferences.Result? {
        val id = declaration(index) ?: return null
        val result = LuaReferences.Result(file, null, null, tokens[id].text)
        // A failed value inference must not discard proven lexical references.
        val values = LuaLocalValues(tokens, scopes)
        val type = try { values.describe(id) } catch (_: RuntimeException) { null }
        for (i in owners.indices) {
            if (owners[i] != id) continue
            if (result.hits.size == LuaReferences.MAX_HITS) {
                result.partial = true
                break
            }
            val token = tokens[i]
            val role = when {
                i == id -> type?.let { "D · $it" } ?: "D"
                at(i + 1) == "=" || at(i - 1) == "function" && at(i + 1) == "(" -> "W"
                at(i + 1) != "~" && scopes.assignmentAt(i + 1) -> "R/W"
                scopes.possibleAssignmentComma(i + 1) && followedByTargets(i + 1) -> "W"
                else -> "R"
            }
            result.hits.add(LuaReferences.Hit(file, null, "", token.start, token.line, token.column, role,
                if (i == id || role == "W") values.source(i) else null))
        }
        return result
    }

    // A comma can also separate call arguments or return values. Only mark
    // writes when the remaining targets lead to a plain assignment.
    private fun followedByTargets(comma: Int): Boolean {
        var p = comma
        while (at(p) == ",") {
            if ((owners.getOrNull(p + 1) ?: -2) == -2) return false
            p += 2
            while (true) {
                when (at(p)) {
                    "." -> if (tokens.getOrNull(p + 1)?.kind == "name") p += 2 else return false
                    "[" -> p = (scopes.functionEnd(p) ?: return false) + 1
                    else -> break
                }
            }
        }
        return at(p) == "="
    }
}
