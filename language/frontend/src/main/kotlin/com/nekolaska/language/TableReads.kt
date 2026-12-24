package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*

internal typealias FieldPath = List<String>
internal const val MAX_RESULT_PATH = com.nekolaska.editor.LuaAstParser.MAX_DEPTH

/** One shared escape check for member calls, field types and module summaries. */
internal class TableReads(private val facts: SemanticFacts, private val tokens: List<LuaToken>) {
    private companion object { const val MAX_KEY = 128 }

    // String keys containing control characters are excluded from this index.
    // Keep numeric positions distinct from quoted digits, including in mixed tables.
    private fun position(expr: Expr): String? {
        val token = tokens[(expr as? Literal)?.start ?: return null]
        if (token.kind != "number") return null
        return token.text.toIntOrNull()?.takeIf { it > 0 }?.let { "\u0000$it" }
    }

    // Each constructor belongs to this syntax snapshot. Cache failed key proofs too.
    private val constructors = mutableMapOf<Table, Map<String, Expr>?>()
    @Synchronized fun items(table: Table): Map<String, Expr>? {
        if (table in constructors) return constructors[table]
        return indexItems(table).also { constructors[table] = it }
    }

    private fun indexItems(table: Table): Map<String, Expr>? {
        val result = linkedMapOf<String, Expr>()
        var sequence = 0
        var explicitPosition = false
        for (field in table.fields) {
            val key = field.key
            if (key is Literal && tokens[key.start].kind == "number") explicitPosition = true
            if (key == null && explicitPosition && field === table.fields.last() &&
                ArityChecks.openResult(field.value, tokens)) return null
            val name = if (key == null) "\u0000${++sequence}" else
                TableKeys.name(field, tokens)?.takeUnless { it.any(Char::isISOControl) } ?: position(key) ?: return null
            if (result.put(name, field.value) != null) return null
        }
        return result
    }

    // Match TableKeys.name: do not decode escapes or evaluate computed keys.
    fun indexName(index: Index): String? {
        val token = tokens[(index.key as? Literal)?.start ?: return null]
        if (token.kind != "string" || token.text.length !in 2..MAX_KEY + 2 ||
            token.text.first() !in "\"'" || '\\' in token.text) return null
        return token.literal as? String
    }

    fun path(expr: Expr): Pair<Expr, FieldPath>? {
        var base = expr
        val keys = mutableListOf<String>()
        while (base is Member || base is Index) {
            if (keys.size >= MAX_RESULT_PATH) return null
            val name = when (val part = base) {
                is Member -> {
                    if (part.method) return null
                    base = part.base
                    tokens[part.key.start].text
                }
                is Index -> {
                    base = part.base
                    indexName(part)?.takeUnless { it.any(Char::isISOControl) } ?: position(part.key) ?: return null
                }
            }
            if (name.length > MAX_KEY) return null
            keys.add(name)
        }
        keys.reverse()
        return base to keys
    }

    private class Access(val paths: Map<Int, Set<FieldPath>>, val writes: Map<Int, List<Assign>>,
                         val blocks: Map<Int, Block>, val aliases: Map<Int, Int>)
    fun origin(base: Name): Int = facts.owners[base.start].let { access.aliases[it] ?: it }
    // Symbolic module calls cannot prove freshness. Only local summaries may
    // use the combined read set of a call and its aliases.
    private val aliased by lazy { access.aliases.values.toSet() }
    val readPaths by lazy { access.paths.filterKeys { it !in access.writes && it !in aliased } }
    private val access by lazy {
        // The index visits parents first. Record only the outermost path for
        // each use, since reading a prefix separately can expose a nested table.
        val reads = arrayOfNulls<FieldPath>(facts.owners.size)
        val writes = BooleanArray(reads.size)
        val stores = mutableMapOf<Int, Assign>()
        val blocks = mutableMapOf<Int, Block>()
        val aliases = mutableMapOf<Int, Int>()
        val bindings = mutableSetOf<Int>()
        var budget = 4096
        facts.index.visit { node ->
            when (node) {
                is Member, is Index -> if (facts.owners[node.start] >= 0 && reads[node.start] == null && --budget >= 0) {
                    val read = path(node)
                    reads[node.start] = if (read != null && read.first is Name) read.second else emptyList()
                }
                is Block -> for (stmt in node.statements) if (stmt is Local)
                    for (name in stmt.names) blocks[name.start] = node
                is Assign -> {
                    for (target in node.targets) writes[target.start] = true
                    if (node.op == "=" && node.targets.size == 1 && node.values.size == 1)
                        stores[node.start] = node
                }
                is FunctionDecl -> writes[node.target.start] = true
                else -> Unit
            }
        }
        // Index siblings are unordered. A local can only refer to earlier declarations.
        for (target in blocks.keys.sorted()) {
            val node = facts.index.local(target) ?: continue
            if (node.names.size != 1 || node.capture || node.destructure.isNotEmpty()) continue
            val ref = node.values.singleOrNull() as? Name ?: continue
            val parent = facts.owners[ref.start]
            val root = aliases[parent] ?: parent
            if (root < 0 || target in facts.mutable || target in facts.captured ||
                root in facts.mutable || root in facts.captured) continue
            val local = facts.index.local(root) ?: continue
            if (local.capture || local.destructure.isNotEmpty()) continue
            val init = local.values.singleOrNull()
            if (init !is Call && !(local.names.size == 1 && init is Table)) continue
            aliases[target] = root
            bindings.add(ref.start)
        }
        val paths = mutableMapOf<Int, MutableSet<FieldPath>>()
        val assignments = mutableMapOf<Int, MutableList<Assign>>()
        val invalid = BooleanArray(reads.size)
        facts.owners.forEachIndexed { use, owner ->
            if (owner < 0 || use == owner || use in bindings) return@forEachIndexed
            val id = aliases[owner] ?: owner
            if (invalid[id]) return@forEachIndexed
            val key = reads[use]
            val store = stores[use]
            if (store != null && key?.size == 1) {
                assignments.getOrPut(id) { mutableListOf() }.add(store)
            } else if (key.isNullOrEmpty() || writes[use]) {
                invalid[id] = true
                paths.remove(id)
                assignments.remove(id)
            } else paths.getOrPut(id) { hashSetOf() }.add(key)
        }
        Access(paths, assignments, blocks, aliases)
    }

    fun readable(base: Name, key: FieldPath): Boolean {
        val id = origin(base)
        val uses = access.paths[id] ?: return false
        if (id in facts.mutable || id in access.writes) return false
        for (end in 1 until key.size) if (key.subList(0, end) in uses) return false
        return true
    }

    private val jumps by lazy { tokens.any { it.text == "goto" || it.text == "::" || it.text == "defer" } }

    /** Only allow direct stores in the declaring block, do blocks and if arms. */
    fun stores(base: Name, key: FieldPath): Pair<Block, List<Assign>>? {
        val id = origin(base)
        val writes = access.writes[id] ?: return null
        if (id in facts.mutable || id in facts.captured || jumps) return null
        val uses = access.paths[id] ?: return null
        for (end in 1 until key.size) if (key.subList(0, end) in uses) return null
        return (access.blocks[id] ?: return null) to writes
    }

    data class Source(val expression: Expr, val slot: Int)

    /** Only a bare final call can initialize more than one local. */
    fun source(base: Name): Source? {
        val id = origin(base)
        if (id < 0) return null
        val local = facts.index.local(id) ?: return null
        if (local.capture || local.destructure.isNotEmpty() || local.names.size > 64 || local.values.isEmpty()) return null
        val position = local.names.indexOfFirst { it.start == id }
        if (position < 0) return null
        val index = minOf(position, local.values.lastIndex)
        val expression = local.values[index]
        if (position != index && expression !is Call) return null
        return Source(expression, position - index)
    }

    fun initializer(base: Name, key: FieldPath): Expr? {
        if (!readable(base, key)) return null
        return source(base)?.takeIf { it.slot == 0 }?.expression
    }

    fun member(expr: Expr): Expr? {
        val (base, keys) = path(expr) ?: return null
        var value = if (base is Name) initializer(base, keys) ?: return null else base
        for (key in keys) {
            val table = value as? Table ?: return null
            value = items(table)?.get(key) ?: return null
        }
        return value
    }
}
