package com.nekolaska.compiler

import org.luajvm.compiler.Opcodes.*

/** Locals occupy a contiguous prefix. Each expression owns its destination and
 * the scratch registers above it. No expression can overwrite a live local. */
internal class DirectEmitter(
    private val out: VmCode, private val metadata: ProgramMetadata,
    captures: List<Int> = emptyList(), variadic: Int? = null, flow: VmCleanup.Flow? = null
) {
    private val symbols = VmBindings(out, metadata, captures, flow != null)
    private val calls = VmCalls(out, ::value, variadic)
    private val cleanup = VmCleanup(out, symbols, calls, ::value, flow)
    private val tables = VmTables(out, symbols, ::value) { expr, dest -> calls.emit(expr, dest, -1) }
    private class Loop(val id: Int, val mark: Int) {
        var keep = mark
        val breaks = mutableListOf<Int>()
        val continues = mutableListOf<Int>()
    }

    fun compile(input: CompilerInput.Locals): ByteArray {
        out.begin(0)
        block(input.body, null)
        out.exit(input.source.length, 0, 0, false)
        return out.dump()
    }

    private fun function(parameters: List<Int>, captures: List<Int>, body: List<Statement>,
                         span: Span, async: Boolean, variadic: Int?, dest: Int, flow: VmCleanup.Flow? = null) {
        val code = out.child(span, parameters.size, variadic != null, symbols.descriptors(captures, span.start))
        val child = DirectEmitter(code, metadata, captures, variadic, flow)
        parameters.forEach(child.symbols::bind)
        code.begin(span.start)
        child.block(body, null)
        code.exit(span.end - 1, 0, 0, child.symbols.captured(0))
        if (flow != null) {
            out.closure(span.start, dest, code, child.symbols.resolveCaptures(symbols, span.start))
        } else if (async) {
            // Capture the declared slot before replacing it with the cold task factory.
            value(Value.Host("__nl_async", span), dest)
            out.closure(span.start, dest + 1, code)
            out.abc(span.start, OP_CALL, dest, 2, 2)
        } else out.closure(span.start, dest, code)
    }

    private fun assign(targets: List<Destination>, items: List<Value>, at: Int) {
        // Only a single local result may commit immediately. Multiple assignments
        // still freeze all addresses and values before writing right-to-left.
        val target = targets.singleOrNull() as? Destination.Slot
        val expression = items.singleOrNull() as? Value.Binary
        if (target != null && expression != null) {
            val dest = symbols.register(target.symbol)
            if (dest != null && registerArithmetic(expression, dest)) return
        }
        var base = symbols.size
        val addresses = targets.map { target ->
            if (target is Destination.Slot) null else tables.address(target, base, at).also { base = it.next }
        }
        calls.list(items, base, targets.size, at)
        for (i in targets.indices.reversed()) {
            val target = targets[i]
            if (target is Destination.Slot) symbols.write(target.symbol, base + i, at)
            else tables.write(requireNotNull(addresses[i]), base + i, at)
        }
    }

    private fun iterator(stmt: Statement.For) {
        val at = stmt.span.start
        val base = symbols.size
        calls.list(stmt.inputs, base, 4, at)
        val prep = out.iteratorStart(at, base, stmt.symbols.size)
        // Lua 5.5 swaps the fourth header result with the control value.
        // The close slot stays live across iterations, the loop variables do not.
        symbols.bind(null)
        symbols.bind(null)
        symbols.bindClose()
        val current = Loop(at, symbols.size)
        stmt.symbols.forEach(symbols::bind)
        block(stmt.body, current)
        symbols.close(current.mark, at)
        current.continues.forEach { out.patch(it) }
        out.debug?.release(current.mark, out.pc)
        out.iteratorEnd(at, prep, stmt.symbols.size)
        current.breaks.forEach { out.patch(it) }
        symbols.close(base, at)
        symbols.release(base)
    }

    private fun jump(stmt: Statement.Jump, loop: Loop?) {
        if (loop == null) return cleanup.escape(stmt)
        val at = stmt.span.start
        if (loop.id != stmt.loop) out.reject(at, "Invalid loop target")
        symbols.close(if (stmt.continuing) loop.keep else loop.mark, at)
        (if (stmt.continuing) loop.continues else loop.breaks).add(out.jump(at))
    }

    private fun block(body: List<Statement>, loop: Loop?, tail: (() -> Unit)? = null) {
        val mark = symbols.size
        for (stmt in body) {
            val at = stmt.span.start
            if (tail != null && loop != null) loop.keep = symbols.size
            when (stmt) {
                is Statement.Declare -> {
                    calls.list(stmt.initializers, symbols.size, stmt.symbols.size, at)
                    stmt.symbols.forEach(symbols::bind)
                }
                is Statement.Destructure -> {
                    tables.destructure(stmt, symbols.size)
                    stmt.symbols.forEach(symbols::bind)
                }
                is Statement.LocalFunction -> {
                    val dest = symbols.size
                    out.reserve(dest + 1, at)
                    symbols.bind(stmt.symbol)
                    function(stmt.parameters, stmt.captures, stmt.body, stmt.span, stmt.async, stmt.variadic, dest)
                    out.debug?.initialized(out.pc)
                }
                is Statement.Effect -> calls.emit(stmt.call, symbols.size, 0)
                is Statement.Store -> assign(listOf(Destination.Slot(stmt.symbol)), listOf(stmt.value), at)
                is Statement.AssignList -> assign(stmt.targets, stmt.values, at)
                is Statement.Compound -> {
                    val address = tables.address(stmt.target, symbols.size, at)
                    val dest = address.next
                    out.reserve(dest + 2, at)
                    tables.read(address, dest, at)
                    value(stmt.rhs, dest + 1)
                    operation(stmt.operation, dest, at)
                    tables.write(address, dest, at)
                }
                is Statement.Exit -> cleanup.exit(stmt)
                is Statement.Deferred -> cleanup.defer(stmt)
                is Statement.Protect -> cleanup.protect(stmt, loop?.id, { actions, error, flow, dest ->
                    function(listOfNotNull(error), emptyList(), actions, stmt.span, false, null, dest, flow)
                }) { jump(it, loop) }
                is Statement.Scope -> block(stmt.body, loop)
                is Statement.Choose -> {
                    val ends = mutableListOf<Int>()
                    for (arm in stmt.arms) {
                        val skip = arm.test?.let { test(it, symbols.size) }
                        block(arm.body, loop)
                        if (skip != null) {
                            ends.add(out.jump(at))
                            out.patch(skip)
                        }
                    }
                    ends.forEach { out.patch(it) }
                }
                is Statement.For -> if (!stmt.numeric) iterator(stmt) else {
                    if (stmt.inputs.size !in 2..3) out.reject(at, "Expected numeric for")
                    val base = symbols.size
                    out.reserve(base + 3, at)
                    stmt.inputs.forEachIndexed { i, input -> value(input, base + i) }
                    if (stmt.inputs.size == 2)
                        out.load(Value.Constant("1", ValueKind.INTEGER, stmt.span), base + 2)
                    val prep = out.forStart(at, base)
                    // Lua 5.5 uses two private state slots followed by the visible index.
                    symbols.bind(null)
                    symbols.bind(null)
                    val id = stmt.symbols.single()
                    symbols.bind(id)
                    val current = Loop(at, base + 2)
                    block(stmt.body, current)
                    symbols.close(base + 2, at)
                    current.continues.forEach { out.patch(it) }
                    out.debug?.release(current.mark, out.pc)
                    out.forEnd(at, prep)
                    current.breaks.forEach { out.patch(it) }
                    symbols.release(base)
                }
                is Statement.While -> {
                    val current = Loop(at, symbols.size)
                    val head = out.pc
                    current.breaks.add(test(stmt.test, symbols.size))
                    block(stmt.body, current)
                    out.patch(out.jump(at), head)
                    current.continues.forEach { out.patch(it, head) }
                    current.breaks.forEach { out.patch(it) }
                }
                is Statement.Repeat -> {
                    val current = Loop(at, symbols.size)
                    val head = out.pc
                    block(stmt.body, current) {
                        current.continues.forEach { out.patch(it) }
                        // OP_CLOSE can invoke a deferred function and overwrite the
                        // temporary holding the condition. Branch before either close.
                        val again = test(stmt.test, symbols.size)
                        if (!symbols.captured(current.mark)) {
                            out.patch(again, head)
                        } else {
                            val done = out.jump(at)
                            out.patch(again)
                            symbols.close(current.mark, at)
                            out.patch(out.jump(at), head)
                            out.patch(done)
                            symbols.close(current.mark, at)
                        }
                    }
                    current.breaks.forEach { out.patch(it) }
                }
                is Statement.Jump -> jump(stmt, loop)
            }
        }
        if (tail != null) tail() else if (body.isNotEmpty()) symbols.close(mark, body.last().span.end - 1)
        symbols.release(mark)
    }

    private fun test(expr: Value, dest: Int): Int {
        var condition = expr
        var inverted = false
        while (condition is Value.Not) {
            condition = condition.operand
            inverted = !inverted
        }
        if (condition is Value.Binary) {
            val opcode = comparisonOpcode(condition.operation)
            if (opcode != null) {
                // Preserve left-to-right effects even for > and >=. Lua skips the next
                // instruction on a mismatch, so emit exactly one adjacent false jump.
                value(condition.left, dest)
                value(condition.right, dest + 1)
                return comparisonJump(condition.operation, opcode, dest, condition.span.start, inverted)
            }
        }
        value(expr, dest)
        out.abc(expr.span.start, OP_TEST, dest)
        return out.jump(expr.span.start)
    }

    private fun value(expr: Value, dest: Int) {
        val at = expr.span.start
        out.reserve(dest + 1, at)
        fun unary(op: Int, operand: Value) {
            value(operand, dest)
            out.abc(at, op, dest, dest)
        }
        when (expr) {
            is Value.Constant -> out.load(expr, dest)
            is Value.Read -> symbols.read(expr.symbol, dest, at)
            is Value.Environment -> out.abc(at, OP_GETUPVAL, dest, 0)
            is Value.Host -> {
                out.abc(at, OP_GETUPVAL, dest, 0)
                tables.get(expr.name, dest, dest, dest + 1, at)
            }
            is Value.Lambda -> function(expr.parameters, expr.captures, expr.body, expr.span, expr.async, expr.variadic, dest)
            is Value.Multiple -> calls.emit(expr, dest, 1)
            is Value.TableValue -> tables.construct(expr, dest)
            is Value.MemberRead, is Value.IndexRead, is Value.SafeRead -> tables.read(expr, dest)
            is Value.Negate -> {
                val n = integer(expr)
                if (n == null || !out.loadInteger(n, dest, at)) unary(OP_UNM, expr.operand)
            }
            is Value.Not -> unary(OP_NOT, expr.operand)
            is Value.BitNot -> unary(OP_BNOT, expr.operand)
            is Value.Length -> unary(OP_LEN, expr.operand)
            is Value.Binary -> binary(expr, dest)
            is Value.Branch -> {
                val skip = test(expr.test, dest)
                value(expr.yes, dest)
                val end = out.jump(at)
                out.patch(skip)
                value(expr.no, dest)
                out.patch(end)
            }
            is Value.Match -> {
                value(expr.selector, dest)
                val exits = mutableListOf<Int>()
                for (arm in expr.arms) {
                    val matches = arm.labels.map { label ->
                        value(label, dest + 1)
                        out.abc(label.span.start, OP_EQ, dest, dest + 1, k = 1)
                        out.jump(label.span.start)
                    }
                    val skip = if (matches.isEmpty()) null else out.jump(at)
                    matches.forEach { out.patch(it) }
                    value(arm.result, dest)
                    if (skip != null) {
                        exits.add(out.jump(at))
                        out.patch(skip)
                    }
                }
                exits.forEach { out.patch(it) }
            }
            is Value.Coalesce -> {
                value(expr.left, dest)
                out.reserve(dest + 2, at)
                out.abc(at, OP_LOADNIL, dest + 1)
                out.abc(at, OP_EQ, dest, dest + 1)
                val done = out.jump(at)
                value(expr.right, dest)
                out.patch(done)
            }
            is Value.Interpolate -> {
                // Keep all operands until the final CONCAT, matching Lua's
                // right-associative concatenation and left-to-right evaluation.
                val count = expr.fragments.size + expr.holes.size
                out.reserve(dest + count, at)
                for ((i, fragment) in expr.fragments.withIndex()) {
                    val slot = dest + 2 * i
                    // The front end only strips doubled braces. Decode Lua byte
                    // escapes exactly once using the regular literal loader.
                    out.load(Value.Constant("\"$fragment\"", ValueKind.STRING, expr.span), slot)
                    val hole = expr.holes.getOrNull(i) ?: break
                    value(Value.Host("tostring", hole.span), slot + 1)
                    value(hole, slot + 2)
                    out.abc(hole.span.start, OP_CALL, slot + 1, 2, 2)
                }
                if (count > 1) out.abc(at, OP_CONCAT, dest, count)
            }
        }
    }

    private fun integer(v: Value): Long? {
        val literal = (if (v is Value.Negate) v.operand else v) as? Value.Constant ?: return null
        if (literal.kind != ValueKind.INTEGER) return null
        val n = literal.spelling.toLong()
        return if (v is Value.Negate) -n else n
    }

    // Read existing registers only if no intervening operation could mutate
    // either operand. The arithmetic instruction writes A only on success;
    // its paired fallback still sees the original operands even when A == B.
    private fun registerArithmetic(expr: Value.Binary, dest: Int): Boolean {
        val (opcode, event) = operators[expr.operation] ?: return false
        val left = (expr.left as? Value.Read)?.let { symbols.register(it.symbol) }
        val right = (expr.right as? Value.Read)?.let { symbols.register(it.symbol) }
        val at = expr.span.start
        if (left != null && right != null) {
            out.abc(at, opcode, dest, left, right)
            out.abc(at, OP_MMBIN, left, right, event)
            return true
        }
        if (opcode != OP_ADD && opcode != OP_SUB) return false
        val flipped = left == null
        if (flipped && opcode != OP_ADD) return false
        val register = left ?: right ?: return false
        val n = integer(if (flipped) expr.left else expr.right) ?: return false
        if (n < -OFFSET_sC || n > MAXARG_C - OFFSET_sC) return false
        // x - 0 differs from x + 0 for negative floating zero. In all other
        // cases SUB still needs the original literal and __sub on a miss.
        if (opcode == OP_SUB && (n == 0L || -n < -OFFSET_sC)) return false
        val immediate = if (opcode == OP_SUB) -n.toInt() else n.toInt()
        out.abc(at, OP_ADDI, dest, register, int2sC(immediate))
        out.abc(at, OP_MMBINI, register, int2sC(n.toInt()), event, if (flipped) 1 else 0)
        return true
    }

    private fun binary(expr: Value.Binary, dest: Int) {
        if (registerArithmetic(expr, dest)) return
        val at = expr.span.start
        val op = expr.operation
        value(expr.left, dest)
        if (op == "and" || op == "or") {
            out.abc(at, OP_TEST, dest, k = if (op == "or") 1 else 0)
            val done = out.jump(at)
            value(expr.right, dest)
            out.patch(done)
            return
        }
        value(expr.right, dest + 1)
        operation(op, dest, at)
    }

    private fun operation(op: String, dest: Int, at: Int) {
        if (op == "..") {
            out.abc(at, OP_CONCAT, dest, 2)
            return
        }
        val arithmetic = operators[op]
        if (arithmetic != null) {
            // VM arithmetic skips the immediately following metamethod instruction on success.
            out.abc(at, arithmetic.first, dest, dest, dest + 1)
            out.abc(at, OP_MMBIN, dest, dest + 1, arithmetic.second)
            return
        }
        val compare = comparisonOpcode(op) ?: out.reject(at, "Unsupported operator $op")
        val yes = comparisonJump(op, compare, dest, at, true)
        out.abc(at, OP_LFALSESKIP, dest)
        out.patch(yes)
        out.abc(at, OP_LOADTRUE, dest)
    }

    private fun comparisonOpcode(op: String): Int? = when (op) {
        "==", "~=" -> OP_EQ
        "<", ">" -> OP_LT
        "<=", ">=" -> OP_LE
        else -> null
    }

    private fun comparisonJump(op: String, opcode: Int, dest: Int, at: Int, jumpIfTrue: Boolean): Int {
        val swap = op.startsWith('>')
        out.abc(at, opcode, if (swap) dest + 1 else dest, if (swap) dest else dest + 1,
            k = if (jumpIfTrue != (op == "~=")) 1 else 0)
        return out.jump(at)
    }

    private companion object {
        val operators = mapOf(
            "+" to (OP_ADD to TM_ADD), "-" to (OP_SUB to TM_SUB), "*" to (OP_MUL to TM_MUL),
            "/" to (OP_DIV to TM_DIV), "//" to (OP_IDIV to TM_IDIV), "%" to (OP_MOD to TM_MOD),
            "^" to (OP_POW to TM_POW), "&" to (OP_BAND to TM_BAND), "|" to (OP_BOR to TM_BOR),
            "~" to (OP_BXOR to TM_BXOR), "<<" to (OP_SHL to TM_SHL), ">>" to (OP_SHR to TM_SHR)
        )
    }
}
