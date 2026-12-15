package com.nekolaska.editor

import org.luaj.LuaTable
import org.luaj.LuaValue

/** Pure plans for one complete, compiler-accepted buffer. Only explicit
 * local declarations are editable. No recovery, module IO or execution. */
object LuaLocalEdits {
    data class Warning(val start: Int, val end: Int, val name: String, val replacement: String?)
    data class Plan(val start: Int, val end: Int, val replacement: String, val caret: Int,
                    val lines: List<Int>)

    private val identifier = Regex("[a-zA-Z_][a-zA-Z_0-9]{0,63}")
    private val special = setOf("_ENV", "self", "import", "defer", "export", "as")

    private fun dynamicScope(tokens: LuaBufferTokens, i: Int) =
        tokens[i].text == "_ENV" || tokens[i].text == "local" && tokens.getOrNull(i + 1)?.text == ":"

    internal fun eligible(session: LuaAnalysisSession, id: Int): Boolean {
        val local = session.syntax?.index?.local(id) ?: return false
        val name = session.tokens[id].text
        return !local.capture && name !in special && identifier.matches(name) &&
            local.names.count { session.tokens[it.start].text == name } == 1
    }

    // Called after the existing syntax check. Only values with no other
    // occurrence (including writes and captures) qualify. Preserve initializers.
    @JvmStatic fun unused(text: String): List<Warning> = try {
        LuaAnalysisSession.read(text)?.let { unused(it) }.orEmpty()
    } catch (_: RuntimeException) { emptyList() }
      catch (_: StackOverflowError) { emptyList() }

    internal fun unused(session: LuaAnalysisSession): List<Warning> {
        val tree = session.syntax ?: return emptyList()
        val names = tree.names ?: return emptyList()
        val tokens = session.tokens
        val spellings = HashSet<String>()
        val used = BooleanArray(tokens.size)
        for (i in tokens.indices) {
            val word = tokens[i].text
            if (dynamicScope(tokens, i)) return emptyList()
            spellings.add(word)
            val id = names[i]
            if (id >= 0 && id != i) used[id] = true
            val lexical = session.scopeIndex.declaration(i)
            if (lexical >= 0 && lexical != i) used[lexical] = true
        }
        val result = ArrayList<Warning>()
        for (i in tokens.indices) {
            val token = tokens[i]
            if (names[i] != i || used[i] || token.text.startsWith('_') ||
                tree.index.local(i)?.names?.size != 1 || !eligible(session, i)) continue
            val replacement = "_" + token.text
            result.add(Warning(token.start, token.end, token.text,
                replacement.takeUnless { it in spellings || it in special }))
            if (result.size == 32) break
        }
        return result
    }

    internal fun plan(text: String, caret: Int, next: String): Plan? {
        if (!identifier.matches(next) || next in special || caret !in 0..text.length) return null
        val session = LuaAnalysisSession.read(text) ?: return null
        val tokens = session.tokens
        val names = session.syntax?.names ?: return null
        val selected = tokens.indexOfFirst { it.kind == "name" && caret in it.start..it.end }
        if (selected < 0) return null
        val id = names[selected]
        if (id < 0 || !eligible(session, id) || tokens[id].text == next) return null
        val hits = ArrayList<Int>()
        for (i in tokens.indices) {
            val word = tokens[i].text
            if (dynamicScope(tokens, i)) return null
            if (names[i] == i && word == next) return null
            val lexical = session.scopeIndex.declaration(i)
            if (i != id && (names[i] == id) != (lexical == id)) return null
            if (names[i] == id) {
                if (word != tokens[id].text || hits.size == 128) return null
                hits.add(i)
            }
        }
        if (selected !in hits || LuaSyntax.check(text).status != LuaSyntax.Status.OK) return null
        val from = tokens[hits.first()].start
        val end = tokens[hits.last()].end
        val replacement = buildString {
            var p = from
            for (hit in hits) {
                append(text, p, tokens[hit].start)
                append(next)
                p = tokens[hit].end
            }
        }
        val changed = text.replaceRange(from, end, replacement)
        if (LuaSyntax.check(changed).status != LuaSyntax.Status.OK) return null
        val updated = LuaAnalysisSession.read(changed) ?: return null
        val after = updated.syntax?.names ?: return null
        if (updated.tokens.size != tokens.size) return null
        for (i in tokens.indices) {
            val expected = if (names[i] == id) next else tokens[i].text
            if (updated.tokens[i].text != expected || tokens[i].kind != updated.tokens[i].kind ||
                names[i] != after[i] || session.scopeIndex.declaration(i) != updated.scopeIndex.declaration(i)) return null
        }
        return Plan(from, end, replacement, updated.tokens[selected].end, hits.map { tokens[it].line })
    }

    @JvmStatic fun preview(text: String, caret: Int, next: String): LuaValue {
        return try {
            val plan = plan(text, caret, next) ?: return LuaValue.NIL
            LuaTable().apply {
                set("start", plan.start)
                set("length", plan.end - plan.start)
                set("replacement", plan.replacement)
                set("caret", plan.caret)
                set("count", plan.lines.size)
                set("lines", plan.lines.distinct().joinToString(", ", limit = 12, truncated = "…"))
            }
        } catch (_: RuntimeException) { LuaValue.NIL }
          catch (_: StackOverflowError) { LuaValue.NIL }
    }
}
