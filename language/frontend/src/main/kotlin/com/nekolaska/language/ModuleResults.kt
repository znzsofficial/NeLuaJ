package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*

/** Shared return evidence. Symbolic module targets stay advisory and file-local
 * inferences never become declared parameter or return contracts. */
internal class ModuleResults(private val facts: SemanticFacts, private val types: ModernTypes,
                             private val tokens: List<LuaToken>) {
    data class Target(val module: String, val member: String?, val awaited: Boolean)
    data class Value(val semantic: SemanticType = SemanticType.Unknown, val target: Target? = null, val slot: Int = 0,
                     val fields: Map<FieldPath, String> = emptyMap(), val field: FieldPath? = null,
                     val forwardsFields: Boolean = true, val nonNil: Boolean = false,
                     val freshTable: Boolean = false) {
        val type: String? get() = semantic.canonical
        val plainTable get() = semantic is SemanticType.Named && semantic.name == "table"
    }

    private var remaining = 32_768
    private val locals = mutableMapOf<Int, Value?>()
    private val calls = mutableMapOf<Call, Target>()
    private companion object {
        const val MAX_KEY = 128
    }

    private val readPaths get() = facts.tables.readPaths

    fun register(call: Call, target: Target) {
        calls[call] = target
    }

    /** A null slot is one unknown value. An open tail may supply zero or more values. */
    class Sequence(val slots: List<Value?>, val open: Boolean) {
        val empty get() = !open && slots.isEmpty()
        fun scalar(): Value? = if (empty) Value(SemanticType.Nil) else slots.firstOrNull()

        companion object {
            val UNKNOWN = Sequence(emptyList(), true)
            val NONE = Sequence(emptyList(), false)
            fun fixed(types: List<SemanticType>) = if (types.isEmpty()) NONE else Sequence(types.map { Value(it) }, false)
        }
    }

    private val summaries = mutableMapOf<FunctionExpr, Sequence>()
    private var nesting = 0
    fun localCall(call: Call): Sequence {
        val direct = if (call.prefixAwait) call.arguments.singleOrNull() as? Call ?: return Sequence.UNKNOWN else call
        if (!call.prefixAwait) types.callbackContract(direct.callee)?.let { signature ->
            return Sequence.fixed(signature.returns)
        }
        val fn = facts.callTargets.resolve(direct.callee) ?: return Sequence.UNKNOWN
        if (fn.async != call.prefixAwait) return Sequence.UNKNOWN
        return functionResults(fn)
    }

    fun functionResults(fn: FunctionExpr): Sequence {
        summaries[fn]?.let { return it }
        if (nesting >= 16 || --remaining < 0) return Sequence.UNKNOWN
        // Recursive edges have no evidence until their enclosing summary is complete.
        summaries[fn] = Sequence.UNKNOWN
        nesting++
        try {
            return summarize(fn).also { summaries[fn] = it }
        } finally {
            nesting--
        }
    }

    private val constructors = mutableMapOf<Table, Value>()
    fun field(expr: Expr): String? {
        val (base, key) = facts.tables.path(expr) ?: return null
        return field(base, key)
    }

    fun field(base: Expr, key: FieldPath): String? = fields(base, key)?.values?.get(key)

    fun suggestions(member: Member): SemanticModel.Fields? {
        val (base, key) = facts.tables.path(member) ?: return null
        val prefix = key.dropLast(1)
        val all = fields(base, key) ?: return null
        return SemanticModel.Fields(all.authoritative, buildMap {
            for ((path, type) in all.values) if (path.size == key.size && path.dropLast(1) == prefix &&
                !path.last().startsWith('\u0000') && type != "nil") put(path.last(), SemanticType.of(type))
        })
    }

    private class Fields(val authoritative: Boolean, val values: Map<FieldPath, String>)
    private val resolving = mutableSetOf<Int>()
    private class StoreInput(val rhs: Expr, val fields: Map<FieldPath, String>)
    private val inputs = mutableMapOf<Int, StoreInput>()

    private fun fields(base: Expr, key: FieldPath): Fields? {
        if (key.size > MAX_RESULT_PATH || --remaining < 0) return null
        var init = base
        var slot = 0
        if (base is Name) {
            val id = facts.owners[base.start]
            val origin = facts.tables.origin(base)
            if (types.declaration(id) != null || origin != id && types.declaration(origin) != null) return null
            val source = facts.tables.source(base) ?: return null
            init = source.expression
            slot = source.slot
        }
        while (init is Group) init = init.value
        val readable = base !is Name || facts.tables.readable(base, key)
        val returned = if (init is Call) localCall(init).slots.getOrNull(slot) else null
        if (!readable && (init is Table || returned?.freshTable == true)) {
            val (block, stores) = facts.tables.stores(base, key)
                ?: return if (init is Call) Fields(true, emptyMap()) else null
            val id = facts.tables.origin(base)
            if (!resolving.add(id)) {
                val input = inputs[id] ?: return null
                if (base.start !in input.rhs.start until input.rhs.stop) return null
                return Fields(true, input.fields)
            }
            try {
                val initial = if (init is Table) constructors.getOrPut(init) { tableResult(init) }.fields
                    else requireNotNull(returned).fields
                return Fields(true, afterStores(id, block, stores, base.start, initial))
            } finally {
                resolving.remove(id)
            }
        }
        val result = when (init) {
            is Table -> if (readable) constructors.getOrPut(init) { tableResult(init) } else null
            is Call -> returned
            else -> null
        } ?: return null
        if (!result.plainTable && result.fields.isEmpty()) return null
        return Fields(init is Call, if (readable) result.fields else emptyMap())
    }

    /** Follow only structured paths. A store hidden inside a loop or handler
     * leaves the traversal incomplete, so none of its pre-store facts escape. */
    private fun afterStores(id: Int, block: Block, stores: List<Assign>, use: Int,
                            initial: Map<FieldPath, String>): Map<FieldPath, String> {
        val pending = stores.toMutableSet()
        var answer: Map<FieldPath, String>? = null
        fun walk(body: Block, incoming: Map<FieldPath, String>): Map<FieldPath, String>? {
            var state = incoming
            for (stmt in body.statements) {
                if (--remaining < 0) return null
                if (use in stmt.start until stmt.stop) answer = state
                when (stmt) {
                    is Assign -> if (pending.remove(stmt)) {
                        val field = facts.tables.path(stmt.targets.single())?.second?.singleOrNull() ?: return null
                        val expr = stmt.values.single()
                        remaining -= state.size
                        if (remaining < 0) return null
                        val next = state.filterTo(linkedMapOf()) { it.key.first() != field }
                        inputs[id] = StoreInput(expr, state)
                        try {
                            val type = types.infer(expr)
                            if (type != null && type != "nil") next[listOf(field)] = type
                            if (expr is Table) for ((path, child) in tableResult(expr).fields) {
                                if (path.size < MAX_RESULT_PATH) next[listOf(field) + path] = child
                            }
                        } finally {
                            inputs.remove(id)
                        }
                        state = next
                    }
                    is Do -> state = walk(stmt.body, state) ?: return null
                    is If -> {
                        var joined = if (stmt.exhaustive) null else state
                        for (branch in stmt.branches) {
                            val after = walk(branch.body, state) ?: return null
                            if (branch.body.statements.lastOrNull() !is Return) {
                                remaining -= joined?.size ?: 0
                                if (remaining < 0) return null
                                joined = joined?.filter { (key, type) -> after[key] == type } ?: after
                            }
                        }
                        state = joined.orEmpty()
                    }
                    else -> Unit
                }
            }
            return state
        }
        walk(block, initial) ?: return emptyMap()
        return if (pending.isEmpty()) answer.orEmpty() else emptyMap()
    }

    // Register before collecting signatures so the local cache is independent of visit order.
    fun value(expr: Expr, depth: Int = 0): Value? {
        if (depth >= 32 || --remaining < 0) return null
        if (expr is Group) return value(expr.value, depth + 1)
        types.inferred(expr)?.let { return Value(it) }
        if (expr is Call) return calls[expr]?.let { Value(target = it) }
        if (expr is Member || expr is Index) {
            val (base, key) = facts.tables.path(expr) ?: return null
            if (base is Name) {
                val uses = readPaths[facts.owners[base.start]] ?: return null
                for (end in 1 until key.size) if (key.subList(0, end) in uses) return null
            } else if (base !is Call && !(base is Group && base.value is Call)) return null
            val source = value(base, depth + 1) ?: return null
            if (source.target == null || source.field != null || !source.forwardsFields) return null
            return source.copy(field = key, nonNil = false)
        }
        if (expr !is Name) return null
        val id = facts.owners[expr.start]
        if (id < 0 || id in facts.mutable) return null
        val saved = binding(id, depth) ?: return null
        // Narrow the use, never the cached declaration shared by both branches.
        return if (facts.nonNil[expr.start]) saved.copy(nonNil = true) else saved
    }

    private fun binding(id: Int, depth: Int): Value? {
        if (id in locals) return locals[id]
        val local = facts.index.local(id) ?: return null
        if (local.capture || local.values.isEmpty()) return null
        if (local.destructure.isNotEmpty()) {
            pattern(local)
            return locals[id]
        }
        remaining -= local.names.size
        if (remaining < 0) return null
        val pos = local.names.indexOfFirst { it.start == id }
        if (pos < 0) return null
        val index = minOf(pos, local.values.lastIndex)
        val init = local.values[index]
        // Only an unparenthesized final call can supply additional slots.
        val result = if (pos == index) value(init, depth + 1)
            else if (init is Call && pos - index < 32) calls[init]?.let { Value(target = it, slot = pos - index) }
            else null
        // A saved call can still carry a primitive. Its table identity is safe
        // only for a direct binding with no uses except field reads.
        val saved = if (result?.target != null &&
            (id !in readPaths || init !is Call && !(init is Group && init.value is Call)))
            result.copy(forwardsFields = false) else result
        locals[id] = saved
        return saved
    }

    // Resolve the whole pattern once using the existing lexical binding IDs.
    // Only fresh call results qualify. A saved table may already have escaped.
    private fun pattern(local: Local) {
        remaining -= local.names.size + local.destructure.size
        if (remaining < 0) return
        for (name in local.names) locals[name.start] = null
        val source = local.values.singleOrNull() ?: return
        val call = (if (source is Group) source.value else source) as? Call ?: return
        val target = calls[call] ?: return
        val paths = arrayOfNulls<FieldPath>(local.destructure.size)
        for ((i, read) in local.destructure.withIndex()) {
            val parent = read.parent
            val prefix = if (parent == null) emptyList() else paths[parent] ?: continue
            // Sequence positions are numeric, not string fields named "1".
            if (prefix.size >= MAX_RESULT_PATH || read.key.length > MAX_KEY || read.key.first().isDigit()) continue
            val path = prefix + read.key
            paths[i] = path
            val name = local.names[read.binding ?: continue]
            locals[name.start] = Value(target = target, field = path, forwardsFields = false)
        }
    }

    // Flatten fresh constructors only. No nested values or AST nodes survive.
    private fun tableResult(table: Table, declared: String? = null): Value {
        val plain = Value(SemanticType.Named("table"), freshTable = true)
        val fields = mutableMapOf<FieldPath, String>()
        fun collect(node: Table, prefix: FieldPath, shape: String?) {
            if (prefix.size >= MAX_RESULT_PATH) return
            remaining -= node.fields.size * (prefix.size + 1)
            if (remaining < 0) return
            val items = facts.tables.items(node) ?: return
            val declaredFields = shape?.let(types::shape)
            for ((name, expr) in items) {
                val key = prefix + name
                val contract = declaredFields?.get(name)?.let(LuaPrimitives::canonical)
                if (expr is Table) {
                    fields[key] = "table"
                    collect(expr, key, contract)
                    continue
                }
                if (expr is FunctionExpr) {
                    fields[key] = "function"
                    continue
                }
                if (expr is Call && expr !in calls) {
                    val returned = localCall(expr).scalar()
                    if (returned?.plainTable == true && returned.fields.isNotEmpty()) {
                        remaining -= returned.fields.size * key.size
                        if (remaining < 0) return
                        fields[key] = "table"
                        for ((child, type) in returned.fields) {
                            if (key.size + child.size <= MAX_RESULT_PATH) fields[key + child] = type
                        }
                        continue
                    }
                }
                val type = value(expr)?.type ?: contract ?: continue
                val base = type.removeSuffix("?")
                if (LuaPrimitives.isBuiltin(base) && base != "function" && base != "table")
                    fields[key] = type
            }
        }
        collect(table, emptyList(), declared)
        return if (remaining < 0) plain else plain.copy(fields = fields)
    }

    private val useCount by lazy {
        val counts = IntArray(facts.owners.size)
        facts.owners.forEachIndexed { token, id -> if (id >= 0 && token != id) counts[id]++ }
        counts
    }

    /** A table local returned by its only use is still fresh. Reject upvalues,
     * aliases, field writes and any read before the return, including closures. */
    private fun fresh(expr: Expr, fn: FunctionExpr): Table? {
        if (expr is Table) return expr
        if (expr !is Name) return null
        val id = facts.owners[expr.start]
        if (id !in fn.body.start until expr.start || id in facts.mutable || useCount[id] != 1) return null
        val local = facts.index.local(id) ?: return null
        if (local.names.size != 1 || local.destructure.isNotEmpty() || local.capture) return null
        return local.values.singleOrNull() as? Table
    }

    fun summarize(fn: FunctionExpr): Sequence {
        val declared = types.returnContract(fn)
        if (declared is SemanticType.Tuple) return Sequence.fixed(declared.slots)
        val explicit = declared?.canonical
        val fallback = declared?.let { Value(it) }
        val paths = mutableListOf<Return>()
        // Only inspect blocks that terminate on every path. Never descend into
        // nested functions, synthetic expression returns or cleanup handlers.
        fun exits(block: Block): Boolean {
            for (stmt in block.statements) {
                if (--remaining < 0) return false
                when (stmt) {
                    is Return -> {
                        paths.add(stmt)
                        return true
                    }
                    is If -> {
                        val exhaustive = stmt.exhaustive
                        for (branch in stmt.branches) {
                            // A partial path might contain an unanalyzed return.
                            if (!exits(branch.body)) return false
                        }
                        if (exhaustive) return true
                    }
                    is Local, is Assign, is Invoke, is FunctionDecl -> Unit
                    else -> return false
                }
            }
            return false
        }
        if (!exits(fn.body) || paths.isEmpty()) {
            if (fn.body.statements.all { it is Local || it is Assign || it is Invoke || it is FunctionDecl })
                return Sequence.NONE
            return if (fallback == null) Sequence.UNKNOWN else Sequence(listOf(fallback), true)
        }
        // Keep symbolic slots until every module (including later mutations) is indexed.
        // Parenthesized calls and non-final calls contribute only one value.
        fun slot(path: Return, i: Int): Value? {
            if (i < path.values.size) {
                val expr = path.values[i]
                val table = fresh(expr, fn)
                if (table != null) return tableResult(table, if (i == 0) explicit else null)
                if (expr is Call && expr !in calls) localCall(expr).scalar()?.let { return it }
                return value(expr)
            }
            val tail = path.values.lastOrNull() as? Call ?: return null
            val target = calls[tail] ?: return localCall(tail).slots.getOrNull(i - path.values.lastIndex)
            if (--remaining < 0) return null
            return Value(target = target, slot = i - path.values.lastIndex)
        }
        var open = false
        var count = Int.MAX_VALUE
        for (path in paths) {
            val tail = path.values.lastOrNull()
            val width = when {
                tail is Call && tail in calls -> { open = true; 32 }
                tail is Call -> {
                    val result = localCall(tail)
                    if (result.open) open = true
                    path.values.lastIndex + result.slots.size
                }
                tail is Literal && tokens[tail.start].text == "..." -> { open = true; path.values.lastIndex }
                ArityChecks.openResult(tail, tokens) -> { open = true; path.values.size }
                else -> path.values.size
            }
            if (width > 32 || count != Int.MAX_VALUE && width != count) open = true
            count = minOf(count, width, 32)
        }
        if (count == 0) return when {
            !open -> Sequence.NONE
            fallback != null -> Sequence(listOf(fallback), true)
            else -> Sequence.UNKNOWN
        }
        fun agreed(i: Int): Value? {
            var common = slot(paths.first(), i) ?: return null
            for (p in 1 until paths.size) {
                val next = slot(paths[p], i) ?: return null
                if (common == next) continue
                if (common.plainTable && next.plainTable) {
                    common = common.copy(freshTable = common.freshTable && next.freshTable,
                        fields = common.fields.filter { (key, type) -> next.fields[key] == type })
                } else if (common.copy(forwardsFields = next.forwardsFields) == next) {
                    common = common.copy(forwardsFields = false)
                } else if (common.semantic !== SemanticType.Unknown && next.semantic !== SemanticType.Unknown &&
                    common.fields.isEmpty() && next.fields.isEmpty()) {
                    common = Value(LuaPrimitives.join(common.semantic, next.semantic) ?: return null)
                } else return null
            }
            return common
        }
        val slots = List(count) { i ->
            when {
                i != 0 || explicit == null -> agreed(i)
                explicit == "table" -> agreed(i)?.takeIf { it.plainTable } ?: fallback
                types.shape(explicit) != null -> {
                    val inferred = agreed(i)
                    if (inferred?.plainTable == true) inferred.copy(semantic = requireNotNull(declared)) else fallback
                }
                else -> fallback
            }
        }
        return Sequence(slots, open)
    }
}
