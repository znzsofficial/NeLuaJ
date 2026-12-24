package com.nekolaska.compiler

import org.luajvm.compiler.Opcodes.*

/** dest is the first free register. Keep pending list values directly above
 * the table while keyed fields use scratch registers beyond that prefix. */
internal class VmTables(
    private val out: VmCode,
    private val symbols: VmBindings,
    private val value: (Value, Int) -> Unit,
    private val open: (Value, Int) -> Unit
) {
    fun get(name: String, receiver: Int, dest: Int, scratch: Int, at: Int) {
        val field = out.field(name, at)
        if (field != null) out.abc(at, OP_GETFIELD, dest, receiver, field)
        else {
            out.string(name, scratch, at)
            out.abc(at, OP_GETTABLE, dest, receiver, scratch)
        }
    }

    // GETI/SETI encode an unsigned byte, not an arbitrary integral Lua number.
    // Leave floats as values: __index and __newindex can observe their number type.
    class Key(val getOp: Int, val setOp: Int, val operand: Int)

    private fun namedKey(name: String, at: Int) = out.field(name, at)?.let { Key(OP_GETFIELD, OP_SETFIELD, it) }

    private fun immediate(expr: Value): Key? {
        if (expr !is Value.Constant) return null
        return when (expr.kind) {
            ValueKind.STRING -> out.field(expr)?.let { Key(OP_GETFIELD, OP_SETFIELD, it) }
            ValueKind.INTEGER -> expr.spelling.toIntOrNull()?.takeIf { it in 0..minOf(MAXARG_B, MAXARG_C) }
                ?.let { Key(OP_GETI, OP_SETI, it) }
            else -> null
        }
    }

    /** Freeze the receiver before any later target or RHS can replace it.
     * Only computed or unencodable keys consume a second register. */
    class Address(val receiver: Int, val key: Key?) {
        val next get() = receiver + if (key == null) 2 else 1
    }

    fun address(target: Destination, base: Int, at: Int): Address {
        when (target) {
            is Destination.MemberSlot -> {
                value(target.receiver, base)
                val field = namedKey(target.name, at)
                if (field == null) out.string(target.name, base + 1, at)
                return Address(base, field)
            }
            is Destination.IndexSlot -> {
                value(target.receiver, base)
                val key = immediate(target.key)
                if (key == null) value(target.key, base + 1)
                return Address(base, key)
            }
            is Destination.Slot -> out.reject(at, "Expected a table destination")
        }
    }

    fun read(address: Address, dest: Int, at: Int) {
        if (address.key != null) out.abc(at, address.key.getOp, dest, address.receiver, address.key.operand)
        else out.abc(at, OP_GETTABLE, dest, address.receiver, address.receiver + 1)
    }

    fun write(address: Address, src: Int, at: Int) {
        if (address.key != null) out.abc(at, address.key.setOp, address.receiver, address.key.operand, src)
        else out.abc(at, OP_SETTABLE, address.receiver, address.receiver + 1, src)
    }

    /** Reserve the binding prefix first. Parent reads must remain available
     * for their later siblings, including reads that have no binding. */
    fun destructure(stmt: Statement.Destructure, base: Int) {
        val root = base + stmt.symbols.size
        out.reserve(root + 1 + stmt.reads.size, stmt.span.start)
        value(stmt.source, root)
        stmt.reads.forEachIndexed { i, read ->
            val at = read.span.start
            val receiver = read.parent?.let { root + 1 + it } ?: root
            val slot = root + 1 + i
            val index = read.key.toIntOrNull()
            if (index == null) get(read.key, receiver, slot, slot, at)
            else if (index in 0..MAXARG_C) out.abc(at, OP_GETI, slot, receiver, index)
            else {
                out.load(Value.Constant(index.toString(), ValueKind.INTEGER, read.span), slot)
                out.abc(at, OP_GETTABLE, slot, receiver, slot)
            }
            read.binding?.let { out.abc(at, OP_MOVE, base + it, slot) }
        }
    }

    private fun local(expr: Value): Int? = (expr as? Value.Read)?.let { symbols.register(it.symbol) }

    // Borrow a lexical register only for an immediate read. If the key can
    // re-enter Lua, freeze the receiver first. Assignment addresses always
    // need their own snapshot because other targets and the RHS run later.
    private fun receiver(expr: Value, dest: Int, borrow: Boolean = true): Int {
        if (borrow) local(expr)?.let { return it }
        value(expr, dest)
        return dest
    }

    fun read(expr: Value, dest: Int) {
        val at = expr.span.start
        when (expr) {
            is Value.MemberRead -> {
                val base = receiver(expr.receiver, dest)
                get(expr.name, base, dest, if (base == dest) dest + 1 else dest, at)
            }
            is Value.IndexRead -> {
                val base = receiver(expr.receiver, dest, expr.key is Value.Constant || expr.key is Value.Read)
                val key = immediate(expr.key)
                if (key != null) out.abc(at, key.getOp, dest, base, key.operand)
                else {
                    val index = local(expr.key) ?: run {
                        val scratch = if (base == dest) dest + 1 else dest
                        value(expr.key, scratch)
                        scratch
                    }
                    out.abc(at, OP_GETTABLE, dest, base, index)
                }
            }
            is Value.SafeRead -> {
                val base = receiver(expr.receiver, dest)
                // When borrowing, the nil comparison also initializes the
                // result on the skipped edge. Never overwrite the borrowed slot.
                val index = if (base == dest) dest + 1 else dest
                out.reserve(index + 1, at)
                out.abc(at, OP_LOADNIL, index)
                out.abc(at, OP_EQ, base, index, k = 1)
                val skip = out.jump(at)
                get(expr.name, base, dest, index, at)
                out.patch(skip)
            }
            else -> out.reject(at, "Expected a table read")
        }
    }

    // NEWTABLE always consumes an EXTRAARG. SETLIST consumes one only if
    // the zero-based array offset overflows vC.
    private fun listInstruction(at: Int, op: Int, dest: Int, b: Int, size: Int) {
        val high = size / (MAXARG_vC + 1)
        out.raw(at, CREATE_vABCk(op, dest, b, size and MAXARG_vC, if (high == 0) 0 else 1))
        if (op == OP_NEWTABLE || high != 0) out.raw(at, CREATE_Ax(OP_EXTRAARG, high))
    }

    fun construct(expr: Value.TableValue, dest: Int) {
        val at = expr.span.start
        out.reserve(dest + 1, at)
        val fields = expr.entries
        val keyed = fields.count { it.name != null || it.key != null }
        val tail = fields.lastOrNull()
        val expands = tail != null && tail.name == null && tail.key == null &&
            (tail.value as? Value.Multiple)?.results == Results.OPEN
        val arraySize = fields.size - keyed - (if (expands) 1 else 0)
        val hashBits = if (keyed == 0) 0 else 1 + Int.SIZE_BITS - (keyed - 1).countLeadingZeroBits()
        listInstruction(at, OP_NEWTABLE, dest, hashBits, arraySize)

        // Match Parser.maxtostore. Flushing earlier can reverse which write
        // wins for a computed numeric key overlapping a sequential field.
        val free = MAX_FSTACK - dest - 1
        val batch = when {
            free >= 160 -> free / 5
            free >= 80 -> 10
            else -> 1
        }
        var stored = 0
        var pending = 0
        for ((i, field) in fields.withIndex()) {
            val pos = field.value.span.start
            val next = dest + 1 + pending
            val name = field.name
            val computed = field.key
            val key = if (name != null) namedKey(name, pos) else computed?.let(::immediate)
            if (key != null) {
                value(field.value, next)
                out.abc(pos, key.setOp, dest, key.operand, next)
            } else if (name != null || computed != null) {
                if (name != null) out.string(name, next, pos) else value(requireNotNull(computed), next)
                value(field.value, next + 1)
                out.abc(pos, OP_SETTABLE, dest, next, next + 1)
            } else if (expands && i == fields.lastIndex) {
                out.reserve(next + 1, pos)
                open(field.value, next)
                // B=0 consumes all pending slots plus the open tuple up to L.top.
                listInstruction(pos, OP_SETLIST, dest, 0, stored)
                return
            } else {
                value(field.value, next)
                pending++
                if (pending == batch) {
                    listInstruction(pos, OP_SETLIST, dest, pending, stored)
                    stored += pending
                    pending = 0
                }
            }
        }
        if (pending != 0) listInstruction(fields.last().value.span.start, OP_SETLIST, dest, pending, stored)
    }
}
