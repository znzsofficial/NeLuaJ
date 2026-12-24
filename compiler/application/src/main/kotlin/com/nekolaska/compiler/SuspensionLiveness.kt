package com.nekolaska.compiler

import com.nekolaska.language.LuaLexer

/** Declaration offsets needed after a direct await. Cells must retain identity, not a copy
 * of their value. Pending expression results are not locals and need separate lowering. */
data class SuspensionLive(
    val offset: Int,
    val locals: List<Int>,
    val cells: List<Int>,
    val temporaryCount: Int,
    val functionOffset: Int
) {
    val pendingValues get() = temporaryCount != 0
}

/** One frame per dynamic invocation. State 0 enters normally. At each resume state,
 * slots contain live locals, shared cell references, then the pending operand stack
 * in evaluation order. The resumed result tuple is separate to preserve trailing nil.
 * Storage is reused between states; a future emitter must clear the unused tail. */
data class FramePlan(val functionOffset: Int, val states: List<ResumeState>) {
    val capacity = states.maxOf { it.width }
}

data class ResumeState(val id: Int, val live: SuspensionLive, val results: Results, val mode: AwaitKind) {
    val cellStart = live.locals.size
    val temporaryStart = cellStart + live.cells.size
    val width = temporaryStart + live.temporaryCount
}

/** Backwards may-liveness per function. No path feasibility or escape analysis. The caller
 * of a potentially yielding indirect call still needs a stack; this is not a frame layout. */
internal class SuspensionLiveness(private val captured: Set<Int>) {
    private var functionOffset = -1 // chunk
    // Iterator state and registered cleanup closures live outside named locals.
    private var hiddenSlots = 0
    private var exceptional: Set<Int> = emptySet()
    private data class Edges(val stop: Set<Int>, val again: Set<Int>)
    private fun nested(offset: Int, body: List<Statement>) {
        val parent = functionOffset
        val slots = hiddenSlots
        val outerHandler = exceptional
        exceptional = emptySet()
        hiddenSlots = 0
        functionOffset = offset
        block(body, hashSetOf(), true)
        functionOffset = parent
        hiddenSlots = slots
        exceptional = outerHandler
    }
    private val sites = hashMapOf<Value.Await, SuspensionLive>()
    // The token limit alone doesn't bound the product of site count and live-set size.
    private var remainingEntries = 131072

    fun analyze(body: List<Statement>, order: List<Value.Await>): List<SuspensionLive> {
        block(body, hashSetOf(), true)
        return order.map { sites.getValue(it) }
    }

    // A write kills an ordinary value, but still needs the address of a shared cell.
    private fun store(symbol: Int, live: MutableSet<Int>) {
        if (symbol in captured) live.add(symbol) else live.remove(symbol)
    }

    private fun block(body: List<Statement>, live: MutableSet<Int>, record: Boolean, edges: Edges? = null) {
        // Reverse traversal starts with every defer in this lexical scope active.
        hiddenSlots += body.count { it is Statement.Deferred }
        for (stmt in body.asReversed()) when (stmt) {
            is Statement.Deferred -> {
                hiddenSlots--
                value(stmt.cleanup, live, record)
            }
            is Statement.Protect -> {
                if (stmt.cleanup != null) hiddenSlots++
                val outer = exceptional
                // A failed await can enter catch before the next assignment commits,
                // even on a return path with no ordinary continuation.
                if (stmt.handler != null) {
                    val handler = live.toMutableSet()
                    block(stmt.handler, handler, record, edges)
                    stmt.error?.let { handler.remove(it) }
                    handler.addAll(outer)
                    exceptional = handler
                }
                block(stmt.body, live, record, edges)
                live.addAll(exceptional)
                exceptional = outer
                if (stmt.cleanup != null) {
                    hiddenSlots--
                    value(stmt.cleanup, live, record)
                }
            }
            is Statement.Scope -> block(stmt.body, live, record, edges)
            is Statement.Jump -> {
                val destinations = checkNotNull(edges)
                live.clear()
                live.addAll(if (stmt.continuing) destinations.again else destinations.stop)
            }
            is Statement.Destructure -> {
                stmt.symbols.forEach { live.remove(it) }
                value(stmt.source, live, record)
            }
            is Statement.Declare -> {
                stmt.symbols.forEach { live.remove(it) }
                values(stmt.initializers, live, record)
            }
            is Statement.LocalFunction -> {
                if (record) nested(stmt.symbol, stmt.body)
                live.addAll(stmt.captures)
                live.remove(stmt.symbol)
            }
            is Statement.Store -> {
                store(stmt.symbol, live)
                value(stmt.value, live, record)
            }
            is Statement.Compound -> when (val target = stmt.target) {
                is Destination.MemberSlot -> {
                    value(stmt.rhs, live, record, 2)
                    value(target.receiver, live, record)
                }
                is Destination.IndexSlot -> {
                    value(stmt.rhs, live, record, 3)
                    value(target.key, live, record, 1)
                    value(target.receiver, live, record)
                }
                is Destination.Slot -> error("Local updates use Store")
            }
            is Statement.AssignList -> {
                // Resolve receiver/key pairs before any RHS. The setters run after all RHSs.
                var pending = 0
                for (target in stmt.targets) {
                    when (target) {
                        is Destination.Slot -> store(target.symbol, live)
                        is Destination.MemberSlot -> pending++
                        is Destination.IndexSlot -> pending += 2
                    }
                }
                values(stmt.values, live, record, pending)
                for (target in stmt.targets.asReversed()) when (target) {
                    is Destination.Slot -> Unit
                    is Destination.MemberSlot -> value(target.receiver, live, record, --pending)
                    is Destination.IndexSlot -> {
                        value(target.key, live, record, --pending)
                        value(target.receiver, live, record, --pending)
                    }
                }
            }
            is Statement.Exit -> {
                live.clear()
                values(stmt.values, live, record)
            }
            is Statement.Effect -> value(stmt.call, live, record)
            is Statement.Choose -> {
                val after = live.toSet()
                for (arm in stmt.arms.asReversed()) {
                    val taken = after.toMutableSet()
                    block(arm.body, taken, record, edges)
                    if (arm.test == null) live.clear()
                    live.addAll(taken)
                    arm.test?.let { value(it, live, record) }
                }
            }
            is Statement.While -> {
                val head = live.toMutableSet()
                value(stmt.test, head, false)
                val taken = head.toMutableSet()
                block(stmt.body, taken, false, Edges(live, head))
                head.addAll(taken)
                if (record) {
                    val replay = head.toMutableSet()
                    block(stmt.body, replay, true, Edges(live, head))
                    live.addAll(replay)
                    value(stmt.test, live, true)
                } else live.addAll(head)
            }
            is Statement.Repeat -> {
                // A continue reaches the condition with body locals still visible.
                val tail = live.toMutableSet()
                value(stmt.test, tail, false)
                val entry = tail.toMutableSet()
                block(stmt.body, entry, false, Edges(live, tail))
                if (record) {
                    tail.clear()
                    tail.addAll(live)
                    tail.addAll(entry)
                    val deferred = stmt.body.count { it is Statement.Deferred }
                    hiddenSlots += deferred
                    value(stmt.test, tail, true)
                    hiddenSlots -= deferred
                    block(stmt.body, tail.toMutableSet(), true, Edges(live, tail))
                }
                live.clear()
                live.addAll(entry)
            }
            is Statement.For -> {
                // Header runs once. The next iteration binds fresh locals.
                // Preserve hidden index/limit/step or iterator/state/control/close.
                val head = live.toMutableSet()
                val taken = head.toMutableSet()
                block(stmt.body, taken, false, Edges(live, head))
                head.addAll(taken)
                stmt.symbols.forEach { head.remove(it) }
                if (record) {
                    val slots = if (stmt.numeric) 3 else 4
                    hiddenSlots += slots
                    block(stmt.body, head.toMutableSet(), true, Edges(live, head))
                    hiddenSlots -= slots
                }
                live.addAll(head)
                values(stmt.inputs, live, record)
            }
        }
    }

    // Only the last expression can return an open tuple. Earlier siblings each
    // occupy exactly one temporary while the current expression is evaluated.
    private fun values(list: List<Value>, live: MutableSet<Int>, record: Boolean, pending: Int = 0) {
        for (i in list.indices.reversed()) value(list[i], live, record, pending + i)
    }

    private fun value(expr: Value, live: MutableSet<Int>, record: Boolean, pending: Int = 0) {
        when (expr) {
            is Value.Read -> live.add(expr.symbol)
            is Value.Varargs -> live.add(expr.symbol)
            is Value.Constant, is Value.Host, is Value.Environment, is Value.Module -> Unit
            is Value.Await -> {
                if (record) {
                    val resumed = if (exceptional.isEmpty()) live else live + exceptional
                    remainingEntries -= resumed.size + 1
                    if (remainingEntries < 0) throw LuaLexer.LimitExceeded("Suspension report too large")
                    val (cells, locals) = resumed.sorted().partition { it in captured }
                    sites[expr] = SuspensionLive(expr.span.start, locals, cells, pending + hiddenSlots, functionOffset)
                }
                // Arguments are consumed before suspension; only later reads survive it.
                values(expr.arguments, live, record, pending)
            }
            is Value.Apply -> {
                values(expr.arguments, live, record, pending + 1) // callee
                value(expr.callee, live, record, pending)
            }
            is Value.Method -> {
                values(expr.arguments, live, record, pending + 2) // method and self
                value(expr.receiver, live, record, pending)
            }
            is Value.SafeCall -> {
                values(expr.arguments, live, record, pending + 1)
                value(expr.receiver, live, record, pending)
            }
            is Value.SafeRead -> value(expr.receiver, live, record, pending)
            is Value.Coalesce -> {
                value(expr.right, live, record, pending)
                value(expr.left, live, record, pending)
            }
            is Value.MemberRead -> value(expr.receiver, live, record, pending)
            is Value.IndexRead -> {
                value(expr.key, live, record, pending + 1)
                value(expr.receiver, live, record, pending)
            }
            is Value.Interpolate -> for (hole in expr.holes.asReversed())
                value(hole, live, record, pending + 2) // text accumulator and conversion function
            is Value.Branch -> {
                val other = live.toMutableSet()
                value(expr.no, other, record, pending)
                value(expr.yes, live, record, pending)
                live.addAll(other)
                value(expr.test, live, record, pending)
            }
            is Value.Match -> {
                val after = live.toSet()
                for (arm in expr.arms.asReversed()) {
                    val taken = after.toMutableSet()
                    value(arm.result, taken, record, pending)
                    live.addAll(taken)
                    for (label in arm.labels.asReversed()) value(label, live, record, pending + 1)
                }
                value(expr.selector, live, record, pending)
            }
            is Value.Length -> value(expr.operand, live, record, pending)
            is Value.TableValue -> for (entry in expr.entries.asReversed()) {
                // The new table, plus a computed key when present, survive evaluation of the value.
                value(entry.value, live, record, pending + if (entry.key == null) 1 else 2)
                entry.key?.let { value(it, live, record, pending + 1) }
            }
            is Value.Lambda -> {
                if (record) nested(expr.span.start, expr.body)
                live.addAll(expr.captures)
            }
            is Value.Not -> value(expr.operand, live, record, pending)
            is Value.Negate -> value(expr.operand, live, record, pending)
            is Value.BitNot -> value(expr.operand, live, record, pending)
            is Value.Binary -> {
                val shortCircuit = expr.operation == "and" || expr.operation == "or"
                value(expr.right, live, record, if (shortCircuit) pending else pending + 1)
                value(expr.left, live, record, pending)
            }
        }
    }
}
