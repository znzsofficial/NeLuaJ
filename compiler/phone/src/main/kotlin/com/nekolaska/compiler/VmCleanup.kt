package com.nekolaska.compiler

import org.luajvm.compiler.Opcodes.*

/** LuaControl's protocol. A protected callback returns no values on fallthrough,
 * or a control tag followed by the original values. The host runs finally before
 * the caller can unpack them. Never wrap a real nested function in this protocol. */
internal class VmCleanup(
    private val out: VmCode, private val symbols: VmBindings, private val calls: VmCalls,
    private val value: (Value, Int) -> Unit, private val outer: Flow?
) {
    /** Shared by body and catch. Only generate dispatch for edges actually emitted. */
    class Flow(val loop: Int?) {
        var returns = false
        var breaks = false
        var continues = false
    }

    fun defer(stmt: Statement.Deferred) {
        val at = stmt.span.start
        val base = symbols.size
        value(Value.Host("__nl_defer", stmt.span), base)
        value(stmt.cleanup, base + 1)
        out.abc(at, OP_CALL, base, 2, 2)
        out.abc(at, OP_TBC, base)
        symbols.bindClose()
    }

    private fun tag(code: Int, dest: Int, span: Span) {
        out.reserve(dest + 1, span.start)
        out.load(Value.Constant(code.toString(), ValueKind.INTEGER, span), dest)
    }

    fun exit(stmt: Statement.Exit) {
        val at = stmt.span.start
        val base = symbols.size
        val prefix = if (outer == null) 0 else {
            outer.returns = true
            tag(RETURN, base, stmt.span)
            1
        }
        val open = calls.list(stmt.values, base + prefix, -1, at)
        val count = if (open) -1 else prefix + stmt.values.size
        val close = symbols.captured(0)
        // A protected return must carry its tag, and a live iterator guard or
        // defer must see the completed results before leaving this frame.
        val tail = stmt.values.singleOrNull()
        if (open && outer == null && (tail is Value.Apply || tail is Value.Method) && !symbols.hasCleanup())
            out.tailCall(at, base, close)
        out.exit(at, if (count == 0) 0 else base, count, close)
    }

    fun escape(stmt: Statement.Jump) {
        if (outer == null || stmt.loop != outer.loop) out.reject(stmt.span.start, "Invalid loop target")
        if (stmt.continuing) outer.continues = true else outer.breaks = true
        tag(if (stmt.continuing) CONTINUE else BREAK, symbols.size, stmt.span)
        out.exit(stmt.span.start, symbols.size, 1, symbols.captured(0))
    }

    fun protect(stmt: Statement.Protect, loop: Int?,
                callback: (List<Statement>, Int?, Flow, Int) -> Unit,
                jump: (Statement.Jump) -> Unit) {
        val at = stmt.span.start
        val base = symbols.size
        val flow = Flow(loop ?: outer?.loop)
        out.reserve(base + 4, at)
        value(Value.Host("__nl_try", stmt.span), base)
        callback(stmt.body, null, flow, base + 1)
        val handler = stmt.handler
        val cleanup = stmt.cleanup
        if (handler == null) out.abc(at, OP_LOADNIL, base + 2)
        else callback(handler, stmt.error, flow, base + 2)
        if (cleanup == null) out.abc(at, OP_LOADNIL, base + 3)
        else value(cleanup, base + 3)
        out.abc(at, OP_CALL, base, 4, 3)

        fun on(code: Int, action: () -> Unit) {
            tag(code, base + 2, stmt.span)
            out.abc(at, OP_EQ, base, base + 2)
            val skip = out.jump(at)
            action()
            out.patch(skip)
        }
        if (flow.returns) on(RETURN) {
            // The tag already precedes the unpack function. Keep it when crossing
            // another protected boundary, discard it at the original function.
            outer?.returns = true
            out.abc(at, OP_CALL, base + 1, 1, 0)
            out.exit(at, if (outer == null) base + 1 else base, -1, symbols.captured(0))
        }
        val target = flow.loop ?: return
        if (flow.breaks) on(BREAK) { jump(Statement.Jump(target, false, stmt.span)) }
        if (flow.continues) on(CONTINUE) { jump(Statement.Jump(target, true, stmt.span)) }
    }

    private companion object {
        const val RETURN = 1
        const val BREAK = 2
        const val CONTINUE = 3
    }
}
