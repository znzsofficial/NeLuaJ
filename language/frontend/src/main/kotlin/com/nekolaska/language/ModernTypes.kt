package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*

/** Checks explicit contracts only. Unknown values and open tuples stay unknown.
 * The projection is used to read doc comments, never for expression semantics. */
internal class ModernTypes private constructor(private val syntax: ModernLua.Parsed,
    private val declarations: Declarations, private val snapshot: Evidence?) {
    constructor(result: ModernLua.Result, syntax: ModernLua.Parsed) : this(syntax, Declarations(result, syntax), null)

    class Declarations(result: ModernLua.Result, syntax: ModernLua.Parsed) {
        val hints = LuaTypeHints(result, syntax)
        val explicit = result.annotations.associateBy { it.offset }
    }

    // Never share ModuleResults, recursion guards or remaining work between queries.
    class Evidence(types: ModernTypes) {
        private val syntax = types.syntax
        private val declarations = types.declarations
        val stable = types.stableValues.toMap()
        val assignments = types.assignments
        val patternContracts = types.patternContracts.toMap()
        val patterns = types.patternTypes
        val returns = types.contracts.toList()
        val functionReturns = types.functionReturns.toMap()
        fun hint(offset: Int) = declarations.hints.typeOf(syntax.tokens.binarySearchBy(offset) { it.start })
        fun query() = ModernTypes(syntax, declarations, this)
        fun bindings(): Map<Int, String> = buildMap {
            putAll(patterns)
            for ((id, type) in stable) type.canonical?.let { put(syntax.tokens[id].start, it) }
        }
    }

    fun evidence() = Evidence(this)
    private val tokens = syntax.tokens
    private val facts = syntax.facts
    private val tree = facts.index
    private val hints = declarations.hints
    private val explicit = declarations.explicit
    private val issues = mutableListOf<ModernLua.Issue>()
    private val owners = facts.owners
    private val mutable = facts.mutable
    private val stableValues = mutableMapOf<Int, SemanticType>()
    private val assignments = NonNilRegions()
    private val results by lazy { ModuleResults(facts, this, tokens) }
    fun callResults(call: Call) = results.localCall(call)
    private val contracts = arrayOfNulls<SemanticType>(if (snapshot == null) tokens.size else 0)
    private val functionReturns = mutableMapOf<FunctionExpr, SemanticType>()
    private val nonNil = facts.nonNil
    private var budget = 300_000

    private fun issue(index: Int, message: String) {
        if (issues.size < 12) issues.add(ModernLua.Issue(tokens[index].start, message))
    }

    private val patternContracts = linkedMapOf<Int, SemanticType>()
    val patternTypes get() = patternContracts.mapValues { requireNotNull(it.value.canonical) }

    fun declaration(id: Int): SemanticType? {
        val token = tokens.getOrNull(id) ?: return null
        (snapshot?.patternContracts ?: patternContracts)[token.start]?.let { return it }
        // A conflicting LuaDoc entry removes the hint, even for an explicit annotation.
        val hint = hints.typeOf(id) ?: return null
        return explicit[token.start]?.takeIf { it.name == token.text }?.semanticType ?: SemanticType.of(hint)
    }

    private fun inferPattern(local: Local) {
        val source = local.values.single()
        val type = inferred(source) ?: return
        if (type is SemanticType.Nullable || type === SemanticType.Nil) {
            issue(source.start, "解构来源可能为 nil，请先判空或使用 ??")
            return
        }
        val sources = arrayOfNulls<SemanticType>(local.destructure.size)
        val paths = arrayOfNulls<List<String>>(sources.size)
        for ((i, read) in local.destructure.withIndex()) {
            val parent = read.parent
            val owner = if (parent == null) type else sources[parent] ?: continue
            val prefix = if (parent == null) emptyList() else paths[parent]
            if (prefix != null && prefix.size < MAX_RESULT_PATH)
                paths[i] = prefix + (if (read.key.first().isDigit()) "\u0000${read.key}" else read.key)
            val container = LuaContainer.of(owner)
            if (container != null) checkKey(container, if (read.key.first().isDigit()) integer else string, read.token)
            val field = container?.lookup ?: shapeField(owner, read.key)
                ?: paths[i]?.let { results.field(source, it) }?.let { SemanticType.of(it) } ?: continue
            val binding = read.binding
            if (binding == null) {
                if (field is SemanticType.Nullable || field === SemanticType.Nil) issue(read.token, "嵌套解构来源可能为 nil，请先判空")
                else sources[i] = field
            } else {
                val target = local.names[binding].start
                if (target !in mutable && field !== SemanticType.Unknown) patternContracts[tokens[target].start] = field
            }
        }
    }
    private fun word(node: Node) = tokens[node.start].text
    private fun step(n: Int = 1) {
        budget -= n
        kotlin.check(budget >= 0)
    }

    /** Already inferred bindings only, keyed by the original UTF-16 declaration offset. */
    fun stableTypes(): Map<Int, SemanticType> = buildMap {
        putAll(snapshot?.patternContracts ?: patternContracts)
        for ((id, type) in snapshot?.stable ?: stableValues) put(tokens[id].start, type)
    }

    fun suggestions(member: Member) = results.suggestions(member)

    private val listElements = mutableMapOf<Table, SemanticType?>()

    private fun listElement(list: Table): SemanticType? {
        var element: SemanticType? = null
        for (field in list.fields) {
            val value = field.value
            if (field.key != null || value !is Literal && value !is Name) return null
            if (value is Name && (owners[value.start] < 0 || owners[value.start] in mutable)) return null
            val type = inferred(value) ?: return null
            if (type === SemanticType.Nil || type is SemanticType.Nullable || element != null && type != element) return null
            element = type
        }
        return element
    }

    // Only direct iterator arguments may borrow a local list. Any other use
    // (including an alias, field write or escape) invalidates the whole proof.
    private fun inferIteration(loop: Loop, input: Expr, exposed: Set<Int>) {
        val callee = (loop.inputs.single() as Call).callee
        val indexed = word(callee) == "ipairs"
        val type = inferred(input)
        val container = LuaContainer.of(type)
        if (container != null) {
            if (type is SemanticType.Nullable) {
                issue(input.start, "迭代来源可能为 nil，请先判空")
                return
            }
            if (indexed && type !is SemanticType.ListType) return
            // ipairs stops on nil; pairs never enumerates a deleted field.
            bindIteration(loop, container.key, container.element.narrowed(true))
            return
        }
        if (!indexed) return
        val list = when (input) {
            is Table -> input
            is Name -> {
                val id = owners[input.start]
                if (id < 0 || id in exposed || id in mutable || id in facts.captured) return
                val local = tree.local(id) ?: return
                if (local.capture || local.destructure.isNotEmpty() || local.names.size != 1) return
                local.values.singleOrNull() as? Table ?: return
            }
            else -> return
        }
        if (list !in listElements) listElements[list] = listElement(list)
        bindIteration(loop, integer, listElements[list] ?: return)
    }

    private fun bindIteration(loop: Loop, key: SemanticType, element: SemanticType) {
        loop.variables.take(2).forEachIndexed { i, name ->
            if (name.start !in mutable && declaration(name.start) == null)
                stableValues[name.start] = if (i == 0) key else element
        }
    }

    fun argumentTypes(): Map<IntRange, String> = buildMap {
        var left = 256
        tree.visit { node ->
            if (node is Call && node.callee is Member && !node.prefixAwait) {
                for (arg in node.arguments) {
                    if (--left < 0) break
                    val type = inferred(arg) ?: continue
                    val argument = if (LuaContainer.of(type) == null) type.canonical ?: continue
                        else if (type is SemanticType.Nullable) "table?" else "table"
                    put(tokens[arg.start].start until tokens[arg.stop - 1].end, argument)
                }
            }
        }
    }

    fun analyze(bindingsOnly: Boolean = false): List<ModernLua.Issue> {
        check(snapshot == null)
        syntax.recordTypeAnalysis()
        if (explicit.isNotEmpty()) {
            val nullable = tokens.indices.filterTo(hashSetOf()) {
                owners[it] == it && it !in facts.captured && tokens[it].start in explicit &&
                    declaration(it) is SemanticType.Nullable
            }
            if (nullable.isNotEmpty()) NullableAssignments(syntax, nullable, assignments).scan()
        }
        for (name in hints.shapeConflicts.take(12))
            issue(syntax.shapeNames.getValue(name), "类型 $name 与 LuaDoc 声明冲突")
        for (id in hints.conflicts.take(12))
            issues.add(ModernLua.Issue(tokens[id].start, "类型标注与 LuaDoc 声明不一致"))
        // Parent-first order means nested function bodies always replace the outer contract.
        val functions = mutableMapOf<FunctionExpr, Int>()
        val iterations = mutableMapOf<Int, Pair<Loop, Expr>>()
        tree.visit { node ->
            when (node) {
                is Loop -> {
                    val last = node.variables.lastOrNull() ?: return@visit
                    val call = node.inputs.singleOrNull() as? Call ?: return@visit
                    val callee = call.callee as? Name ?: return@visit
                    val input = call.arguments.singleOrNull() ?: return@visit
                    val name = word(callee)
                    if (tokens.getOrNull(last.stop)?.text == "in" && !call.prefixAwait && (name == "ipairs" || name == "pairs") &&
                        facts.callTargets.isBuiltin(callee, name)) iterations[node.start] = node to input
                }
                is FunctionDecl -> if (node.local) functions[node.function] = node.target.start
                is Local -> if (node.destructure.isEmpty() && node.names.size == 1) {
                    val fn = node.values.singleOrNull() as? FunctionExpr
                    if (fn != null) functions[fn] = node.names.single().start
                }
                is FunctionExpr -> {
                    val id = functions[node]
                    val doc = id?.let(hints::returnType)?.let { SemanticType.of(it) }
                    val close = node.body.start - 1
                    // A result tuple or a returned callback can contain further ')' tokens.
                    // Skip defaults, which may themselves contain annotated functions.
                    val start = node.defaults.values.lastOrNull()?.stop ?: node.start
                    val marker = node.arrow ?: (close downTo start).firstOrNull { tokens[it].start in syntax.returnContracts }
                        ?: close
                    val type = syntax.returnContracts[tokens[marker].start]
                    if (type != null && doc != null && type != doc)
                        issue(marker, "返回类型与 LuaDoc 声明不一致")
                    val expected = type ?: doc
                    if (expected != null) functionReturns[node] = expected
                    step(node.body.stop - node.body.start)
                    contracts.fill(expected, node.body.start, node.body.stop)
                    if (expected != null && expected !== SemanticType.Nil && expected !is SemanticType.Nullable &&
                        (if (expected is SemanticType.Tuple) expected.slots.isNotEmpty() && fallsThrough(node.body)
                         else node.body.statements.all { it is Local || it is Assign || it is Invoke }))
                        issue(marker, "函数需要返回 ${expected.canonical}")
                }
                else -> Unit
            }
        }
        val exposed = mutableSetOf<Int>()
        if (iterations.isNotEmpty()) {
            val arguments = iterations.values.mapNotNullTo(hashSetOf()) { (loop, expr) ->
                if (word(loop.inputs.single()) == "ipairs") (expr as? Name)?.start else null
            }
            val lists = arguments.mapTo(hashSetOf()) { owners[it] }
            for (use in owners.indices) if (owners[use] in lists && owners[use] != use && use !in arguments)
                exposed.add(owners[use])
        }
        // Siblings in the AST index are not source ordered. An earlier pattern may
        // supply a later pattern's source, so visit each pattern at its first name.
        for (id in tokens.indices) {
            iterations[id]?.let { (loop, input) -> inferIteration(loop, input, exposed) }
            val local = tree.local(id) ?: continue
            if (local.names.first().start != id) continue
            if (local.destructure.isNotEmpty()) inferPattern(local)
            else if (!local.capture) local.names.forEachIndexed { i, target ->
                if (target.start !in mutable && declaration(target.start) == null) {
                    val value = local.values.getOrNull(i)
                    val type = if (value != null) inferred(value) else tailType(local.values, i)
                    if (type != null && type !== SemanticType.Unknown) stableValues[target.start] = type
                }
            }
        }
        if (bindingsOnly) return emptyList()
        tree.visit { node ->
            if (issues.size >= 12) return@visit
            when (node) {
                is Local -> if (node.destructure.isEmpty()) node.names.forEachIndexed { i, target ->
                    checkSlot(declaration(target.start), node.values, i, tokens[target.start].start in explicit)
                }
                is FunctionExpr -> for ((id, default) in node.defaults) checkValue(declaration(id), default)
                is Assign -> node.targets.forEachIndexed { i, target ->
                    val type = when (target) {
                        is Name -> declaration(owners[target.start])
                        is Member -> field(target)
                        is Index -> indexed(target)
                        else -> null
                    }
                    val rhs = node.values.getOrNull(i)
                    if (node.op == "=") checkSlot(type, node.values, i)
                    else if (type != null && rhs != null) {
                        val actual = LuaPrimitives.binary(node.op.dropLast(1), type.canonical, infer(rhs))
                        if (actual != null && type.narrowed(true).rejects(SemanticType.of(actual)))
                            issue(target.stop, "复合赋值结果为 $actual，与声明类型 ${type.canonical} 不一致")
                    }
                }
                is Call -> if (!node.prefixAwait) checkArguments(node)
                is Return -> {
                    if (word(node) == "then" || word(node) == "default") return@visit
                    val expected = contract(node.start)
                    if (expected is SemanticType.Tuple) {
                        checkReturn(node, expected.slots)
                        return@visit
                    }
                    if (expected != null && node.values.isEmpty() && expected !== SemanticType.Nil && expected !is SemanticType.Nullable)
                        issue(node.start, "函数需要返回 ${expected.canonical}")
                    checkValue(expected, node.values.firstOrNull())
                }
                is Member -> {
                    val receiver = inferred(node.base)
                    if (node !in syntax.guarded && receiver is SemanticType.Nullable)
                        issue(node.key.start, "接收者可能为 nil，请先判断或使用 ?. 读取字段")
                    LuaContainer.of(receiver)?.let { checkKey(it, string, node.key.start) }
                }
                is Index -> {
                    val receiver = inferred(node.base) ?: return@visit
                    val container = LuaContainer.of(receiver) ?: return@visit
                    if (receiver is SemanticType.Nullable) issue(node.key.start, "下标接收者可能为 nil，请先判空")
                    checkKey(container, inferred(node.key), node.key.start)
                }
                else -> Unit
            }
        }
        return issues.distinct().sortedBy { it.offset }
    }

    // Only diagnose a missing tuple on a structural path we can follow to the end.
    private fun fallsThrough(block: Block): Boolean = block.statements.all { stmt ->
        when (stmt) {
            is Local, is Assign, is Invoke, is FunctionDecl, is Defer -> true
            is If -> !stmt.exhaustive || stmt.branches.any { fallsThrough(it.body) }
            is Do -> fallsThrough(stmt.body)
            else -> false
        }
    }

    fun parameterContract(fn: FunctionExpr, parameter: Name): SemanticType? {
        val type = declaration(parameter.start) ?: return null
        return if (parameter.start in fn.defaults) type.optional() else type
    }

    fun callbackContract(callee: Expr): SemanticType.Callback? = when (callee) {
        is Group -> callbackContract(callee.value)
        // A guarded call can short-circuit to nil without invoking the callback.
        is Member -> if (callee.method || callee in syntax.guarded) null else field(callee)
        is Index -> indexed(callee)
        is Name, is Call -> inferred(callee)
        else -> null
    }?.narrowed(true) as? SemanticType.Callback

    private fun checkReturn(stmt: Return, slots: List<SemanticType>) {
        val values = stmt.values
        val tail = values.lastOrNull()
        val result = (tail as? Call)?.let(results::localCall)
        // Modern if/when expressions always produce one value, even for call arms.
        val open = result?.open ?: (tail is Literal && word(tail) == "...")
        val count = when {
            result != null -> values.lastIndex + result.slots.size
            open -> values.lastIndex
            else -> values.size
        }
        if (count > slots.size || !open && count < slots.size) {
            val at = values.getOrNull(slots.size)?.start ?: tail?.start ?: stmt.start
            issue(at, "函数需要返回 ${slots.size} 个值，实际返回 ${if (open) "至少 " else ""}$count 个")
        }
        for (i in 0 until minOf(slots.size, count))
            checkSlot(slots[i], values, i, context = "第 ${i + 1} 个返回值")
    }

    private fun checkArguments(call: Call) {
        val signature = callbackContract(call.callee)
        val fn = if (signature == null) facts.callTargets.resolve(call.callee) else null
        val size = signature?.parameters?.size ?: fn?.parameters?.size ?: return
        if (signature != null && inferred(call.callee) is SemanticType.Nullable)
            issue(call.start, "函数可能为 nil，请先判空")
        val values = call.arguments
        val last = values.lastOrNull() as? Call
        val count = if (last == null || values.lastIndex >= size) values.size else {
            val tail = results.localCall(last)
            values.lastIndex + if (tail.open) maxOf(1, tail.slots.size) else tail.slots.size
        }
        for (i in 0 until minOf(size, count)) {
            val label = "第 ${i + 1} 个参数"
            if (fn == null) checkSlot(signature?.parameters?.get(i), values, i, context = label)
            else {
                val parameter = fn.parameters[i]
                checkSlot(parameterContract(fn, parameter), values, i, context = "$label ${word(parameter)}")
            }
        }
    }

    private fun tailType(values: List<Expr>, i: Int): SemanticType? {
        val last = values.lastOrNull()
        // Keep module calls advisory until the project has linked their targets.
        if (last is Group && last.value is Call && !results.localCall(last.value).open) return SemanticType.Nil
        val tail = last as? Call ?: return null
        val result = results.localCall(tail)
        val slot = i - values.lastIndex
        if (!result.open && slot >= result.slots.size) return SemanticType.Nil
        return result.slots.getOrNull(slot)?.knownType()
    }

    private fun ModuleResults.Value.knownType() = semantic.takeUnless { it === SemanticType.Unknown }

    private fun checkSlot(expected: SemanticType?, values: List<Expr>, i: Int, shape: Boolean = true, context: String? = null) {
        if (expected == null) return
        if (i < values.size) checkValue(expected, values[i], shape, context)
        else checkType(expected, tailType(values, i) ?: return, values.last(), false, context)
    }

    private val integer = SemanticType.of("integer")
    private val string = SemanticType.of("string")
    private fun shapeField(owner: SemanticType, key: String): SemanticType? {
        val base = (owner.narrowed(true) as? SemanticType.Named)?.name ?: return null
        val spelling = hints.fields(base)?.get(key) ?: return null
        return syntax.fieldContracts[base]?.get(key) ?: SemanticType.of(spelling)
    }

    private fun indexed(index: Index): SemanticType? {
        val type = inferred(index.base) ?: return null
        LuaContainer.of(type)?.let { return it.lookup }
        val key = facts.tables.indexName(index) ?: return null
        return shapeField(type, key)
    }

    private fun field(member: Member): SemanticType? {
        val type = inferred(member.base) ?: return null
        LuaContainer.of(type)?.let { return it.lookup }
        val memberType = shapeField(type, word(member.key)) ?: return null
        return if (member in syntax.guarded && type is SemanticType.Nullable) memberType.optional() else memberType
    }

    fun returnContract(fn: FunctionExpr) = (snapshot?.functionReturns ?: functionReturns)[fn]
    fun shape(type: String): Map<String, String>? =
        if (type.endsWith('?') || type in hints.shapeConflicts) null else hints.fields(type)
    private fun contract(at: Int) = if (snapshot == null) contracts.getOrNull(at) else snapshot.returns.getOrNull(at)
    fun expectedReturn(stmt: Return) = contract(stmt.start)

    // A direct return of an unchanged parameter forwards that particular
    // argument. Never cache a caller's type on the shared function summary.
    private fun forwarded(call: Call): SemanticType? {
        if (call.prefixAwait) return null
        val fn = facts.callTargets.resolve(call.callee) ?: return null
        if (fn.async || fn.parameters.size > 64 || returnContract(fn) != null) return null
        val ret = fn.body.statements.singleOrNull() as? Return ?: return null
        val name = ret.values.firstOrNull() as? Name ?: return null
        val id = owners[name.start]
        if (id < 0 || id in mutable || id in fn.defaults || declaration(id) != null) return null
        val i = fn.parameters.indexOfFirst { it.start == id }
        return call.arguments.getOrNull(i)?.let(::inferred)
    }

    fun infer(expr: Expr) = inferred(expr)?.canonical

    fun inferred(expr: Expr): SemanticType? {
        step()
        val raw = when (expr) {
            is Group -> return inferred(expr.value)
            is Name -> {
                val id = owners[expr.start]
                val type = declaration(id) ?: (snapshot?.stable ?: stableValues)[id]
                return type?.narrowed(nonNil[expr.start])
            }
            is Member -> field(expr)?.let { return it } ?: results.field(expr)
            is Index -> indexed(expr)?.let { return it } ?: results.field(expr)
            is Call -> return results.localCall(expr).scalar()?.knownType() ?: forwarded(expr)
            is Conditional -> return LuaPrimitives.join(expr.yes.singleOrNull()?.let(::inferred), expr.no.singleOrNull()?.let(::inferred))
            is Selection -> {
                if (word(expr) != "when") return null
                var common: SemanticType? = null
                for (arm in expr.cases) {
                    val ret = arm.body.statements.singleOrNull() as? Return ?: return null
                    val type = ret.values.singleOrNull()?.let(::inferred) ?: return null
                    common = if (common == null) type else LuaPrimitives.join(common, type) ?: return null
                }
                return common
            }
            is Interpolated -> "string"
            is Table -> "table"
            is FunctionExpr -> "function"
            is Literal -> when {
                tokens[expr.start].kind == "number" -> LuaPrimitives.literal(word(expr))
                tokens[expr.start].kind == "string" -> "string"
                word(expr) == "nil" -> "nil"
                word(expr) in setOf("true", "false") -> "boolean"
                else -> null
            }
            is Unary -> if (expr.op == "#" && expr.operand is Table) "integer"
                else LuaPrimitives.unary(expr.op, infer(expr.operand))
            is Binary -> if (expr.op == "??") {
                val left = inferred(expr.left) ?: return null
                return when {
                    left === SemanticType.Nil -> inferred(expr.right)
                    left !is SemanticType.Nullable -> left
                    left.value == inferred(expr.right) -> left.value
                    else -> null
                }
            } else LuaPrimitives.binary(expr.op, infer(expr.left), infer(expr.right))
        }
        return raw?.let { SemanticType.of(it) }
    }

    private fun checkValue(expected: SemanticType?, expr: Expr?, checkShape: Boolean = true, context: String? = null) {
        if (expected == null || expr == null) return
        // Conditional values are single-valued and only one arm runs.
        if (expr is Conditional) {
            checkValue(expected, expr.yes.singleOrNull(), checkShape, context)
            checkValue(expected, expr.no.singleOrNull(), checkShape, context)
            return
        }
        if (expr is Selection && word(expr) == "when") {
            for (arm in expr.cases) {
                val result = arm.body.statements.single() as Return
                checkValue(expected, result.values.single(), checkShape, context)
            }
            return
        }
        (expected.narrowed(true) as? SemanticType.Callback)?.let { signature ->
            facts.callTargets.resolve(expr)?.let { fn ->
                checkCallback(signature, fn, expr, context ?: "回调")
                return
            }
        }
        checkType(expected, inferred(expr) ?: return, expr, checkShape, context)
    }

    private fun checkCallback(signature: SemanticType.Callback, fn: FunctionExpr, expr: Expr, label: String) {
        if (fn.async) {
            issue(expr.start, "$label 需要同步函数")
            return
        }
        // Lua ignores extra arguments. Only explicit non-null parameters can prove
        // that an omitted argument would break this callback's contract.
        for ((i, parameter) in fn.parameters.withIndex()) {
            val type = parameterContract(fn, parameter) ?: continue
            val supplied = signature.parameters.getOrNull(i) ?: SemanticType.Nil
            checkType(type, supplied, expr, false, "$label 的第 ${i + 1} 个形参")
        }
        val actual = results.functionResults(fn)
        if (actual.slots.size > signature.returns.size || !actual.open && actual.slots.size < signature.returns.size) {
            issue(expr.start, "$label 需要返回 ${signature.returns.size} 个值，实际返回 ${actual.slots.size} 个")
            return
        }
        for ((i, slot) in actual.slots.withIndex())
            checkType(signature.returns[i], slot?.knownType() ?: continue, expr, false, "$label 的第 ${i + 1} 个返回值")
    }

    private fun checkKey(container: LuaContainer, actual: SemanticType?, at: Int) {
        if (actual != null && incompatible(container.key, actual))
            issue(at, "下标需要 ${container.key.canonical}，实际为 ${actual.canonical}")
    }

    private fun incompatible(target: SemanticType, value: SemanticType): Boolean {
        if (target.rejects(value)) return true
        val base = (target.narrowed(true) as? SemanticType.Named)?.name ?: return false
        val given = (value.narrowed(true) as? SemanticType.Named)?.name ?: return false
        return hints.fields(base) != null && LuaPrimitives.isBuiltin(given) && given != "table"
    }

    private fun checkContainer(container: LuaContainer, table: Table) {
        step(table.fields.size)
        val lookup = container.lookup
        for (field in table.fields) {
            if (issues.size >= 12) return
            val key = field.key
            val tail = if (key == null && field === table.fields.last()) field.value as? Call else null
            val slots = tail?.let(results::localCall)
            if (slots?.empty == true) continue
            val actual = when {
                key == null -> integer
                !field.computed -> string
                else -> inferred(key)
            }
            checkKey(container, actual, key?.start ?: field.start)
            checkValue(lookup, field.value, context = "容器元素")
            // Only a final bare call expands into additional sequence entries.
            if (slots != null) for (i in 1 until slots.slots.size) {
                step()
                val type = slots.slots[i]?.knownType() ?: continue
                checkType(lookup, type, field.value, false, "容器元素（第 ${i + 1} 个返回值）")
            }
        }
    }

    private fun checkType(target: SemanticType, value: SemanticType, expr: Expr, checkShape: Boolean, context: String?) {
        if (incompatible(target, value)) {
            val expected = target.canonical
            val actual = value.canonical
            issue(expr.start, if (context == null) "声明类型为 $expected，实际值为 $actual"
                else "$context 需要 $expected，实际为 $actual")
            return
        }
        if (!checkShape) return
        if (expr is Group) {
            checkValue(target, expr.value, context = context)
            return
        }
        if (expr !is Table) return
        LuaContainer.of(target)?.let { checkContainer(it, expr); return }
        val base = (target.narrowed(true) as? SemanticType.Named)?.name ?: return
        val fields = hints.fields(base) ?: return
        if (expr.fields.any { it.computed || it.key !is Name }) return
        val entries = expr.fields.associateBy { word(it) }
        if (entries.size != expr.fields.size) return
        step(fields.size)
        for ((key, type) in fields) {
            val field = entries[key]
            if (field != null) checkValue(shapeField(target, key), field.value, context = context?.let { "$it.$key" })
            else if (!type.endsWith('?') && type != "nil")
                issue(expr.start, (context?.let { "$it " } ?: "") + "$base 缺少字段 $key")
        }
    }
}
