package com.nekolaska.editor

import com.nekolaska.language.SemanticChecks
import com.nekolaska.language.TableKeys

/** Run only on the worker after the compiler accepts this exact source.
 * A highlight and a replacement need not begin at the same offset. */
object LuaSemanticWarnings {
    enum class Kind { UNUSED, DUPLICATE_KEY, REDUNDANT_NIL }
    data class Issue(val kind: Kind, val start: Int, val end: Int, val firstLine: Int = 0,
                     val editStart: Int = start, val expected: String = "", val replacement: String? = null)

    private const val MAX_STRUCTURAL = 32

    @JvmStatic fun scan(text: String): List<Issue> = try {
        collect(text)
    } catch (_: RuntimeException) { emptyList() }
      catch (_: StackOverflowError) { emptyList() }

    @JvmStatic fun inspect(text: String): List<SemanticChecks.Finding> = try {
        inspectComplete(text)
    } catch (_: RuntimeException) { emptyList() }
      catch (_: StackOverflowError) { emptyList() }

    private fun inspectComplete(text: String): List<SemanticChecks.Finding> {
        val session = LuaAnalysisSession.read(text) ?: return emptyList()
        val syntax = session.syntax ?: return emptyList()
        if (syntax.incomplete) return emptyList()
        return SemanticChecks.legacy(text, syntax.tree, session.tokens)
    }

    private fun collect(text: String): List<Issue> {
        val session = LuaAnalysisSession.read(text) ?: return emptyList()
        val syntax = session.syntax ?: return emptyList()
        if (syntax.incomplete || syntax.names == null) return emptyList()
        val tokens = session.tokens
        val issues = ArrayList<Issue>()
        syntax.index.visit { node ->
            if (issues.size >= MAX_STRUCTURAL) return@visit
            when (node) {
                is LuaAst.Table -> TableKeys.duplicates(node, tokens) { id, first ->
                    if (issues.size < MAX_STRUCTURAL)
                        issues.add(Issue(Kind.DUPLICATE_KEY, tokens[id].start, tokens[id].end, firstLine = first))
                }
                is LuaAst.Local -> redundantNil(node, tokens, text)?.let(issues::add)
                else -> Unit
            }
        }
        for (unused in LuaLocalEdits.unused(session)) {
            issues.add(Issue(Kind.UNUSED, unused.start, unused.end,
                expected = unused.name, replacement = unused.replacement))
        }
        return issues.sortedBy { it.start }
    }

    private fun redundantNil(local: LuaAst.Local, tokens: LuaBufferTokens, text: String): Issue? {
        val name = local.names.singleOrNull() ?: return null
        val value = local.values.singleOrNull() as? LuaAst.Literal ?: return null
        val token = tokens[value.start]
        if (local.capture || token.text != "nil" || tokens[name.start].text == "_ENV") return null
        // LuaJ++ also accepts local f(...). Never join a following call to
        // the declaration, remove comments, or consume a line separator.
        val next = tokens.getOrNull(local.stop)
        if (next != null && next.kind != "name" && next.text != ";") return null
        val equals = tokens[name.stop]
        val from = tokens[name.start].end
        if (value.start != name.stop + 1 || equals.text != "=" || token.end - from > 128) return null
        fun horizontal(a: Int, b: Int) = (a until b).all { text[it] == ' ' || text[it] == '\t' }
        if (!horizontal(from, equals.start) || !horizontal(equals.end, token.start)) return null
        return Issue(Kind.REDUNDANT_NIL, equals.start, token.end,
            editStart = from, expected = text.substring(from, token.end), replacement = "")
    }
}
