package com.nekolaska.compiler

import com.nekolaska.editor.LuaLocalLowering.Status
import org.luajvm.compiler.Lexer
import org.luajvm.compiler.Opcodes.*
import org.luajvm.core.*
import org.luajvm.vm.LuaChunk

/** One Lua 5.5 prototype. All offsets entering this class refer to the original source. */
internal class VmCode private constructor(
    private val name: LuaString, private val lines: IntArray, val numParams: Int,
    private val variadic: Boolean, private val upvalues: Array<Prototype.Upvaldesc>,
    private val startLine: Int, private val endLine: Int, val debug: VmDebugLocals?
) {
    constructor(name: String, source: String, debug: VmDebugLocals? = null) :
        this(LuaString.newStr("@$name"), IntArray(source.length + 1), 0, true,
            arrayOf(Prototype.Upvaldesc(Lexer.ENVN, 0, true, 0)), 0, 0, debug) {
        var line = 1
        var i = 0
        while (i < source.length) {
            lines[i] = line
            val c = source[i++]
            if (c == '\r' || c == '\n') {
                if (i < source.length && source[i] != c && (source[i] == '\r' || source[i] == '\n'))
                    lines[i++] = line
                line++
            }
        }
        lines[i] = line
    }


    private val code = ArrayList<Int>()
    private val deltas = ArrayList<Int>()
    private val anchors = ArrayList<Int>()
    private val pool = ArrayList<LuaValue>()
    private val indices = hashMapOf<String, Int>()
    // Source spellings cache decoding; LuaString keys merge equal byte sequences
    // across fields, quoted/escaped literals and long brackets without UTF-8 loss.
    private val strings = hashMapOf<LuaString, Int>()
    private var previous = startLine
    private var high = 2
    val pc get() = code.size

    private val children = ArrayList<Prototype>()

    fun child(span: Span, params: Int, varargs: Boolean, captures: Array<Prototype.Upvaldesc>): VmCode {
        if (captures.size > 255 || children.size > MAXARG_Bx)
            reject(span.start, "Closure limit", Status.LIMIT)
        return VmCode(name, lines, params, varargs, captures, lines[span.start], lines[span.end - 1], debug?.child())
    }

    fun closure(at: Int, dest: Int, child: VmCode, captures: Array<Prototype.Upvaldesc> = child.upvalues) {
        if (captures.size > 255) reject(at, "Closure limit", Status.LIMIT)
        emit(CREATE_ABx(OP_CLOSURE, dest, children.size), at)
        children.add(child.prototype(captures))
    }

    fun begin(at: Int) {
        reserve(numParams, at)
        if (variadic) abc(at, OP_VARARGPREP, 0)
    }

    /** Preserve the original argument count (including B=0 for an open list).
     * In a tail call C restores the caller's variadic frame, not a result count. */
    fun tailCall(at: Int, base: Int, close: Boolean) {
        val call = code.last()
        if (GET_OPCODE(call) != OP_CALL || GETARG_A(call) != base || GETARG_C(call) != 0)
            reject(at, "Expected an open call at the return base")
        code[code.lastIndex] = CREATE_ABC(OP_TAILCALL, base, GETARG_B(call),
            if (variadic) numParams + 1 else 0, if (close) 1 else 0)
    }

    fun exit(at: Int, base: Int, count: Int, close: Boolean) {
        abc(at, OP_RETURN, base, count + 1, if (variadic) numParams + 1 else 0, if (close) 1 else 0)
    }

    fun reject(at: Int, reason: String, status: Status = Status.UNSUPPORTED): Nothing =
        throw DirectBytecode.Rejected(status, lines[at], reason)

    fun reserve(count: Int, at: Int) {
        if (count >= MAX_FSTACK) reject(at, "Too many registers", Status.LIMIT)
        high = maxOf(count, high)
    }

    private fun emit(instruction: Int, at: Int) {
        if (pc >= 131072) reject(at, "Instruction limit", Status.LIMIT)
        val line = lines[at]
        val delta = line - previous
        // LuaDebug searches a checkpoint at least every 128 instructions.
        if (pc % 128 == 0 || delta !in -127..127) {
            anchors.add(pc)
            anchors.add(line)
            deltas.add(0x80)
        } else deltas.add(delta and 255)
        previous = line
        code.add(instruction)
    }

    fun abc(at: Int, op: Int, a: Int, b: Int = 0, c: Int = 0, k: Int = 0) {
        if (a !in 0..MAXARG_A || b !in 0..MAXARG_B || c !in 0..MAXARG_C || k !in 0..1)
            reject(at, "Instruction operand limit", Status.LIMIT)
        emit(CREATE_ABC(op, a, b, c, k), at)
    }

    fun raw(at: Int, instruction: Int) = emit(instruction, at)

    private fun addConstant(value: LuaValue, at: Int): Int {
        if (pool.size > MAXARG_Bx) reject(at, "Constant limit", Status.LIMIT)
        pool.add(value)
        return pool.lastIndex
    }

    private fun intern(value: LuaString, at: Int) = strings.getOrPut(value) { addConstant(value, at) }

    private fun stringIndex(name: String, at: Int): Int =
        indices.getOrPut("\u0000$name") { intern(LuaString.newStr(name), at) }

    private fun literalIndex(literal: Value.Constant): Int = indices.getOrPut(literal.spelling) {
        val at = literal.span.start
        val value = if (literal.kind == ValueKind.INTEGER) LuaInteger.valueOf(literal.spelling.toLong())
            else decode(literal.spelling, at)
        if (value is LuaString) intern(value, at) else addConstant(value, at)
    }

    fun string(name: String, dest: Int, at: Int) {
        reserve(dest + 1, at)
        emit(CREATE_ABx(OP_LOADK, dest, stringIndex(name, at)), at)
    }

    // GETFIELD and SETFIELD require a short-string tag and an 8-bit
    // constant index. Let the runtime classify UTF-8 names, including non-ASCII.
    private fun fieldIndex(index: Int): Int? =
        index.takeIf { it <= minOf(MAXARG_B, MAXARG_C) && pool[it].tt_ == LuaValue.LUA_VSHRSTR }

    fun field(name: String, at: Int): Int? = fieldIndex(stringIndex(name, at))
    fun field(literal: Value.Constant): Int? = fieldIndex(literalIndex(literal))

    fun jump(at: Int): Int {
        val site = pc
        emit(CREATE_sJ(OP_JMP, 0, 0), at)
        return site
    }

    fun patch(site: Int, target: Int = pc) {
        // The instruction budget is smaller than the signed jump range.
        code[site] = SETARG_sJ(code[site], target - site - 1)
    }

    fun iteratorStart(at: Int, base: Int, variables: Int): Int {
        // TFORCALL places the iterator, state and control at base+3..5.
        reserve(base + 3 + maxOf(3, variables), at)
        val prep = pc
        emit(CREATE_ABx(OP_TFORPREP, base, 0), at)
        return prep
    }

    fun iteratorEnd(at: Int, prep: Int, variables: Int) {
        val base = GETARG_A(code[prep])
        // PREP targets CALL, LOOP targets the first instruction after PREP.
        val back = pc + 1 - prep
        if (back > MAXARG_Bx) reject(at, "Iterator loop too long", Status.LIMIT)
        code[prep] = SETARG_Bx(code[prep], pc - prep - 1)
        abc(at, OP_TFORCALL, base, c = variables)
        emit(CREATE_ABx(OP_TFORLOOP, base, back), at)
    }

    fun forStart(at: Int, base: Int): Int {
        val prep = pc
        emit(CREATE_ABx(OP_FORPREP, base, 0), at)
        return prep
    }

    fun forEnd(at: Int, prep: Int) {
        val distance = pc - prep
        if (distance > MAXARG_Bx) reject(at, "Loop too long", Status.LIMIT)
        code[prep] = SETARG_Bx(code[prep], distance - 1)
        emit(CREATE_ABx(OP_FORLOOP, GETARG_A(code[prep]), distance), at)
    }

    fun loadInteger(n: Long, dest: Int, at: Int): Boolean {
        if (n < -OFFSET_sBx || n > MAXARG_Bx - OFFSET_sBx) return false
        emit(CREATE_ABx(OP_LOADI, dest, n.toInt() + OFFSET_sBx), at)
        return true
    }

    fun load(literal: Value.Constant, dest: Int) {
        val at = literal.span.start
        val text = literal.spelling
        when (literal.kind) {
            ValueKind.NIL -> abc(at, OP_LOADNIL, dest)
            ValueKind.BOOLEAN -> abc(at, if (text == "true") OP_LOADTRUE else OP_LOADFALSE, dest)
            else -> {
                if (literal.kind == ValueKind.INTEGER && loadInteger(text.toLong(), dest, at)) return
                emit(CREATE_ABx(OP_LOADK, dest, literalIndex(literal)), at)
            }
        }
    }

    // Decode just one token using the VM's exact byte escapes and float rounding.
    private fun decode(text: String, at: Int): LuaValue {
        val bytes = text.toByteArray()
        val lexer = Lexer(bytes, 0, bytes.size, false, "@constant", true)
        try {
            lexer.nextToken()
            return when (lexer.t.token) {
                Lexer.TK_STRING -> lexer.t.ts
                Lexer.TK_FLT -> LuaFloat.valueOf(lexer.t.r)
                else -> reject(at, "Unsupported constant")
            }
        } catch (_: LuaError) {
            reject(at, "Invalid literal", Status.REJECTED)
        }
    }

    fun dump(): ByteArray = LuaChunk.dump(prototype(), false)

    private fun prototype(captures: Array<Prototype.Upvaldesc> = upvalues): Prototype {
        val proto = Prototype()
        if (variadic) proto.setVararg()
        proto.numparams = numParams
        proto.linedefined = startLine
        proto.lastlinedefined = endLine
        proto.source = name
        proto.upvalues = captures
        proto.sizeupvalues = captures.size
        proto.p = children.toTypedArray()
        proto.sizep = children.size
        proto.maxstacksize = high
        proto.k = pool.toTypedArray()
        proto.sizek = pool.size
        proto.code = code.toIntArray()
        proto.sizecode = pc
        proto.lineinfo = deltas.toIntArray()
        proto.sizelineinfo = pc
        proto.abslineinfo = anchors.toIntArray()
        proto.sizeabslineinfo = anchors.size / 2
        debug?.finish(proto)
        return proto
    }
}
