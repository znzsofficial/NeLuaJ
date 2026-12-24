package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*
import com.nekolaska.language.ModuleResults.Target
import com.nekolaska.language.ModuleResults.Value

/** One bounded project check. Only signatures and call sites survive the file pass.
 * No disk reads, module execution, source rewriting or persistent cache. */
class ModuleContracts {
    private companion object { const val MAX_SITES = 4096 }

    /** A sealed single-file contribution. Linking is deliberately repeated on every
     * graph: unsafe aliases, missing modules and inferred returns can all change. */
    class Contribution private constructor(private val file: ModuleContracts) {
        companion object {
            fun analyze(path: String, source: String): Pair<ModernLua.Result, Contribution> {
                val facts = ModuleContracts()
                return facts.analyze(path, source) to Contribution(facts)
            }
        }

        val cacheable: Boolean get() = file.available && file.shapes.cacheable && file.sites.size <= 128 &&
            file.unsafe.size <= 128 && file.exports.values.all { it.size <= 128 }

        fun link(into: ModuleContracts) {
            if (!into.available) return
            if (!file.available || file.sites.size > MAX_SITES - into.sites.size) {
                into.available = false
                return
            }
            for ((name, signatures) in file.exports) {
                if (into.exports.put(name, signatures) != null) into.unsafe.add(name)
            }
            into.entries.putAll(file.entries)
            into.shapes.link(file.shapes)
            into.unsafe.addAll(file.unsafe)
            into.sites.addAll(file.sites)
        }
    }
    private data class Signature(val range: IntRange, val params: List<SemanticType?>, val results: ModuleResults.Sequence,
                                 val explicitTuple: Boolean, val async: Boolean)
    private sealed interface Site { val path: String; val line: Int; val target: Target }
    private data class CallSite(override val path: String, override val line: Int, override val target: Target,
                                val args: List<Value?>, val open: Boolean, val expected: List<SemanticType?>,
                                val returnPrefix: Int?) : Site
    private data class ReadSite(override val path: String, override val line: Int, override val target: Target,
                                 val read: Value, val expected: SemanticType) : Site
    private val exports = mutableMapOf<String, Map<String, Signature>>()
    private val entries = mutableMapOf<String, Signature>()
    private val unsafe = mutableSetOf<String>()
    private val shapes = ModuleShapes()
    private val sites = mutableListOf<Site>()
    private var available = true

    fun exclude(module: String) { unsafe.add(module); shapes.exclude(module) }

    fun exportedFunctions(module: String): List<String> =
        if (!available || module in unsafe) emptyList() else exports[module]?.keys?.toList().orEmpty()

    fun analyze(path: String, source: String): ModernLua.Result {
        val (result, checked) = NeLuaSource.checked(source)
        val tree = result.parsed ?: return result
        val name = ApplicationModules.name(path) ?: return result
        if (!available || result.issues.isNotEmpty()) return result
        try {
            val file = FileFacts(tree, checked ?: ModernTypes(result, tree))
            shapes.collect(name, path, result, file.types)
            if (name in exports) unsafe.add(name)
            file.calls(path)
            exports[name] = file.signatures()
            file.entry?.let { entries[name] = it }
        } catch (_: IllegalStateException) {
            available = false
        } catch (_: StackOverflowError) {
            available = false
        }
        return result
    }

    private fun Target.resolve(): Signature? = when {
        module in unsafe -> null
        member == null -> entries[module]
        else -> exports[module]?.get(member)
    }

    private fun Target.hasResults(fn: Signature) = if (member == null) awaited else fn.async == awaited

    /** Query a fully linked, statically resolved module call. The caller checks the
     * local binding and escapes. Segments are literal keys, never split on dots.
     * Slot is zero-based. Neither inference objects nor mutable maps escape. */
    fun returnFields(module: String, member: String, path: List<String> = emptyList(),
                     slot: Int = 0, awaited: Boolean = false): Map<String, String> {
        if (!available || slot !in 0..31 || path.size >= MAX_RESULT_PATH) return emptyMap()
        val target = Target(module, member, awaited)
        val result = Value(target = target, slot = slot).resolveResult(module) ?: return emptyMap()
        if (!result.forwardsFields) return emptyMap()
        val prefix = result.path + path
        shapes.fieldsAt(result.type, prefix)?.let { return java.util.Collections.unmodifiableMap(it) }
        val fields = linkedMapOf<String, String>()
        for ((key, type) in result.value.fields) {
            if (key.size == prefix.size + 1 && !key.last().startsWith('\u0000') && key.subList(0, prefix.size) == prefix)
                fields[key.last()] = type
        }
        return java.util.Collections.unmodifiableMap(fields)
    }

    private class Resolved(val type: ModuleShapes.Type, val value: Value, val path: List<String>, val narrowed: Boolean,
                           val forwardsFields: Boolean)

    // Resolve only after indexing: a later file may overwrite or alias the producer.
    private fun Value.resolveResult(module: String): Resolved? {
        var current = this
        var owner = module
        var projection = emptyList<String>()
        var narrowed = false
        var forwardsFields = true
        // A single successor per slot. Bound both cycles and long forwarding chains.
        repeat(32) {
            if (projection.isEmpty() && current.nonNil) narrowed = true
            // A copied primitive remains usable, but projecting through an
            // escaped table (including a previously saved field) is unsafe.
            if (!current.forwardsFields) {
                if (projection.isNotEmpty()) return null
                forwardsFields = false
            }
            current.field?.let {
                if (it.size + projection.size > MAX_RESULT_PATH) return null
                projection = it + projection
            }
            if (current.semantic !== SemanticType.Unknown)
                return Resolved(ModuleShapes.Type(owner, current.semantic), current, projection, narrowed, forwardsFields)
            val source = current.target ?: return null
            owner = source.module
            val fn = source.resolve() ?: return null
            if (!source.hasResults(fn)) return null
            current = fn.results.slots.getOrNull(current.slot) ?: return null
        }
        return null
    }

    private fun Value.actualType(module: String, scalar: Boolean = false): ModuleShapes.Type? {
        // A saved or scalar result is nil when a declared tuple lacks that slot.
        if (scalar && target != null && field == null && !nonNil) {
            val fn = target.resolve() ?: return null
            if (target.hasResults(fn) && fn.explicitTuple && slot >= fn.results.slots.size) return ModuleShapes.Type(module, "nil")
        }
        val result = resolveResult(module) ?: return null
        val type = shapes.project(result.type, result.path)
            ?: result.value.fields[result.path]?.let { ModuleShapes.Type(result.type.module, it) } ?: return null
        return if (result.narrowed) type.copy(semantic = type.semantic.narrowed(true)).takeUnless { it.semantic === SemanticType.Nil } else type
    }

    private fun Value.fieldLabel() = buildString {
        for (key in field.orEmpty()) {
            if (key.startsWith('\u0000')) append("[${key.drop(1)}]")
            else if (key.isNotEmpty() && !key.first().isDigit() && key.all { it == '_' || it.isLetterOrDigit() }) {
                if (isNotEmpty()) append('.')
                append(key)
            } else append("[\"").append(key.replace("\"", "\\\"")).append("\"]")
        }
    }

    fun warnings(limit: Int = 32): List<String> {
        if (!available || limit <= 0) return emptyList()
        val out = shapes.warnings(limit)
        for (site in sites.sortedWith(compareBy({ it.path }, { it.line }))) {
            if (out.size >= limit) break
            val (module, member) = site.target
            val caller = ApplicationModules.name(site.path) ?: continue
            val label = if (member == null) "Worker $module" else "$module.$member"
            fun warn(text: String) {
                if (out.size < limit) out.add("${site.path}:${site.line} · $label $text")
            }
            if (site is ReadSite) {
                val actual = site.read.actualType(caller, scalar = true) ?: continue
                if (shapes.mismatch(ModuleShapes.Type(caller, site.expected), actual)) {
                    val origin = when {
                        site.read.field != null -> "返回表的字段 ${site.read.fieldLabel()} 为"
                        site.read.slot != 0 -> "第 ${site.read.slot + 1} 个返回值为"
                        else -> "返回"
                    }
                    warn("$origin ${shapes.display(actual)}，此处需要 ${shapes.display(ModuleShapes.Type(caller, site.expected))}")
                }
                continue
            }
            if (site !is CallSite) continue
            if (member == null && module !in exports && module !in unsafe) warn("找不到工程模块")
            val fn = site.target.resolve() ?: continue
            // Only the last bare call expands. A saved result or (call()) is one
            // value, even when its original producer returns several values.
            val tail = site.args.lastOrNull()?.takeIf { site.open && it.target != null }
            val source = tail?.target
            val expanded = source?.let { target -> target.resolve()?.takeIf { target.hasResults(it) }?.results }
            val count = when {
                !site.open -> site.args.size
                expanded != null && !expanded.open -> site.args.lastIndex + expanded.slots.size
                else -> null
            }
            if (count != null && count !in fn.range)
                warn("预计接收 ${ArityChecks.describe(fn.range)} 个参数，实际传入 $count 个")
            val end = count ?: if (tail == null) site.args.size else site.args.lastIndex + 32
            for (i in 0 until minOf(fn.params.size, end)) {
                val expected = fn.params[i] ?: continue
                val arg = if (i < site.args.size) site.args[i] else tail?.copy(slot = i - site.args.lastIndex)
                val actual = arg?.actualType(caller, scalar = tail == null || i < site.args.lastIndex) ?: continue
                val param = ModuleShapes.Type(module, expected)
                if (shapes.mismatch(param, actual)) warn("第 ${i + 1} 个参数需要 ${shapes.display(param)}，实际为 ${shapes.display(actual)}")
            }
            if (!site.target.hasResults(fn)) continue
            val slots = fn.results.slots
            val prefix = site.returnPrefix
            if (prefix != null && !fn.results.open && slots.size != site.expected.size)
                warn("此处需要返回 ${prefix + site.expected.size} 个值，实际返回 ${prefix + slots.size} 个")
            val pad = fn.explicitTuple && prefix == null
            for (i in site.expected.indices) {
                val expected = site.expected[i] ?: continue
                val actual = if (pad && i >= slots.size) ModuleShapes.Type(module, "nil")
                    else slots.getOrNull(i)?.actualType(module) ?: continue
                val destination = ModuleShapes.Type(caller, expected)
                if (shapes.mismatch(destination, actual)) {
                    val label = if (i == 0) "返回" else "第 ${i + 1} 个返回值为"
                    warn("$label ${shapes.display(actual)}，此处需要 ${shapes.display(destination)}")
                }
            }
        }
        return out
    }

    private inner class FileFacts(val tree: ModernLua.Parsed, val types: ModernTypes) {
        val tokens = tree.tokens
        val facts = tree.facts
        val owners = facts.owners
        val statements = tree.tree.statements
        fun word(node: Node) = tokens[node.start].text
        var entry: Signature? = null
        private val known = mutableMapOf<FunctionExpr, Signature>()
        private val results = ModuleResults(facts, types, tokens)

        private fun signature(fn: FunctionExpr) = known.getOrPut(fn) {
            Signature(ArityChecks.range(fn, tokens, types), fn.parameters.map { types.parameterContract(fn, it) },
                results.summarize(fn), types.returnContract(fn) is SemanticType.Tuple, fn.async)
        }

        private fun mayReturn(stmt: Stmt): Boolean = when (stmt) {
            is Return -> true
            is If -> stmt.branches.any { it.body.statements.any(::mayReturn) }
            is Loop -> stmt.body.statements.any(::mayReturn)
            is Do -> stmt.body.statements.any(::mayReturn)
            is Try -> stmt.body.statements.any(::mayReturn) || stmt.handler?.statements?.any(::mayReturn) == true
            is Selection -> stmt.cases.any { it.body.statements.any(::mayReturn) }
            else -> false
        }

        fun signatures(): Map<String, Signature> {
            val result = (statements.lastOrNull() as? Return)?.values?.singleOrNull() ?: return emptyMap()
            // An earlier conditional exit can supply an entirely different export.
            // Restrict summaries to modules with one provable top-level return.
            if (statements.dropLast(1).any(::mayReturn)) return emptyMap()
            if (result is FunctionExpr) entry = signature(result)
            val functions = mutableMapOf<Int, FunctionExpr>()
            val table = (result as? Name)?.let { owners[it.start] }
            if (table != null && (table < 0 || table in facts.mutable)) return emptyMap()
            val allowed = hashSetOf(result.start, table ?: -1)
            var constructor = result as? Table
            val members = mutableMapOf<String, Expr>()
            for (stmt in statements) {
                when (stmt) {
                    is Local -> if (stmt.names.size == 1 && stmt.destructure.isEmpty()) {
                        val id = stmt.names.single().start
                        val init = stmt.values.singleOrNull()
                        if (id == table) constructor = init as? Table
                        if (init is FunctionExpr) functions[id] = init
                    }
                    is FunctionDecl -> if (stmt.local) functions[stmt.target.start] = stmt.function
                    else -> Unit
                }
                if (table == null) continue
                val (target, value) = when (stmt) {
                    is FunctionDecl -> stmt.target to stmt.function
                    is Assign -> if (stmt.op == "=") stmt.targets.singleOrNull() to stmt.values.singleOrNull() else continue
                    else -> continue
                }
                if (target !is Member || target.method || target.base !is Name || owners[target.start] != table || value == null) continue
                allowed.add(target.start)
                if (members.put(word(target.key), value) != null) return emptyMap()
            }
            // Reject aliases, conditional/dynamic writes and any unexplained escape.
            if (table != null) functions[table]?.let { entry = signature(it) }
            if (table != null && owners.indices.any { owners[it] == table && it !in allowed }) return emptyMap()
            for (field in (constructor ?: return emptyMap()).fields) {
                val key = TableKeys.name(field, tokens) ?: return emptyMap()
                if (members.put(key, field.value) != null) return emptyMap()
            }
            val signatures = mutableMapOf<String, Signature>()
            for ((key, value) in members) {
                val fn = when (value) {
                    is FunctionExpr -> value
                    is Name -> functions[owners[value.start].takeUnless { it in facts.mutable }]
                    else -> null
                } ?: continue
                signatures[key] = signature(fn)
            }
            return signatures
        }

        fun calls(path: String) {
            val imports = mutableMapOf<Int, String>()
            val consumed = hashSetOf<Call>()
            val awaited = mutableMapOf<Expr, Call>()
            val expected = mutableMapOf<Expr, List<SemanticType?>>()
            val returnPrefixes = mutableMapOf<Call, Int>()
            // Lua adjusts non-final expressions and parenthesized calls to one value.
            fun destinations(values: List<Expr>, targets: List<SemanticType?>) {
                for ((i, expr) in values.withIndex()) {
                    if (i >= targets.size) break
                    val end = if (i == values.lastIndex && expr is Call) targets.size else i + 1
                    var call = expr
                    while (call is Group) call = call.value
                    if (call is Call || (call is Member || call is Index || call is Name) && targets[i] != null)
                        expected[call] = targets.subList(i, end)
                }
            }
            fun requireName(expr: Expr?): String? {
                val call = expr as? Call ?: return null
                if (call.callee !is Name || word(call) != "require" || owners[call.start] != -1) return null
                val arg = call.arguments.singleOrNull() as? Literal ?: return null
                return tokens[arg.start].literal as? String
            }
            facts.index.visit { node ->
                when (node) {
                    is Local -> if (node.destructure.isEmpty()) {
                        destinations(node.values, node.names.map { types.declaration(it.start) })
                        val init = node.values.singleOrNull()
                        val id = node.names.singleOrNull()?.start
                        if (init != null && id != null) {
                            requireName(init)?.let {
                                imports[id] = it
                                consumed.add(init as Call)
                            }
                        }
                    }
                    is Assign -> if (node.op == "=") destinations(node.values, node.targets.map { target ->
                        if (target is Name) types.declaration(owners[target.start]) else null
                    })
                    is Return -> types.expectedReturn(node)?.let { type ->
                        val tuple = (type as? SemanticType.Tuple)?.slots
                        destinations(node.values, tuple ?: listOf(type))
                        // Even a zero-slot suffix needs a count check after linking.
                        val tail = node.values.lastOrNull() as? Call
                        if (tuple != null && tail != null && node.values.lastIndex <= tuple.size)
                            returnPrefixes[tail] = node.values.lastIndex
                    }
                    is Call -> if (node.prefixAwait) awaited[node.arguments.single()] = node
                    else -> Unit
                }
            }
            val used = hashSetOf<Int>()
            val pending = mutableListOf<Pair<Call, Target>>()
            facts.index.visit { node ->
                if (node !is Call) return@visit
                if (node !in consumed) requireName(node)?.let(unsafe::add)
                val target = node.callee as? Member ?: return@visit
                if (target.method || target.base !is Name) return@visit
                val receiver = owners[target.start]
                val worker = receiver == -1 && word(target) == "Task" && word(target.key) == "request"
                fun string(i: Int) = (node.arguments.getOrNull(i) as? Literal)?.let { tokens[it.start].literal as? String }
                val module = if (worker) {
                    if (string(0) != "worker") return@visit
                    string(1)?.takeIf { it.length <= 240 } ?: return@visit
                } else imports[receiver] ?: return@visit
                if (!worker) used.add(target.start)
                val wait = awaited[node]
                val origin = Target(module, if (worker) null else word(target.key), wait != null)
                results.register(wait ?: node, origin)
                pending.add(node to origin)
                check(sites.size + pending.size <= MAX_SITES)
            }
            for ((node, origin) in pending) {
                val args = if (origin.member == null) node.arguments.drop(2) else node.arguments
                val values = args.mapTo(mutableListOf()) { results.value(it) }
                val tail = args.lastOrNull() as? Call
                var open = ArityChecks.openResult(args.lastOrNull(), tokens)
                if (tail != null && values.last()?.target == null) {
                    val sequence = results.localCall(tail)
                    open = sequence.open
                    if (sequence.empty) values.removeAt(values.lastIndex)
                    for (slot in sequence.slots.drop(1)) values.add(slot?.semantic?.takeUnless { it === SemanticType.Unknown }?.let { Value(it) })
                }
                val call = awaited[node] ?: node
                sites.add(CallSite(path, tokens[node.callee.start].line, origin,
                    values, open, expected[call].orEmpty(), returnPrefixes[call]))
            }
            for ((expr, destinations) in expected) {
                val key = when (expr) {
                    is Name -> expr
                    is Member -> expr.key
                    is Index -> expr.key
                    else -> continue
                }
                val type = destinations.firstOrNull() ?: continue
                val read = results.value(expr) ?: continue
                val target = read.target ?: continue
                sites.add(ReadSite(path, tokens[key.start].line, target, read, type))
                check(sites.size <= MAX_SITES)
            }
            for (i in owners.indices) {
                val module = imports[owners[i]] ?: continue
                if (i != owners[i] && i !in used) unsafe.add(module)
            }
        }
    }
}
