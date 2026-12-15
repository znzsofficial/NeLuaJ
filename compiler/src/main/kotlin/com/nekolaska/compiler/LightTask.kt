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
    class Failed internal constructor(val message: String, val offset: Int) : Event

    /** New invocation with independent slots and fuel. Only the immutable program is shared. */
    fun fork() = LightTask(code, maxSteps)

    private val frame = arrayOfNulls<Any?>(code.capacity)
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
        require(values.size <= 17) { "Too many reply values" }
        val reply = values.toList()
        require(reply.all { it == null || it is Long || it is Boolean || it is String && it.length <= 65536 }) {
            "Expected nil, integer, boolean or bounded string"
        }
        val point = code.resume.getValue(request.state)
        val turn = Turn()
        val state = point.state
        state.live.locals.forEachIndexed { i, id -> turn.locals[id] = frame[i] }
        for (i in state.temporaryStart until state.width) turn.stack.add(frame[i])
        frame.fill(null, 0, state.width)
        waiting = null
        when (state.results) {
            Results.DISCARD -> Unit
            Results.ONE -> turn.stack.add(reply.firstOrNull())
            Results.OPEN -> turn.stack.add(Tuple(reply))
        }
        return run(turn, point.next)
    }

    @Synchronized fun fail(request: Waiting, reason: String): Failed {
        check(waiting === request) { "Stale or foreign failure" }
        cancel()
        return Failed(reason, request.offset)
    }

    /** Cancels a pending or not-yet-started task. Active turns have bounded fuel. */
    @Synchronized fun cancel(): Boolean {
        if (finished) return false
        finished = true
        waiting = null
        frame.fill(null)
        return true
    }

    private class Tuple(val values: List<Any?>)
    private class Turn {
        val locals = mutableMapOf<Int, Any?>()
        val stack = ArrayList<Any?>()
        fun pop() = stack.removeAt(stack.lastIndex)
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

    private fun run(turn: Turn, start: Int): Event = with(turn) {
        var pc = start
        var offset = 0
        try {
            while (pc < code.steps.size) {
                val step = code.steps[pc++]
                offset = step.offset
                require(fuel-- > 0) { "Instruction budget exceeded" }
                when (step) {
                    is Eval -> step.action(this)
                    is Jump -> if (step.taken(this)) pc = step.target
                    is Exit -> {
                        finished = true
                        return Done(take(step.count))
                    }
                    is Pause -> {
                        val args = take(step.count)
                        val operation = args.firstOrNull()
                        require(operation is String && operation.isNotEmpty() && args.size <= 17) {
                            "Expected an operation name and at most 16 arguments"
                        }
                        val state = step.state
                        check(stack.size == state.live.temporaryCount) { "IR stack layout mismatch" }
                        state.live.locals.forEachIndexed { i, id -> frame[i] = locals.getValue(id) }
                        stack.forEachIndexed { i, value -> frame[state.temporaryStart + i] = value }
                        val request = Waiting(operation, Collections.unmodifiableList(args.drop(1)),
                            offset, state.id, state.width)
                        waiting = request
                        return request
                    }
                }
            }
            finished = true
            Done(emptyList())
        } catch (e: IllegalArgumentException) {
            finished = true
            Failed(e.message ?: "Invalid operand", offset)
        }
    }

    private sealed class Step(val offset: Int)
    private class Eval(offset: Int, val action: Turn.() -> Unit) : Step(offset)
    private class Pause(offset: Int, val count: Int, val state: ResumeState) : Step(offset)
    private class Exit(offset: Int, val count: Int) : Step(offset)
    private class Jump(offset: Int, val taken: Turn.() -> Boolean) : Step(offset) {
        var target = -1
    }
    private class Entry(val state: ResumeState, val next: Int)
    private class Code(val steps: List<Step>, val resume: Map<Int, Entry>, val capacity: Int)

    companion object {
        @JvmStatic @JvmOverloads fun compile(source: String, maxSteps: Int = 100000): LightTask {
            require(maxSteps in 1..1000000)
            val prepared = Preparation.prepare(source, Dialect.APPLICATION)
            val input = prepared.input as? CompilerInput.Locals
                ?: throw IllegalArgumentException("Invalid APPLICATION input: " + prepared.status)
            val plan = input.metadata.frames.singleOrNull { it.functionOffset == -1 }
            return LightTask(Emitter(plan).emit(input.body), maxSteps)
        }

        private fun truth(value: Any?) = value != null && value != false
        private fun integer(value: Any?) = value as? Long ?: throw IllegalArgumentException("Expected integer")
        private fun calculate(op: String, a: Any?, b: Any?): Any = when (op) {
            "==" -> a == b
            "~=" -> a != b
            "+" -> integer(a) + integer(b)
            "-" -> integer(a) - integer(b)
            "*" -> integer(a) * integer(b)
            "<" -> integer(a) < integer(b)
            "<=" -> integer(a) <= integer(b)
            ">" -> integer(a) > integer(b)
            ">=" -> integer(a) >= integer(b)
            else -> error("Unknown operation")
        }
    }

    /** Reject unsupported nodes before exposing any host operation, including dead branches. */
    private class Emitter(private val plan: FramePlan?) {
        private val states = plan?.states.orEmpty().associateBy { it.live.offset }
        private val steps = mutableListOf<Step>()
        private val resume = mutableMapOf<Int, Entry>()

        fun emit(body: List<Statement>): Code {
            block(body)
            return Code(steps, resume, plan?.capacity ?: 0)
        }

        private fun jump(offset: Int, condition: Turn.() -> Boolean = { true }) =
            Jump(offset, condition).also { steps.add(it) }

        private fun bind(offset: Int, ids: List<Int>, values: List<Value>) {
            require(ids.distinct().size == ids.size) { "Duplicate target at $offset" }
            values.forEach(::value)
            val count = values.size
            steps.add(Eval(offset) {
                val results = take(count)
                ids.forEachIndexed { i, id -> locals[id] = results.getOrNull(i) }
            })
        }

        private fun block(body: List<Statement>) {
            for (stmt in body) {
                val at = stmt.span.start
                when (stmt) {
                    is Statement.Scope -> block(stmt.body)
                    is Statement.Declare -> bind(at, stmt.symbols, stmt.initializers)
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
                    is Statement.Choose -> {
                        val exits = mutableListOf<Jump>()
                        for (arm in stmt.arms) {
                            val skip = arm.test?.let {
                                value(it)
                                jump(it.span.start) { !truth(pop()) }
                            }
                            block(arm.body)
                            exits.add(jump(at))
                            skip?.target = steps.size
                        }
                        exits.forEach { it.target = steps.size }
                    }
                    is Statement.While -> {
                        val head = steps.size
                        value(stmt.test)
                        val leave = jump(at) { !truth(pop()) }
                        block(stmt.body)
                        jump(at).target = head
                        leave.target = steps.size
                    }
                    else -> throw IllegalArgumentException("Unsupported statement at $at")
                }
            }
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
                    steps.add(Eval(at) { stack.add(locals.getValue(id)) })
                }
                is Value.Not -> {
                    value(expr.operand)
                    steps.add(Eval(at) { stack.add(!truth(pop())) })
                }
                is Value.Negate -> {
                    value(expr.operand)
                    steps.add(Eval(at) { stack.add(-integer(pop())) })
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
                        require(op in setOf("+", "-", "*", "==", "~=", "<", "<=", ">", ">="))
                        value(expr.right)
                        steps.add(Eval(at) { val b = pop(); stack.add(calculate(op, pop(), b)) })
                    }
                }
                is Value.Await -> {
                    val state = states.getValue(at)
                    require(state.mode == AwaitKind.REQUEST) { "Task objects require the VM at $at" }
                    expr.arguments.forEach(::value)
                    require(state.live.cells.isEmpty()) { "Unsupported closure at $at" }
                    steps.add(Pause(at, expr.arguments.size, state))
                    resume[state.id] = Entry(state, steps.size)
                }
                else -> throw IllegalArgumentException("Unsupported expression at $at")
            }
        }
    }
}
