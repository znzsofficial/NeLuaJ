package com.nekolaska.compiler

/** Derived from the bound tree alone, including closures nested in arguments and initializers.
 * Linking validates static imports without running them. Only the VM renderer uses edits. */
internal class ProgramMetadata(body: List<Statement>) {
    val edits = mutableListOf<Expansion>()
    val jumps = mutableListOf<LoopEdit>()
    val imports = linkedSetOf<String>()
    // Static sites across all bodies, not a prediction of dynamic execution order.
    val suspensions = mutableListOf<Value.Await>()
    private val captured = hashSetOf<Int>()
    fun isCaptured(symbol: Int) = symbol in captured

    init { block(body) }

    val liveAcross = if (suspensions.isEmpty()) emptyList()
                     else SuspensionLiveness(captured).analyze(body, suspensions)

    val frames by lazy {
        liveAcross.indices.groupBy { liveAcross[it].functionOffset }.map { (owner, indices) ->
            FramePlan(owner, indices.mapIndexed { state, i ->
                ResumeState(state + 1, liveAcross[i], suspensions[i].results, suspensions[i].mode)
            })
        }
    }

    private fun block(body: List<Statement>) {
        for (stmt in body) when (stmt) {
            is Statement.Scope -> block(stmt.body)
            is Statement.Deferred -> visit(stmt.cleanup)
            is Statement.Protect -> {
                block(stmt.body)
                stmt.handler?.let(::block)
                stmt.cleanup?.let(::visit)
            }
            is Statement.LocalFunction -> { captured.addAll(stmt.captures); block(stmt.body) }
            is Statement.Choose -> stmt.arms.forEach { it.test?.let(::visit); block(it.body) }
            is Statement.While -> { stmt.edit?.let(jumps::add); visit(stmt.test); block(stmt.body) }
            is Statement.Repeat -> { stmt.edit?.let(jumps::add); block(stmt.body); visit(stmt.test) }
            is Statement.For -> { stmt.edit?.let(jumps::add); stmt.inputs.forEach(::visit); block(stmt.body) }
            is Statement.Jump -> Unit
            is Statement.Store -> { stmt.expansion?.let(edits::add); visit(stmt.value) }
            is Statement.Destructure -> visit(stmt.source)
            is Statement.Declare -> stmt.initializers.forEach(::visit)
            is Statement.Exit -> stmt.values.forEach(::visit)
            is Statement.Effect -> visit(stmt.call)
            is Statement.Compound -> {
                edits.add(stmt.expansion)
                when (val target = stmt.target) {
                    is Destination.MemberSlot -> visit(target.receiver)
                    is Destination.IndexSlot -> { visit(target.receiver); visit(target.key) }
                    is Destination.Slot -> error("Local updates use Store")
                }
                visit(stmt.rhs)
            }
            is Statement.AssignList -> {
                for (target in stmt.targets) when (target) {
                    is Destination.MemberSlot -> visit(target.receiver)
                    is Destination.IndexSlot -> { visit(target.receiver); visit(target.key) }
                    is Destination.Slot -> Unit
                }
                stmt.values.forEach(::visit)
            }
        }
    }

    private fun visit(expr: Value) {
        when (expr) {
            is Value.Lambda -> { captured.addAll(expr.captures); block(expr.body) }
            is Value.Module -> imports.add(expr.name)
            is Value.Await -> { expr.arguments.forEach(::visit); suspensions.add(expr) }
            is Value.Method -> { visit(expr.receiver); expr.arguments.forEach(::visit) }
            is Value.IndexRead -> { visit(expr.receiver); visit(expr.key) }
            is Value.SafeCall -> { visit(expr.receiver); expr.arguments.forEach(::visit) }
            is Value.SafeRead -> visit(expr.receiver)
            is Value.Coalesce -> { visit(expr.left); visit(expr.right) }
            is Value.MemberRead -> visit(expr.receiver)
            is Value.TableValue -> expr.entries.forEach { it.key?.let(::visit); visit(it.value) }
            is Value.Interpolate -> expr.holes.forEach(::visit)
            is Value.Branch -> { visit(expr.test); visit(expr.yes); visit(expr.no) }
            is Value.Match -> {
                visit(expr.selector)
                expr.arms.forEach { arm -> arm.labels.forEach(::visit); visit(arm.result) }
            }
            is Value.Length -> visit(expr.operand)
            is Value.Not -> visit(expr.operand)
            is Value.Negate -> visit(expr.operand)
            is Value.Binary -> { visit(expr.left); visit(expr.right) }
            is Value.Apply -> { visit(expr.callee); expr.arguments.forEach(::visit) }
            is Value.Read, is Value.Constant, is Value.Host -> Unit
        }
    }
}
