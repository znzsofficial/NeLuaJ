package com.nekolaska.compiler

import com.nekolaska.editor.LuaLocalLowering.Dialect
import java.util.Collections

/**
 * Stackless prototype for trusted, scalar APPLICATION chunks. A turn runs synchronously
 * on its caller. Between turns the task owns no thread, VM, executor or live Java stack.
 * The host owns registration and cleanup of the operation named in Waiting. Each reply
 * must present the exact request object, even when a loop reuses the same resume state.
 */
class LightTask private constructor(private val code: Code, private val maxSteps: Int) {
    sealed interface Event
    class Waiting internal constructor(
        val operation: String, val arguments: List<Any?>, val offset: Int,
        val state: Int, val savedSlots: Int
    ) : Event
    class Done internal constructor(val values: List<Any?>) : Event
    data class Location(val file: String, val line: Int, val offset: Int)
    class Failed internal constructor(
        val message: String, val offset: Int, val trace: List<Location>, val cause: Throwable?
    ) : Event {
        internal constructor(message: String, offset: Int) : this(message, offset, emptyList(), null)

        fun asException(): IllegalStateException {
            val first = trace.firstOrNull() ?: return IllegalStateException("$message at offset $offset", cause)
            // Use the same leading location as VM diagnostics so IDE navigation targets the failure.
            val detail = buildString {
                append("${first.file}:${first.line}: $message")
                for (frame in trace.drop(1)) append("\n  called from ${frame.file}:${frame.line}")
            }
            return IllegalStateException(detail, cause)
        }
    }

    /** New invocation with independent slots and fuel. Only the immutable program is shared. */
    fun fork() = LightTask(code, maxSteps)

    // Forking never reserves the widest possible frame. Reuse storage between
    // waits and release even the array when the invocation becomes terminal.
    private var frame = emptyArray<Any?>()
    // Only the leaf has an await liveness plan. Retain bounded caller frames
    // until the callee returns, including pending operands and loop indices.
    private class Caller(val turn: Turn, val next: Int, val results: Results)
    private val callers = ArrayDeque<Caller>()
    private var callerSlots = 0
    private var waiting: Waiting? = null
    private var started = false
    private var finished = false
    private var fuel = maxSteps

    @Synchronized fun start(): Event {
        check(!started && !finished) { "Task already started or cancelled" }
        started = true
        return run(Turn(), 0)
    }

    @Synchronized fun resume(request: Waiting, values: List<Any?>): Event {
        check(waiting === request) { "Stale or foreign reply" }
        val count = values.size
        require(count in 0..17) { "Too many reply values" }
        val reply = List(count) { values[it] }
        require(reply.all { it == null || it is Long || it is Boolean || it is String && it.length <= 65536 }) {
            "Expected nil, integer, boolean or bounded string"
        }
        // A host-provided List can call back into this synchronized task while being copied.
        check(waiting === request) { "Stale or foreign reply" }
        // Resume state numbers are local to each function.
        val point = code.resume.getValue(request.offset)
        val turn = Turn()
        val state = point.state
        state.live.locals.forEachIndexed { i, id -> turn.locals[id] = frame[i] }
        state.live.cells.forEachIndexed { i, id -> turn.locals[id] = frame[state.cellStart + i] }
        for (i in state.temporaryStart until state.width) turn.stack.add(frame[i])
        frame.fill(null, 0, state.width)
        waiting = null
        turn.accept(state.results, reply)
        return run(turn, point.next)
    }

    @JvmOverloads @Synchronized fun fail(request: Waiting, reason: String, cause: Throwable? = null): Failed {
        check(waiting === request) { "Stale or foreign failure" }
        val pause = code.resume.getValue(request.offset).next - 1
        return failure(reason, code.steps[pause], cause)
    }

    private fun failure(message: String, step: Step, cause: Throwable?): Failed {
        val file = code.sourceName
        val trace: List<Location> = if (file == null) emptyList() else buildList {
            add(Location(file, step.line, step.offset))
            for (i in callers.indices.reversed()) {
                if (size >= 16) break
                val call = code.steps[callers[i].next - 1]
                add(Location(file, call.line, call.offset))
            }
        }
        finish()
        return Failed(message, step.offset, trace, cause)
    }

    /** Cancels a pending or not-yet-started task. Active turns have bounded fuel. */
    @Synchronized fun cancel(): Boolean {
        if (finished) return false
        finish()
        return true
    }

    private fun finish() {
        finished = true
        waiting = null
        frame = emptyArray()
        callers.clear()
        callerSlots = 0
    }

    private class Tuple(val values: List<Any?>)
    private class Cell(var value: Any?)
    private class Closure(val function: Function, val cells: Array<Cell>)
    private class Turn {
        val locals = mutableMapOf<Int, Any?>()
        val stack = ArrayList<Any?>()
        val width get() = locals.size + stack.size
        // Promote only when a closure is actually created. A potential capture
        // may still be a scalar at an earlier await. Save the slot verbatim.
        fun capture(id: Int): Cell {
            val slot = locals.getValue(id)
            return slot as? Cell ?: Cell(slot).also { locals[id] = it }
        }

        fun read(id: Int): Any? {
            val slot = locals.getValue(id)
            return if (slot is Cell) slot.value else slot
        }

        fun write(id: Int, value: Any?) {
            val slot = locals[id]
            if (slot is Cell) slot.value = value else locals[id] = value
        }

        fun accept(results: Results, values: List<Any?>) {
            when (results) {
                Results.DISCARD -> Unit
                Results.ONE -> stack.add(values.firstOrNull())
                Results.OPEN -> stack.add(Tuple(values))
            }
        }
        fun pop() = stack.removeAt(stack.lastIndex)
        // The liveness pass reserves index, limit and step below the body's
        // expression stack. A suspended nested loop saves both sets of slots.
        fun iteration(symbol: Int, advance: Boolean): Boolean {
            val base = stack.size - 3
            val previous = integer(stack[base])
            val limit = integer(stack[base + 1])
            val step = integer(stack[base + 2])
            require(step != 0L) { "Zero for-loop step" }
            // The loop control must not wrap, even for a step of Long.MIN_VALUE.
            if (advance && step > 0 && previous > Long.MAX_VALUE - step) return false
            if (advance && step < 0 && previous < Long.MIN_VALUE - step) return false
            val current = if (advance) previous + step else previous
            if (step > 0 && current > limit || step < 0 && current < limit) return false
            stack[base] = current
            locals[symbol] = current
            return true
        }

        fun take(count: Int): List<Any?> {
            val result = ArrayList<Any?>(count)
            val from = stack.size - count
            for (i in from until stack.size) {
                val value = stack[i]
                if (value is Tuple) {
                    check(i == stack.lastIndex)
                    result.addAll(value.values)
                } else result.add(value)
            }
            stack.subList(from, stack.size).clear()
            return result
        }
    }

    private fun run(initial: Turn, start: Int): Event {
        var turn = initial
        var pc = start
        try {
            while (pc < code.steps.size) {
                val step = code.steps[pc++]
                val offset = step.offset
                require(fuel-- > 0) { "Instruction budget exceeded" }
                when (step) {
                    is Eval -> step.action(turn)
                    is Jump -> if (step.taken(turn)) pc = step.target
                    is Call -> {
                        val args = turn.take(step.count)
                        val closure = turn.pop() as Closure
                        val function = closure.function
                        require(callers.size < 32 && callerSlots + turn.width <= 4096) { "Call stack budget exceeded" }
                        callers.addLast(Caller(turn, pc, step.results))
                        callerSlots += turn.width
                        turn = Turn()
                        function.captures.forEachIndexed { i, id -> turn.locals[id] = closure.cells[i] }
                        function.parameters.forEachIndexed { i, id -> turn.locals[id] = args.getOrNull(i) }
                        pc = function.entry
                    }
                    is Exit -> {
                        val values = turn.take(step.count)
                        if (callers.isEmpty()) {
                            finish()
                            return Done(values)
                        }
                        val caller = callers.removeLast()
                        turn = caller.turn
                        callerSlots -= turn.width
                        turn.accept(caller.results, values)
                        pc = caller.next
                    }
                    is Pause -> {
                        val args = turn.take(step.count)
                        val operation = args.firstOrNull()
                        require(operation is String && operation.isNotEmpty() && args.size <= 17) {
                            "Expected an operation name and at most 16 arguments"
                        }
                        val state = step.state
                        check(turn.stack.size == state.live.temporaryCount) { "IR stack layout mismatch" }
                        if (frame.size < state.width) frame = arrayOfNulls(state.width)
                        state.live.locals.forEachIndexed { i, id -> frame[i] = turn.locals.getValue(id) }
                        state.live.cells.forEachIndexed { i, id -> frame[state.cellStart + i] = turn.locals.getValue(id) }
                        turn.stack.forEachIndexed { i, value -> frame[state.temporaryStart + i] = value }
                        val request = Waiting(operation, Collections.unmodifiableList(args.drop(1)),
                            offset, state.id, state.width + callerSlots)
                        waiting = request
                        return request
                    }
                }
            }
            finish()
            return Done(emptyList())
        } catch (e: IllegalArgumentException) {
            return failure(e.message ?: "Invalid operand", code.steps[pc - 1], e)
        } catch (e: RuntimeException) {
            finish()
            throw e
        }
    }

    private sealed class Step(val offset: Int) {
        var line = 0
    }
    private class Function(val entry: Int, val parameters: List<Int>, val captures: List<Int>)
    private class Call(offset: Int, val count: Int, val results: Results) : Step(offset)
    private class Eval(offset: Int, val action: Turn.() -> Unit) : Step(offset)
    private class Pause(offset: Int, val count: Int, val state: ResumeState) : Step(offset)
    private class Exit(offset: Int, val count: Int) : Step(offset)
    private class Jump(offset: Int, val taken: Turn.() -> Boolean) : Step(offset) {
        var target = -1
    }
    private class Entry(val state: ResumeState, val next: Int)
    private class Code(val steps: List<Step>, val resume: Map<Int, Entry>, val sourceName: String?)

    companion object {
        @JvmStatic @JvmOverloads fun compile(source: String, maxSteps: Int = 100000): LightTask =
            compile(source, null, maxSteps)

        @JvmStatic @JvmOverloads fun compile(source: String, sourceName: String?, maxSteps: Int = 100000): LightTask {
            require(maxSteps in 1..1000000)
            require(sourceName == null || (sourceName.length in 1..1024 && sourceName.none { it.isISOControl() })) {
                "Invalid source name"
            }
            val prepared = Preparation.prepare(source, Dialect.APPLICATION)
            val input = prepared.input as? CompilerInput.Locals
                ?: throw IllegalArgumentException("Invalid APPLICATION input: " + prepared.status)
            return LightTask(Emitter(input.metadata.frames).emit(input.body, source, sourceName), maxSteps)
        }

        private fun truth(value: Any?) = value != null && value != false
        private fun integer(value: Any?) = value as? Long ?: throw IllegalArgumentException("Expected integer")
        private val operators = setOf("+", "-", "*", "//", "%", "&", "|", "~", "<<", ">>",
            "==", "~=", "<", "<=", ">", ">=")

        // JVM shifts mask the distance. Lua reverses negative shifts and clears
        // the value at either boundary, including Long.MIN_VALUE.
        private fun shift(value: Long, count: Long, left: Boolean): Long {
            if (count !in -63L..63L) return 0L
            val distance = kotlin.math.abs(count.toInt())
            return if (left == (count >= 0)) value shl distance else value ushr distance
        }

        private fun calculate(op: String, a: Any?, b: Any?): Any = when (op) {
            "==" -> a == b
            "~=" -> a != b
            "+" -> integer(a) + integer(b)
            "-" -> integer(a) - integer(b)
            "*" -> integer(a) * integer(b)
            "//", "%" -> {
                val x = integer(a)
                val y = integer(b)
                require(y != 0L) { "Division by zero" }
                if (op == "//") x.floorDiv(y) else x.mod(y)
            }
            "&" -> integer(a) and integer(b)
            "|" -> integer(a) or integer(b)
            "~" -> integer(a) xor integer(b)
            "<<", ">>" -> shift(integer(a), integer(b), op == "<<")
            "<" -> integer(a) < integer(b)
            "<=" -> integer(a) <= integer(b)
            ">" -> integer(a) > integer(b)
            ">=" -> integer(a) >= integer(b)
            else -> error("Unknown operation")
        }
    }

    /** Reject unsupported nodes before exposing any host operation, including dead branches. */
    private class Emitter(plans: List<FramePlan>) {
        private val states = plans.flatMap { it.states }.associateBy { it.live.offset }
        private val functions = hashSetOf<Int>()
        private val steps = mutableListOf<Step>()
        private val resume = mutableMapOf<Int, Entry>()

        fun emit(body: List<Statement>, source: String, sourceName: String?): Code {
            block(body)
            // Resolve line numbers once. Neither the source nor a line table
            // proportional to the number of blank lines survives compilation.
            if (sourceName != null) {
                var pos = 0
                var line = 1
                for (step in steps.sortedBy { it.offset }) {
                    while (pos < step.offset) {
                        val ch = source[pos++]
                        if (ch != '\r' && ch != '\n') continue
                        line++
                        if (pos < source.length && source[pos] == (if (ch == '\r') '\n' else '\r')) pos++
                    }
                    step.line = line
                }
            }
            return Code(steps, resume, sourceName)
        }

        private fun jump(offset: Int, condition: Turn.() -> Boolean = { true }) =
            Jump(offset, condition).also { steps.add(it) }

        private fun bind(offset: Int, ids: List<Int>, values: List<Value>, declare: Boolean = false) {
            require(ids.none { it in functions }) { "Cannot replace a local function at $offset" }
            values.forEach(::value)
            val count = values.size
            steps.add(Eval(offset) {
                val results = take(count)
                // Match the VM and dynamic Class emitter even when a target repeats.
                for (i in ids.indices.reversed()) {
                    // A loop declaration creates a fresh binding on each entry.
                    if (declare) locals[ids[i]] = results.getOrNull(i)
                    else write(ids[i], results.getOrNull(i))
                }
            })
        }

        // Only statically named functions may be called. No function values
        // can escape in a request, a return tuple or an assignment.
        private fun function(at: Int, id: Int, fn: Value.Lambda) {
            require(!fn.async && fn.variadic == null) { "Expected a fixed local function at $at" }
            require(fn.captures.size <= 128) { "Capture budget exceeded at $at" }
            functions.add(id)
            val captures = fn.captures
            val prototype = Function(steps.size + 1, fn.parameters, captures)
            val skip = jump(at) {
                locals[id] = null // recursive references capture this binding
                val cells = Array(captures.size) { capture(captures[it]) }
                write(id, Closure(prototype, cells))
                true
            }
            block(fn.body)
            steps.add(Exit(at, 0))
            skip.target = steps.size
        }

        // Translate graph PCs once per function. Expressions may expand to
        // several steps; compile-time scope markers share a PC with the next step.
        private fun block(body: List<Statement>) {
            val graph = FlowGraph.lower(body)
            val addresses = IntArray(graph.ops.size + 1)
            val branches = mutableListOf<Pair<Jump, Int>>()
            for ((pc, op) in graph.ops.withIndex()) {
                addresses[pc] = steps.size
                val at = op.span.start
                when (op) {
                    is FlowOp.Enter, is FlowOp.Leave -> Unit
                    is FlowOp.Go -> branches.add(jump(at) to op.target)
                    is FlowOp.TestFalse -> {
                        value(op.test)
                        branches.add(jump(at) { !truth(pop()) } to op.target)
                    }
                    is FlowOp.ForStart -> {
                        val loop = op.loop
                        require(loop.numeric && loop.inputs.size in 2..3) { "Expected numeric for at $at" }
                        val id = loop.symbols.single()
                        loop.inputs.forEach(::value)
                        if (loop.inputs.size == 2) steps.add(Eval(at) { stack.add(1L) })
                        branches.add(jump(at) { !iteration(id, advance = false) } to op.target)
                    }
                    is FlowOp.ForNext -> {
                        val id = op.loop.symbols.single()
                        branches.add(jump(at) { iteration(id, advance = true) } to op.target)
                    }
                    is FlowOp.ForEnd -> {
                        val id = op.loop.symbols.single()
                        steps.add(Eval(at) {
                            locals.remove(id)
                            stack.subList(stack.size - 3, stack.size).clear()
                        })
                    }
                    is FlowOp.Exec -> when (val stmt = op.statement) {
                        is Statement.LocalFunction -> function(at, stmt.symbol, Value.Lambda(
                            stmt.parameters, stmt.captures, stmt.body, stmt.span, stmt.async, stmt.variadic))
                        is Statement.Declare -> {
                            val fn = stmt.initializers.singleOrNull() as? Value.Lambda
                            if (fn != null && stmt.symbols.size == 1) function(at, stmt.symbols.single(), fn)
                            else bind(at, stmt.symbols, stmt.initializers, declare = true)
                        }
                        is Statement.Store -> bind(at, listOf(stmt.symbol), listOf(stmt.value))
                        is Statement.AssignList -> bind(at, stmt.targets.map {
                            require(it is Destination.Slot) { "Only local assignments at $at" }
                            it.symbol
                        }, stmt.values)
                        is Statement.Effect -> value(stmt.call)
                        is Statement.Exit -> {
                            stmt.values.forEach(::value)
                            steps.add(Exit(at, stmt.values.size))
                        }
                        else -> throw IllegalArgumentException("Unsupported statement at $at")
                    }
                }
            }
            addresses[graph.ops.size] = steps.size
            for ((branch, target) in branches) branch.target = addresses[target]
        }

        // Keep the selector on the operand stack through every label (including
        // a suspended one), then discard it before entering the chosen arm.
        private fun match(expr: Value.Match) {
            val exits = mutableListOf<Jump>()
            value(expr.selector)
            for (arm in expr.arms) {
                val matches = arm.labels.map { label ->
                    value(label)
                    jump(label.span.start) {
                        val candidate = pop()
                        stack.last() == candidate
                    }
                }
                val next = if (matches.isEmpty()) null else jump(expr.span.start)
                matches.forEach { it.target = steps.size }
                steps.add(Eval(arm.result.span.start) { pop() })
                value(arm.result)
                if (next != null) {
                    exits.add(jump(expr.span.start))
                    next.target = steps.size
                }
            }
            exits.forEach { it.target = steps.size }
        }

        private fun value(expr: Value) {
            val at = expr.span.start
            when (expr) {
                is Value.Constant -> {
                    val literal: Any? = when (expr.kind) {
                        ValueKind.NIL -> null
                        ValueKind.INTEGER -> expr.spelling.toLong()
                        ValueKind.BOOLEAN -> expr.spelling == "true"
                        ValueKind.STRING -> {
                            val text = expr.spelling
                            require(text.first() in "\"'" && '\\' !in text && '\n' !in text && '\r' !in text)
                            text.substring(1, text.lastIndex)
                        }
                        else -> throw IllegalArgumentException("Unsupported literal at $at")
                    }
                    steps.add(Eval(at) { stack.add(literal) })
                }
                is Value.Read -> {
                    val id = expr.symbol
                    require(id !in functions) { "Local functions may only be called directly at $at" }
                    steps.add(Eval(at) { stack.add(read(id)) })
                }
                is Value.Apply -> {
                    val id = (expr.callee as? Value.Read)?.symbol
                    require(id != null && id in functions) { "Expected a direct local call at $at" }
                    // A suspension in an argument counts the already evaluated callee.
                    steps.add(Eval(at) { stack.add(read(id)) })
                    expr.arguments.forEach(::value)
                    steps.add(Call(at, expr.arguments.size, expr.results))
                }
                is Value.Not -> {
                    value(expr.operand)
                    steps.add(Eval(at) { stack.add(!truth(pop())) })
                }
                is Value.Negate -> {
                    value(expr.operand)
                    steps.add(Eval(at) { stack.add(-integer(pop())) })
                }
                is Value.BitNot -> {
                    value(expr.operand)
                    steps.add(Eval(at) { stack.add(integer(pop()).inv()) })
                }
                is Value.Match -> match(expr)
                is Value.Branch -> {
                    value(expr.test)
                    val otherwise = jump(at) { !truth(pop()) }
                    value(expr.yes)
                    val done = jump(at)
                    otherwise.target = steps.size
                    value(expr.no)
                    done.target = steps.size
                }
                is Value.Coalesce -> {
                    value(expr.left)
                    val skip = jump(at) {
                        if (stack.last() != null) true else { pop(); false }
                    }
                    value(expr.right)
                    skip.target = steps.size
                }
                is Value.Binary -> {
                    val op = expr.operation
                    value(expr.left)
                    if (op == "and" || op == "or") {
                        val skip = jump(at) {
                            if (truth(stack.last()) == (op == "or")) true else { pop(); false }
                        }
                        value(expr.right)
                        skip.target = steps.size
                    } else {
                        require(op in operators)
                        value(expr.right)
                        steps.add(Eval(at) { val b = pop(); stack.add(calculate(op, pop(), b)) })
                    }
                }
                is Value.Await -> {
                    val state = states.getValue(at)
                    require(state.mode == AwaitKind.REQUEST) { "Task objects require the VM at $at" }
                    expr.arguments.forEach(::value)
                    steps.add(Pause(at, expr.arguments.size, state))
                    resume[at] = Entry(state, steps.size)
                }
                else -> throw IllegalArgumentException("Unsupported expression at $at")
            }
        }
    }
}
