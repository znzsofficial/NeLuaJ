package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*

/** Non-blocking findings only. The compiler never treats suggestions as errors. */
object SemanticChecks {
    enum class Kind { FLOW, NAME, ARITY, OPERATION }
    data class Finding(val kind: Kind, val start: Int, val end: Int, val text: String,
                       val message: String, val replacement: String?)

    @JvmStatic fun modern(source: String, result: ModernLua.Result): List<Finding> {
        val parsed = result.parsed ?: return emptyList()
        if (result.issues.isNotEmpty()) return emptyList()
        return scan(source, parsed.tree, parsed.tokens, result)
    }

    @JvmStatic fun legacy(source: String, root: Block, tokens: List<LuaToken>) =
        scan(source, root, tokens, null)

    private fun scan(source: String, root: Block, tokens: List<LuaToken>, modern: ModernLua.Result?): List<Finding> {
        if (tokens.size > LuaToken.MAX_TOKENS || source.length > LuaLexer.MAX_BYTES) return emptyList()
        val issues = linkedMapOf<Int, Finding>()
        val fixes = mutableMapOf<Int, String>()
        fun report(kind: Kind): (Int, String) -> Unit = { id, message ->
            val token = tokens[id]
            if (issues.size < 32 && token.start !in issues) {
                issues[token.start] = Finding(kind, token.start, token.end, token.text, message,
                    if (kind == Kind.NAME) fixes[id] else null)
            }
        }
        return try {
            val facts = modern?.parsed?.facts ?: SemanticFacts(root, tokens)
            FlowChecks.scan(root, tokens, facts.index, modern != null, report(Kind.FLOW))
            ArityChecks.scan(root, tokens, facts, report(Kind.ARITY))
            if (modern != null) TaskApi.check(tokens, facts, report(Kind.OPERATION))
            OperationChecks.scan(tokens, facts, LuaTypeHints(source, tokens, modern?.annotations.orEmpty(), modern?.shapes.orEmpty()),
                modern?.parsed?.guarded.orEmpty(), modern?.patternTypes.orEmpty(), report(Kind.OPERATION))
            NameChecks.scan(root, tokens, facts, modern != null, { i, name -> fixes[i] = name }, report(Kind.NAME))
            issues.values.sortedBy { it.start }
        } catch (_: IllegalStateException) { emptyList() }
          catch (_: StackOverflowError) { emptyList() }
    }
}
