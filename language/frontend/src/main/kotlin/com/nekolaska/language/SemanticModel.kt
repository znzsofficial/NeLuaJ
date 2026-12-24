package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*
import com.nekolaska.editor.LuaAstBindings

/** A read-only view of one parse. Ranges are half-open UTF-16 spans expressed with `until`. */
class SemanticModel internal constructor(private val syntax: ModernLua.Parsed,
                                        private val evidence: ModernTypes.Evidence?,
                                        annotations: List<ModernLua.Annotation>) {
    enum class Origin { ANNOTATION, DOC, INFERRED, UNKNOWN }
    data class Symbol(val name: String, val declaration: IntRange, val line: Int, val role: String,
                      val origin: Origin, val spelling: String?, val declaredType: SemanticType,
                      val type: SemanticType) {
        val displayType: String? get() = if (type != declaredType) spelling?.removeSuffix("?") else spelling
    }

    private val explicit = annotations.associateBy { it.offset }
    private val tokens = syntax.tokens

    data class Returns(val slots: List<SemanticType>, val open: Boolean)

    /** An empty flow result must not resurrect stale fields from the lexical projection. */
    data class Fields(val authoritative: Boolean, val types: Map<String, SemanticType>) {
        fun labels() = types.mapValues { requireNotNull(it.value.canonical) }
    }

    private val membersByOffset by lazy {
        buildMap<Int, Member> {
            syntax.index.visit { node -> if (node is Member) put(tokens[node.key.start].start, node) }
        }
    }

    fun fieldsAt(memberOffset: Int): Fields? = try {
        membersByOffset[memberOffset]?.let { evidence?.query()?.suggestions(it) }
    } catch (_: IllegalStateException) { null } catch (_: StackOverflowError) { null }

    private val callsByRange by lazy {
        buildMap<IntRange, Call> {
            syntax.index.visit { node ->
                if (node is Call) put(tokens[node.start].start until tokens[node.stop - 1].end, node)
            }
        }
    }

    /** Exact source range distinguishes nested calls that share the same start. */
    fun returnsAt(range: IntRange): Returns? {
        val call = callsByRange[range] ?: return null
        val query = evidence?.query() ?: return null
        return try {
            val sequence = query.callResults(call)
            Returns(sequence.slots.map { it?.semantic ?: SemanticType.Unknown }, sequence.open)
        } catch (_: IllegalStateException) { null } catch (_: StackOverflowError) { null }
    }

    /** One query budget per diagnostic pass; exhaustion only suppresses arity advice. */
    internal fun arityQuery() = evidence?.query()

    fun symbolAt(offset: Int): Symbol? {
        val pos = tokens.binarySearchBy(offset) { it.start }
        val word = if (pos >= 0 && tokens[pos].kind == "name") pos else if (pos >= 0) pos - 1 else -pos - 2
        val token = tokens.getOrNull(word) ?: return null
        if (token.kind != "name" || offset !in token.start..token.end) return null
        val id = syntax.facts.owners[word]
        val declaration = tokens.getOrNull(id) ?: return null
        if (declaration.kind != "name" || declaration.text != token.text) return null
        return binding(id, word)
    }

    fun declarationAt(offset: Int): Symbol? {
        val id = tokens.binarySearchBy(offset) { it.start }
        if (id < 0 || syntax.facts.owners[id] != id) return null
        return binding(id, id)
    }

    data class Signature(val parameters: List<String>, val vararg: Boolean, val async: Boolean)
    data class Candidate(val symbol: Symbol, val signature: Signature?)

    private val functions by lazy {
        buildMap<Int, FunctionExpr> {
            syntax.index.visit { node ->
                when (node) {
                    is FunctionDecl -> if (node.target is Name) put(node.target.start, node.function)
                    is Local -> if (node.destructure.isEmpty()) node.names.forEachIndexed { i, name ->
                        (node.values.getOrNull(i) as? FunctionExpr)?.let { put(name.start, it) }
                    }
                    is Assign -> if (node.targets.size == 1)
                        (node.values.singleOrNull() as? FunctionExpr)?.let { put(node.start, it) }
                    else -> Unit
                }
            }
        }
    }

    /** The token at offset can be an incomplete prefix or an editor placeholder. */
    fun visibleAt(offset: Int, prefix: String): List<Candidate> {
        val at = tokens.binarySearchBy(offset) { it.start }
        if (at < 0 || tokens[at].kind != "name") return emptyList()
        val facts = syntax.facts
        if (facts.owners[at] == -2 || facts.owners[at] == at) return emptyList()
        val changed = mutableSetOf<Int>()
        val globals = linkedMapOf<String, Int>()
        val direct = syntax.tree.statements.associateBy { if (it is FunctionDecl) it.target.start else it.start }
        val names = LuaAstBindings.visibleAt(tokens, syntax.tree, at, prefix) { use, id, _ ->
            if (use < at && syntax.index.role(use) != "R") {
                if (id >= 0) changed.add(id) else {
                    val name = tokens[use].text
                    val stmt = direct[use]
                    when {
                        stmt is FunctionDecl && stmt.target.start == use -> globals[name] = use
                        stmt is Assign && stmt.targets.size == 1 && stmt.start == use && stmt.stop <= at -> globals[name] = use
                        else -> globals.remove(name)
                    }
                }
            }
        }.toMutableMap()
        for ((name, id) in globals) {
            if (names.size >= 128) break
            if (name.length > prefix.length && name.startsWith(prefix)) names.putIfAbsent(name, id)
        }
        if (names.isEmpty()) return emptyList()
        val proven = mutableSetOf<Int>()
        facts.guards.collect(at, proven)
        if (syntax.index.role(at) == "R") evidence?.assignments?.collect(at, proven)
        return names.values.map { id ->
            val fn = functions[id]?.takeUnless { id in changed }
            val symbol = binding(id, at, id in proven)
            Candidate(symbol, fn?.let {
                Signature(it.parameters.map { p -> tokens[p.start].text }, it.vararg, it.async)
            } ?: (symbol.type.narrowed(true) as? SemanticType.Callback)?.let {
                Signature(it.parameters.map { parameter -> requireNotNull(parameter.canonical) }, false, false)
            })
        }
    }

    private fun binding(id: Int, word: Int, nonNil: Boolean = word != id && syntax.facts.nonNil[word]): Symbol {
        val token = tokens[id]
        val annotation = explicit[token.start]
        val doc = evidence?.hint(token.start)
        val stable = evidence?.stable?.get(id)
        val spelling = annotation?.type ?: doc ?: evidence?.patterns?.get(token.start) ?: stable?.canonical
        val origin = when {
            annotation != null -> Origin.ANNOTATION
            doc != null -> Origin.DOC
            spelling != null -> Origin.INFERRED
            else -> Origin.UNKNOWN
        }
        val declared = stable ?: annotation?.semanticType ?: SemanticType.of(spelling)
        val role = if (word == id) "D" else syntax.index.role(word)
        return Symbol(token.text, token.start until token.end, token.line, role, origin, spelling, declared,
            declared.narrowed(nonNil))
    }
}
