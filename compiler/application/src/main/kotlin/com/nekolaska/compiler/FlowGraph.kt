package com.nekolaska.compiler

import java.util.Collections

/** One function, in lexical order. PCs address operations, with ops.size the
 * implicit return. Scope markers direct slot allocation, never runtime cleanup.
 * Expressions retain their evaluation order and result arity in the bound IR.
 * A backend must reject unsupported Exec nodes even in unreachable blocks. */
sealed interface FlowOp {
    val span: Span
    class Exec internal constructor(val statement: Statement) : FlowOp {
        override val span get() = statement.span
    }
    /** A non-null iteration binds fresh visible loop variables on every entry. */
    class Enter internal constructor(override val span: Span, val iteration: Statement.For? = null) : FlowOp
    class Leave internal constructor(override val span: Span) : FlowOp
    class Go internal constructor(override val span: Span, val target: Int) : FlowOp
    class TestFalse internal constructor(val test: Value, val target: Int) : FlowOp {
        override val span get() = test.span
    }
    class ForStart internal constructor(val loop: Statement.For, val target: Int) : FlowOp {
        override val span get() = loop.span
    }
    class ForNext internal constructor(val loop: Statement.For, val target: Int) : FlowOp {
        override val span get() = loop.span
    }
    class ForEnd internal constructor(val loop: Statement.For) : FlowOp {
        override val span get() = loop.span
    }
}

class FlowGraph private constructor(val ops: List<FlowOp>, val targets: Set<Int>) {
    companion object {
        @JvmStatic fun lower(body: List<Statement>): FlowGraph = Lowering().apply {
            sequence(body, null)
        }.finish()
    }

    // Labels never escape lowering. Backend instructions, register slots and
    // suspension numbers have independent lifetimes and cannot be used as PCs.
    private class Label { var pc = -1 }
    private class Loop(val offset: Int, val again: Label, val stop: Label)

    private class Lowering {
        private val code = ArrayList<FlowOp>()
        private val patches = ArrayList<() -> Unit>()
        private val targets = linkedSetOf<Int>()

        fun finish(): FlowGraph {
            patches.forEach { it() }
            return FlowGraph(Collections.unmodifiableList(code), Collections.unmodifiableSet(targets))
        }

        private fun mark(label: Label) {
            check(label.pc == -1)
            label.pc = code.size
        }

        private fun branch(label: Label, make: (Int) -> FlowOp) {
            val pc = code.size
            code.add(make(-1))
            patches.add {
                check(label.pc in 0..code.size)
                code[pc] = make(label.pc)
                targets.add(label.pc)
            }
        }

        private fun go(span: Span, label: Label) = branch(label) { FlowOp.Go(span, it) }

        private fun scope(body: List<Statement>, span: Span, loop: Loop?, iteration: Statement.For? = null) {
            code.add(FlowOp.Enter(span, iteration))
            sequence(body, loop)
            code.add(FlowOp.Leave(span))
        }

        fun sequence(body: List<Statement>, loop: Loop?) {
            for (stmt in body) {
                val span = stmt.span
                when (stmt) {
                    is Statement.Scope -> scope(stmt.body, span, loop)
                    is Statement.Jump -> {
                        require(loop != null && stmt.loop == loop.offset) { "Invalid loop target at ${span.start}" }
                        go(span, if (stmt.continuing) loop.again else loop.stop)
                    }
                    is Statement.Choose -> {
                        val done = Label()
                        for ((i, arm) in stmt.arms.withIndex()) {
                            val next = Label()
                            arm.test?.let { test -> branch(next) { FlowOp.TestFalse(test, it) } }
                            scope(arm.body, arm.span, loop)
                            if (i < stmt.arms.lastIndex) go(arm.span, done)
                            mark(next)
                        }
                        mark(done)
                    }
                    is Statement.While -> {
                        val inner = Loop(span.start, Label(), Label())
                        mark(inner.again)
                        branch(inner.stop) { FlowOp.TestFalse(stmt.test, it) }
                        scope(stmt.body, span, inner)
                        go(span, inner.again)
                        mark(inner.stop)
                    }
                    is Statement.Repeat -> {
                        val inner = Loop(span.start, Label(), Label())
                        val head = Label()
                        code.add(FlowOp.Enter(span))
                        mark(head)
                        sequence(stmt.body, inner)
                        // The test sees locals declared in this iteration.
                        mark(inner.again)
                        branch(head) { FlowOp.TestFalse(stmt.test, it) }
                        code.add(FlowOp.Leave(span))
                        mark(inner.stop)
                    }
                    is Statement.For -> {
                        val inner = Loop(span.start, Label(), Label())
                        val head = Label()
                        code.add(FlowOp.Enter(span))
                        branch(inner.stop) { FlowOp.ForStart(stmt, it) }
                        mark(head)
                        scope(stmt.body, span, inner, stmt)
                        mark(inner.again)
                        branch(head) { FlowOp.ForNext(stmt, it) }
                        mark(inner.stop)
                        code.add(FlowOp.ForEnd(stmt))
                        code.add(FlowOp.Leave(span))
                    }
                    is Statement.LocalFunction, is Statement.Declare, is Statement.Store,
                    is Statement.Destructure, is Statement.Compound, is Statement.AssignList,
                    is Statement.Effect, is Statement.Exit, is Statement.Protect, is Statement.Deferred ->
                        code.add(FlowOp.Exec(stmt))
                }
            }
        }
    }
}
