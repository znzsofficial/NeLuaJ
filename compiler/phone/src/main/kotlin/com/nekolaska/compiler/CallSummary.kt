package com.nekolaska.compiler

import java.util.Collections

/** Per-snapshot lexical evidence, not a prediction of execution frequency. Keys are bound
 * declaration offsets. A missing entry never proves a function safe to move or inline. */
object CallSummary {
    data class Entry(
        val symbol: Int,
        /** Direct syntactic calls to this binding, including potentially rebound sites. */
        val calls: Int, val loopCalls: Int,
        /** Other closures capture the binding; the function itself closes over [captures] cells. */
        val captured: Boolean, val captures: Int,
        /** Any later write, even in a nested closure, invalidates all outgoing edges to this symbol. */
        val rebound: Boolean,
        /** Any use as a value rather than a direct callee. No alias propagation. */
        val escapes: Boolean,
        /** Body facts exclude nested function bodies. Implicit metamethods are not call sites. */
        val unknownCalls: Int, val nodes: Int, val loops: Int, val targets: Set<Int>
    )

    /** All lexical loops, including those inside anonymous callback bodies. */
    data class Summary(val entries: Map<Int, Entry>, val loops: Int)

    @JvmStatic fun analyze(input: CompilerInput.Locals): Map<Int, Entry> =
        summarize(input)?.entries.orEmpty()

    @JvmStatic fun summarize(input: CompilerInput.Locals): Summary? = try {
        Scan().run(input)
    } catch (_: Limit) {
        null
    } catch (_: StackOverflowError) {
        null
    }

    private class Limit : RuntimeException()

    private class Facts(val captures: Int) {
        var calls = 0
        var loopCalls = 0
        var escapes = false
        var rebound = false
        var unknown = 0
        var nodes = 0
        var loops = 0
        val edges = linkedMapOf<Int, Int>()
    }

    private class Scan {
        private val functions = linkedMapOf<Int, Facts>()
        private var remaining = 32768
        private var depth = 0
        private var loops = 0
        private var caller: Facts? = null
        private var repeated = false

        fun run(input: CompilerInput.Locals): Summary {
            block(input.body)
            // A later assignment may invalidate earlier references, especially captured uses.
            val entries = functions.mapValues { (symbol, f) ->
                val targets = linkedSetOf<Int>()
                var unknown = f.unknown
                for ((target, count) in f.edges) {
                    if (functions.getValue(target).rebound) unknown += count else targets.add(target)
                }
                Entry(symbol, f.calls, f.loopCalls, input.metadata.isCaptured(symbol), f.captures,
                    f.rebound, f.escapes, unknown, f.nodes, f.loops, Collections.unmodifiableSet(targets))
            }
            return Summary(Collections.unmodifiableMap(entries), loops)
        }

        private fun node() {
            if (--remaining < 0) throw Limit()
            caller?.let { it.nodes++ }
        }

        private fun function(symbol: Int?, captures: List<Int>, body: List<Statement>) {
            val previous = caller
            val loop = repeated
            // An anonymous callback still contributes incoming calls, but creating a closure
            // in a loop does not mean that its body executes in that loop.
            caller = symbol?.let { offset ->
                if (functions.size >= 1024) throw Limit()
                Facts(captures.size).also { functions[offset] = it }
            }
            repeated = false
            block(body)
            repeated = loop
            caller = previous
        }

        private inline fun loop(body: () -> Unit) {
            loops++
            caller?.let { it.loops++ }
            val previous = repeated
            repeated = true
            body()
            repeated = previous
        }

        private fun write(destination: Destination) {
            when (destination) {
                is Destination.Slot -> functions[destination.symbol]?.rebound = true
                is Destination.MemberSlot -> value(destination.receiver)
                is Destination.IndexSlot -> { value(destination.receiver); value(destination.key) }
            }
        }

        private fun block(body: List<Statement>) {
            if (++depth > 192) throw Limit()
            for (s in body) {
                node()
                when (s) {
                    is Statement.LocalFunction -> function(s.symbol, s.captures, s.body)
                    is Statement.Declare -> s.initializers.forEachIndexed { index, init ->
                        if (init is Value.Lambda) {
                            node()
                            function(s.symbols.getOrNull(index), init.captures, init.body)
                        } else value(init)
                    }
                    is Statement.Destructure -> value(s.source)
                    is Statement.Store -> { functions[s.symbol]?.rebound = true; value(s.value) }
                    is Statement.AssignList -> { s.targets.forEach(::write); s.values.forEach(::value) }
                    is Statement.Compound -> { write(s.target); value(s.rhs) }
                    is Statement.Exit -> s.values.forEach(::value)
                    is Statement.Effect -> value(s.call)
                    is Statement.Scope -> block(s.body)
                    is Statement.Choose -> s.arms.forEach { it.test?.let(::value); block(it.body) }
                    is Statement.While -> loop { value(s.test); block(s.body) }
                    is Statement.Repeat -> loop { block(s.body); value(s.test) }
                    is Statement.For -> {
                        s.inputs.forEach(::value) // Header expressions run once per loop entry.
                        if (!s.numeric) caller?.let { it.unknown++ } // Iterator protocol.
                        loop { block(s.body) }
                    }
                    is Statement.Protect -> {
                        block(s.body)
                        s.handler?.let(::block)
                        s.cleanup?.let(::value)
                    }
                    is Statement.Deferred -> value(s.cleanup)
                    is Statement.Jump -> Unit
                }
            }
            depth--
        }

        private fun value(v: Value) {
            if (++depth > 192) throw Limit()
            node()
            if (v is Value.Invocation && v !is Value.Apply) caller?.let { it.unknown++ }
            when (v) {
                is Value.Apply -> {
                    val callee = v.callee
                    val target = if (callee is Value.Read) functions[callee.symbol] else null
                    if (callee is Value.Read && target != null) {
                        node()
                        target.calls++
                        if (repeated) target.loopCalls++
                        caller?.edges?.let { it[callee.symbol] = (it[callee.symbol] ?: 0) + 1 }
                    } else {
                        caller?.let { it.unknown++ }
                        value(callee)
                    }
                    v.arguments.forEach(::value)
                }
                is Value.Read -> functions[v.symbol]?.escapes = true
                is Value.Lambda -> function(null, v.captures, v.body)
                is Value.Await -> v.arguments.forEach(::value)
                is Value.Method -> { value(v.receiver); v.arguments.forEach(::value) }
                is Value.SafeCall -> { value(v.receiver); v.arguments.forEach(::value) }
                is Value.IndexRead -> { value(v.receiver); value(v.key) }
                is Value.MemberRead -> value(v.receiver)
                is Value.SafeRead -> value(v.receiver)
                is Value.TableValue -> v.entries.forEach { it.key?.let(::value); value(it.value) }
                is Value.Interpolate -> v.holes.forEach(::value)
                is Value.Branch -> { value(v.test); value(v.yes); value(v.no) }
                is Value.Match -> {
                    value(v.selector)
                    v.arms.forEach { it.labels.forEach(::value); value(it.result) }
                }
                is Value.Coalesce -> { value(v.left); value(v.right) }
                is Value.Binary -> { value(v.left); value(v.right) }
                is Value.Length -> value(v.operand)
                is Value.Not -> value(v.operand)
                is Value.Negate -> value(v.operand)
                is Value.BitNot -> value(v.operand)
                is Value.Constant, is Value.Host, is Value.Environment, is Value.Varargs, is Value.Module -> Unit
            }
            depth--
        }
    }
}
