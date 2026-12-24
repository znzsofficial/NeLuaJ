package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource.Token
import java.io.File

/** Declaration identity is local to this token stream, including captured names. */
internal class LuaLocalSymbols(private val tokens: List<Token>) {
    private val snapshot = LuaAstSnapshot.read(tokens)
    private val names = snapshot?.names
    private val fallback = if (names == null) IntArray(tokens.size) { -2 } else null
    val scopes = if (fallback == null) LuaScopes(tokens)
        else LuaScopes(tokens) { i, id, _ -> fallback[i] = id }

    private fun owner(i: Int) = names?.get(i) ?: fallback!![i]

    private companion object {
        val statementStarts = setOf(";", "then", "else", "do", "repeat", "try", "finally")
    }

    private fun at(i: Int) = tokens.getOrNull(i)?.text

    fun declaration(index: Int): Int? {
        val id = owner(index)
        // An implicit self or a string import has no explicit name to select.
        return id.takeIf { it >= 0 && owner(it) == it && !scopes.conditionalImport(it) }
    }

    private val values by lazy(LazyThreadSafetyMode.NONE) { LuaLocalValues(tokens, scopes) }

    private fun declaredType(id: Int): String? = try {
        val inferred = values.describe(id)
        if (inferred == null || inferred == "table")
            (tokens as? LuaBufferTokens)?.session?.docs?.hint(id, scopes) ?: inferred
        else inferred
    } catch (_: RuntimeException) { null }

    private fun readValue(index: Int) = try {
        values.describeRead(index)
    } catch (_: RuntimeException) { null }

    data class Info(val name: String, val type: String?, val line: Int, val role: String, val source: String?,
                    val editable: Boolean)

    fun info(index: Int): Info? {
        if (names == null || snapshot == null) return null
        val id = declaration(index) ?: return null
        val role = if (index == id) "D" else snapshot.index.role(index)
        val type = declaredType(id)
        val read = if (role == "R" && type == null) readValue(index) else null
        val source = when {
            role == "W" -> values.source(index)
            role == "D" || scopes.stable(id) -> values.source(id)
            else -> read?.source
        }
        return Info(tokens[id].text, type ?: read?.type, tokens[id].line, role, source,
            tokens is LuaBufferTokens && LuaLocalEdits.eligible(tokens.session, id))
    }

    fun references(file: File, index: Int, draft: String? = null): LuaReferences.Result? {
        val id = declaration(index) ?: return null
        val result = LuaReferences.Result(file, null, null, tokens[id].text, file, draft)
        // A failed value inference must not discard proven lexical references.
        val type = declaredType(id)
        for (i in tokens.indices) {
            if (owner(i) != id) continue
            if (result.hits.size == LuaReferences.MAX_HITS) {
                result.partial = true
                break
            }
            val token = tokens[i]
            val role = when {
                i == id -> type?.let { "D · $it" } ?: "D"
                snapshot != null -> snapshot.index.role(i)
                at(i + 1) == "=" || at(i - 1) == "function" && at(i + 1) == "(" -> "W"
                // LuaJ++ uses ~= for both inequality and a compound statement.
                // Only classify the latter at an unambiguous statement boundary.
                scopes.assignmentAt(i + 1) && (at(i + 1) != "~" ||
                    at(i - 1) in statementStarts) -> "R/W"
                scopes.possibleAssignmentComma(i + 1) && followedByTargets(i + 1) -> "W"
                else -> "R"
            }
            // At most one reaching-definitions pass per query, even for long hit lists.
            val readType = if (i == index && role == "R" && type == null) {
                readValue(i)?.type
            } else null
            result.hits.add(LuaReferences.Hit(file, null, "", token.start, token.line, token.column,
                readType?.let { "R · $it" } ?: role,
                if (i == id || role == "W") values.source(i) else null))
        }
        return result
    }

    // A comma can also separate call arguments or return values. Only mark
    // writes when the remaining targets lead to a plain assignment.
    private fun followedByTargets(comma: Int): Boolean {
        var p = comma
        while (at(p) == ",") {
            if (p + 1 >= tokens.size || owner(p + 1) == -2) return false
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
