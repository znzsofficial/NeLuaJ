package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*

/** Checks explicit contracts only. Unknown values and open tuples stay unknown.
 * The projection is used to read doc comments, never for expression semantics. */
internal class ModernTypes(result: ModernLua.Result, private val syntax: ModernLua.Parsed) {
    private val tokens = syntax.tokens
    private val facts = syntax.facts
    private val tree = facts.index
    private val projected = LuaLexer.tokenize(result.editorText)
    private val hints = LuaTypeHints(result.editorText, projected, result.annotations, result.shapes)
    private val docId = projected.indices.associateBy { projected[it].start }
    private val explicit = result.annotations.mapTo(hashSetOf()) { it.offset }
    private val issues = mutableListOf<ModernLua.Issue>()
    private val owners = facts.owners
    private val mutable = facts.mutable
    private val returns = mutableMapOf<Int, String>()
    private val taskResults = mutableMapOf<Int, String>()
    private val contracts = arrayOfNulls<String>(tokens.size)
    private val nonNil = facts.nonNil
    private var budget = 300_000

    private fun issue(index: Int, message: String) {
        if (issues.size < 12) issues.add(ModernLua.Issue(tokens[index].start, message))
    }

    private fun doc(index: Int) = tokens.getOrNull(index)?.let { docId[it.start] }
    val patternTypes = linkedMapOf<Int, String>()
    fun declared(id: Int) = tokens.getOrNull(id)?.let { token ->
        patternTypes[token.start] ?: doc(id)?.let(hints::typeOf)?.let(LuaPrimitives::canonical)
    }

    private fun inferPattern(local: Local) {
        val source = local.values.single()
        val type = infer(source) ?: return
        if (type.endsWith('?') || type == "nil") {
            issue(source.start, "解构来源可能为 nil，请先判空或使用 ??")
            return
        }
        val sources = arrayOfNulls<String>(local.destructure.size)
        for ((i, read) in local.destructure.withIndex()) {
            val parent = read.parent
            val owner = if (parent == null) type else sources[parent] ?: continue
            val field = hints.fields(owner)?.get(read.key)?.let(LuaPrimitives::canonical) ?: continue
            val binding = read.binding
            if (binding == null) {
                if (field.endsWith('?') || field == "nil") issue(read.token, "嵌套解构来源可能为 nil，请先判空")
                else sources[i] = field
            } else {
                val target = local.names[binding].start
                if (target !in mutable) patternTypes[tokens[target].start] = field
            }
        }
    }
    private fun word(node: Node) = tokens[node.start].text
    private fun name(expr: Expr) = (expr as? Name)?.let { owners[it.start] }
    private fun step(n: Int = 1) {
        budget -= n
        check(budget >= 0)
    }

    fun check(): List<ModernLua.Issue> {
        for (name in hints.shapeConflicts.take(12))
            issue(syntax.shapeNames.getValue(name), "类型 $name 与 LuaDoc 声明冲突")
        for (id in hints.conflicts.take(12))
            issues.add(ModernLua.Issue(projected[id].start, "类型标注与 LuaDoc 声明不一致"))
        // Parent-first order means nested function bodies always replace the outer contract.
        val functions = mutableMapOf<FunctionExpr, Int>()
        tree.visit { node ->
            when (node) {
                is FunctionDecl -> if (node.local) functions[node.function] = node.target.start
                is Local -> if (node.destructure.isEmpty() && node.names.size == 1) {
                    val fn = node.values.singleOrNull() as? FunctionExpr
                    if (fn != null) functions[fn] = node.names.single().start
                }
                is FunctionExpr -> {
                    for ((id, default) in node.defaults) checkValue(declared(id), default)
                    val id = functions[node]
                    val doc = id?.let(::doc)?.let(hints::returnType)?.let(LuaPrimitives::canonical)
                    val close = node.body.start - 1
                    val marker = node.arrow ?: if (tokens[close].text == ")") close else
                        (close downTo node.start).firstOrNull { tokens[it].text == ")" } ?: return@visit
                    val type = syntax.returnTypes[tokens[marker].start]?.let(LuaPrimitives::canonical)
                    if (type != null && doc != null && type != doc)
                        issue(marker, "返回类型与 LuaDoc 声明不一致")
                    val expected = type ?: doc
                    if (expected != null && id != null && id !in mutable) {
                        val target = if (node.async) taskResults else returns
                        target[id] = expected
                    }
                    step(node.body.stop - node.body.start)
                    contracts.fill(expected, node.body.start, node.body.stop)
                    if (expected != null && expected != "nil" && !expected.endsWith('?') &&
                        !exits(node.body) && node.body.statements.all { it is Local || it is Assign || it is Invoke })
                        issue(marker, "函数需要返回 $expected")
                }
                else -> Unit
            }
        }
        // Siblings in the AST index are not source ordered. An earlier pattern may
        // supply a later pattern's source, so visit each pattern at its first name.
        for (id in tokens.indices) {
            val local = tree.local(id) ?: continue
            if (local.destructure.isNotEmpty() && local.names.first().start == id) inferPattern(local)
        }
        tree.visit { node ->
            if (issues.size >= 12) return@visit
            when (node) {
                is Local -> if (node.destructure.isEmpty()) node.names.forEachIndexed { i, target ->
                    checkValue(declared(target.start), node.values.getOrNull(i), tokens[target.start].start in explicit)
                }
                is Assign -> node.targets.forEachIndexed { i, target ->
                    val type = when (target) {
                        is Name -> declared(owners[target.start])
                        is Member -> field(target)
                        else -> null
                    }
                    val rhs = node.values.getOrNull(i)
                    if (node.op == "=") checkValue(type, rhs)
                    else if (type != null && rhs != null) {
                        val actual = LuaPrimitives.binary(node.op.dropLast(1), type, infer(rhs))
                        if (actual != null && LuaPrimitives.incompatible(type.removeSuffix("?"), actual))
                            issue(target.stop, "复合赋值结果为 $actual，与声明类型 $type 不一致")
                    }
                }
                is Return -> {
                    if (word(node) == "then" || word(node) == "default") return@visit
                    val expected = contracts[node.start]
                    if (expected != null && node.values.isEmpty() && expected != "nil" && !expected.endsWith('?'))
                        issue(node.start, "函数需要返回 $expected")
                    checkValue(expected, node.values.firstOrNull())
                }
                is Member -> if (node !in syntax.guarded && infer(node.base)?.endsWith('?') == true)
                    issue(node.key.start, "接收者可能为 nil，请先判断或使用 ?. 读取字段")
                else -> Unit
            }
        }
        return issues.distinct().sortedBy { it.offset }
    }

    private fun exits(block: Block) = block.statements.lastOrNull() is Return

    private fun field(member: Member): String? {
        val type = infer(member.base) ?: return null
        val memberType = hints.fields(type.removeSuffix("?"))?.get(word(member.key))?.let(LuaPrimitives::canonical) ?: return null
        return if (member in syntax.guarded && type.endsWith('?')) memberType.removeSuffix("?") + "?" else memberType
    }

    fun returnType(fn: FunctionExpr) = if (fn.body.start < fn.body.stop) contracts[fn.body.start] else null
    fun expectedReturn(stmt: Return) = contracts.getOrNull(stmt.start)

    fun infer(expr: Expr): String? {
        step()
        return when (expr) {
            is Group -> infer(expr.value)
            is Name -> declared(owners[expr.start])?.let { if (nonNil[expr.start]) it.removeSuffix("?") else it }
            is Member -> field(expr)
            is Call -> if (expr.prefixAwait) {
                val task = expr.arguments.single() as? Call
                task?.let { name(it.callee) }?.let(taskResults::get)
            } else name(expr.callee)?.let(returns::get)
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
            is Unary -> LuaPrimitives.unary(expr.op, infer(expr.operand))
            is Binary -> if (expr.op == "??") {
                val left = infer(expr.left) ?: return null
                when {
                    left == "nil" -> infer(expr.right)
                    !left.endsWith('?') -> left
                    left.removeSuffix("?") == infer(expr.right) -> left.removeSuffix("?")
                    else -> null
                }
            } else LuaPrimitives.binary(expr.op, infer(expr.left), infer(expr.right))
            else -> null
        }
    }

    private fun checkValue(expected: String?, expr: Expr?, checkShape: Boolean = true) {
        if (expected == null || expr == null) return
        // Conditional values are single-valued and only one arm runs.
        if (expr is Conditional) {
            checkValue(expected, expr.yes.singleOrNull(), checkShape)
            checkValue(expected, expr.no.singleOrNull(), checkShape)
            return
        }
        if (expr is Selection && word(expr) == "when") {
            for (arm in expr.cases) {
                val result = arm.body.statements.single() as Return
                checkValue(expected, result.values.single(), checkShape)
            }
            return
        }
        val actual = infer(expr) ?: return
        val base = expected.removeSuffix("?")
        val given = actual.removeSuffix("?")
        if (actual == "nil" && expected.endsWith('?')) return
        if (actual == "nil" || actual.endsWith('?') && !expected.endsWith('?') ||
            LuaPrimitives.incompatible(base, given) ||
            hints.fields(base) != null && LuaPrimitives.isBuiltin(given) && given != "table") {
            issue(expr.start, "声明类型为 $expected，实际值为 $actual")
            return
        }
        if (!checkShape || expr !is Table) return
        val fields = hints.fields(base) ?: return
        if (expr.fields.any { it.computed || it.key !is Name }) return
        val entries = expr.fields.associateBy { word(it) }
        if (entries.size != expr.fields.size) return
        step(fields.size)
        for ((key, type) in fields) {
            val field = entries[key]
            if (field != null) checkValue(LuaPrimitives.canonical(type), field.value)
            else if (!type.endsWith('?') && type != "nil") issue(expr.start, "$base 缺少字段 $key")
        }
    }
}
