package com.nekolaska.compiler

import org.luajvm.compiler.Opcodes.*

/** Expression-list adjustment for the direct VM target. The caller consumes
 * an open tail immediately with a top-sensitive CALL, RETURN or SETLIST. */
internal class VmCalls(
    private val out: VmCode,
    private val value: (Value, Int) -> Unit,
    private val variadic: Int?
) {
    /** A negative count preserves the final bare tuple. In fixed lists the
     * last producer pads/truncates itself, even if no more values are wanted. */
    fun list(items: List<Value>, base: Int, count: Int, at: Int): Boolean {
        out.reserve(base + maxOf(count, items.size), at)
        for ((index, item) in items.withIndex()) {
            if (index == items.lastIndex && item is Value.Multiple && item.results == Results.OPEN) {
                val wanted = if (count < 0) -1 else maxOf(0, count - index)
                emit(item, base + index, wanted)
                return wanted < 0
            }
            // Evaluate surplus expressions too. They can still call metamethods.
            value(item, base + index)
        }
        if (count > items.size) out.abc(at, OP_LOADNIL, base + items.size, count - items.size - 1)
        return false
    }

    fun emit(expr: Value, dest: Int, count: Int) {
        val at = expr.span.start
        out.reserve(dest + maxOf(1, count), at)
        when (expr) {
            is Value.Module -> {
                value(Value.Host("require", expr.span), dest)
                out.string(expr.name, dest + 1, at)
                out.abc(at, OP_CALL, dest, 2, count + 1)
            }
            is Value.Await -> {
                if (expr.mode == AwaitKind.REQUEST) {
                    value(Value.Host("await", expr.span), dest)
                    call(expr.arguments, dest, 0, count, at)
                } else {
                    value(Value.Host("__nl_await", expr.span), dest)
                    value(expr.arguments.single(), dest + 1)
                    out.abc(at, OP_CALL, dest, 2, count + 1)
                }
            }
            is Value.Apply -> {
                value(expr.callee, dest)
                call(expr.arguments, dest, 0, count, at)
            }
            is Value.Method -> {
                // SELF preserves the receiver and records colon syntax at lookup.
                // CALL and TAILCALL then retain their open-argument/close bits.
                out.reserve(dest + 2, at)
                value(expr.receiver, dest)
                val field = out.field(expr.name, at)
                if (field != null) out.abc(at, OP_SELF, dest, dest, field)
                else {
                    // NeLua's register-key SELF. C must not alias A+1 (self).
                    out.string(expr.name, dest + 2, at)
                    out.abc(at, OP_SELF, dest, dest, dest + 2, k = 1)
                }
                call(expr.arguments, dest, 1, count, at)
            }
            is Value.SafeCall -> {
                out.reserve(dest + 2, at)
                value(expr.receiver, dest)
                out.abc(at, OP_LOADNIL, dest + 1)
                out.abc(at, OP_EQ, dest, dest + 1, k = 1)
                val absent = out.jump(at)
                out.string(expr.name, dest + 1, at)
                out.abc(at, OP_GETTABLE, dest, dest, dest + 1)
                call(expr.arguments, dest, 0, count, at)
                val done = out.jump(at)
                out.patch(absent)
                if (count < 0) openNil(expr.span, dest)
                else if (count > 1) out.abc(at, OP_LOADNIL, dest + 1, count - 2)
                out.patch(done)
            }
            is Value.Varargs -> {
                if (expr.symbol != variadic) out.reject(at, "Varargs outside their declaring function")
                out.abc(at, OP_VARARG, dest, out.numParams, count + 1)
            }
            else -> out.reject(at, "Unsupported call: ${expr.javaClass.simpleName}")
        }
    }

    // LOADNIL cannot set dynamic top. A closed, zero-argument child returning
    // one nil gives every open consumer the same register convention as CALL.
    // No library lookup or user argument evaluation on the absent path.
    private fun openNil(span: Span, dest: Int) {
        val at = span.start
        val child = out.child(span, 0, false, emptyArray())
        child.begin(at)
        child.abc(at, OP_LOADNIL, 0)
        child.exit(at, 0, 1, false)
        out.closure(at, dest, child)
        out.abc(at, OP_CALL, dest, 1, 0)
    }

    private fun call(args: List<Value>, dest: Int, implicit: Int, count: Int, at: Int) {
        val fixed = 1 + implicit
        val open = list(args, dest + fixed, -1, at)
        out.abc(at, OP_CALL, dest, if (open) 0 else fixed + args.size, count + 1)
    }
}
