package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*

/** Non-blocking findings only. The compiler never treats suggestions as errors. */
object SemanticChecks {
    enum class Kind { FLOW, NAME, ARITY, OPERATION, DUPLICATE_KEY, UNUSED, FIELD, REDUNDANT_NIL }
    /** The highlighted token need not include whitespace removed by a verified fix. */
    data class Finding @JvmOverloads constructor(
        val kind: Kind, val start: Int, val end: Int, val text: String,
        val message: String, val replacement: String?, val editStart: Int = start, val expected: String = text
    )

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
        val fixes = mutableMapOf<Int, Int>()
        fun report(kind: Kind): (Int, String) -> Unit = { id, message ->
            val token = tokens[id]
            if (issues.size < 32 && token.start !in issues) {
                issues[token.start] = Finding(kind, token.start, token.end, token.text, message,
                    if (kind == Kind.NAME) fixes[id]?.let { tokens[it].text } else null)
            }
        }
        return try {
            val facts = modern?.parsed?.facts ?: SemanticFacts(root, tokens)
            FlowChecks.scan(root, tokens, facts.index, modern != null, report(Kind.FLOW))
            ArityChecks.scan(root, tokens, facts, modern?.semanticModel?.arityQuery(), report(Kind.ARITY))
            if (modern != null) TaskApi.check(tokens, facts, report(Kind.OPERATION))
            OperationChecks.scan(tokens, facts, LuaTypeHints(source, tokens, modern?.annotations.orEmpty(), modern?.shapes.orEmpty()),
                modern?.parsed?.guarded.orEmpty(), modern?.inferredBindings.orEmpty(), report(Kind.OPERATION))
            NameChecks.scan(root, tokens, facts, modern != null, { i, declaration -> fixes[i] = declaration }, report(Kind.NAME))
            if (modern != null && issues.size < 32)
                structure(source, tokens, facts, fixes.values, issues, report(Kind.DUPLICATE_KEY))
            issues.values.sortedBy { it.start }
        } catch (_: IllegalStateException) { emptyList() }
          catch (_: StackOverflowError) { emptyList() }
    }

    private val localIdentifier = Regex("[A-Za-z][A-Za-z0-9_]{0,62}")

    private fun structure(source: String, tokens: List<LuaToken>, facts: SemanticFacts, suggested: Collection<Int>,
                          issues: MutableMap<Int, Finding>, duplicate: (Int, String) -> Unit) {
        // Binding identities include closures, default arguments and interpolation holes.
        // A later write counts as a use until we have full liveness information.
        val used = BooleanArray(tokens.size)
        // Do not simultaneously suggest using a declaration and flag it as unused.
        for (id in suggested) used[id] = true
        val names = hashMapOf<String, Int>()
        facts.owners.forEachIndexed { i, owner ->
            if (owner >= 0 && owner != i) used[owner] = true
            val token = tokens[i]
            if (token.kind == "name") names[token.text] = (names[token.text] ?: 0) + 1
        }
        val locals = mutableListOf<Pair<Int, Boolean>>()
        facts.index.visit { node ->
            when (node) {
                is Table -> TableKeys.duplicates(node, tokens) { id, first ->
                    duplicate(id, "表键重复，首次出现在第 ${first} 行")
                }
                is Local -> if (!node.capture && node.destructure.isEmpty()) {
                    if (issues.size < 32) redundantNil(source, tokens, node)?.let {
                        if (it.start !in issues) issues[it.start] = it
                    }
                    for (name in node.names) {
                        val id = name.start
                        val word = tokens[id].text
                        if (!used[id] && facts.owners[id] == id && !word.startsWith('_') && word != "self")
                            locals.add(id to (node.names.size == 1))
                    }
                }
                else -> Unit
            }
        }
        for ((id, single) in locals) {
            if (issues.size >= 32) break
            val token = tokens[id]
            if (token.start in issues) continue
            val name = token.text
            // Rename the declaration only. Never discard a potentially effectful initializer,
            // capture a global, or introduce the special environment binding.
            val replacement = "_$name".takeIf {
                single && localIdentifier.matches(name) && names[name] == 1 && it !in names &&
                    it != "_ENV" && "_ENV" !in names && tokens.getOrNull(id + 1)?.text != ":"
            }
            issues[token.start] = Finding(Kind.UNUSED, token.start, token.end, name,
                "未使用的局部变量 $name", replacement)
        }
    }

    private fun redundantNil(source: String, tokens: List<LuaToken>, node: Local): Finding? {
        val name = node.names.singleOrNull() ?: return null
        val literal = node.values.singleOrNull() as? Literal ?: return null
        val token = tokens[literal.start]
        if (token.text != "nil" || literal.start != name.stop + 1 || tokens[name.start].text == "_ENV") return null
        val next = tokens.getOrNull(node.stop)
        if (next != null && next.kind != "name" && next.text != ";") return null
        val equals = tokens[name.stop]
        val start = tokens[name.start].end
        if (equals.text != "=" || token.end - start !in 4..128) return null
        // Require exact source adjacency: comments, annotations, CRLF and grouped expressions stay intact.
        fun horizontal(from: Int, to: Int) = (from until to).all { source[it] == ' ' || source[it] == '\t' }
        if (!horizontal(start, equals.start) || !horizontal(equals.end, token.start)) return null
        return Finding(Kind.REDUNDANT_NIL, equals.start, token.end, source.substring(equals.start, token.end),
            "多余的 nil 初始化，局部变量未赋初值时默认为 nil", "", start, source.substring(start, token.end))
    }
}
