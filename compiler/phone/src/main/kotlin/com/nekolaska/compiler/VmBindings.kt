package com.nekolaska.compiler

import org.luajvm.compiler.Lexer
import org.luajvm.compiler.Opcodes.*
import org.luajvm.core.LuaString
import org.luajvm.core.Prototype

/** Each function owns its register prefix. Capture descriptors refer to its
 * immediate parent, forwarding cells even through functions that never read them. */
internal class VmBindings(
    private val out: VmCode, private val metadata: ProgramMetadata, captures: List<Int>,
    private val synthetic: Boolean = false
) {
    private val locals = hashMapOf<Int, Int>()
    private val symbols = mutableListOf<Int?>()
    private val closeSlots = hashSetOf<Int>()
    private val up = captures.withIndex().associateTo(linkedMapOf()) { it.value to it.index + 1 }
    val size get() = symbols.size

    fun bind(id: Int?) {
        out.debug?.bind(id, out.pc)
        if (id != null) locals[id] = size
        symbols.add(id)
    }

    // A hidden to-be-closed value (TFORPREP or TBC) needs the same scope
    // exit instructions as a captured local, even without any closures.
    fun bindClose() {
        closeSlots.add(size)
        bind(null)
    }

    // OP_TAILCALL can close open upvalues, but cannot run __close handlers.
    // Only anonymous slots in closeSlots are TBC, named ones are captures.
    fun hasCleanup(): Boolean = closeSlots.any { symbols[it] == null }

    fun markCaptured(id: Int) {
        locals[id]?.let(closeSlots::add)
    }

    fun release(mark: Int) {
        out.debug?.release(mark, out.pc)
        while (size > mark) {
            closeSlots.remove(symbols.lastIndex)
            symbols.removeAt(symbols.lastIndex)?.let(locals::remove)
        }
    }

    fun captured(mark: Int): Boolean =
        (mark until size).any { it in closeSlots || symbols[it]?.let(metadata::isCaptured) == true }

    fun close(mark: Int, at: Int) {
        if (captured(mark)) out.abc(at, OP_CLOSE, mark)
    }

    // Protected callbacks are introduced after binding. Discover only the cells
    // actually referenced, including those forwarded to nested closures.
    private fun inherited(id: Int, at: Int) = up.getOrPut(id) {
        if (!synthetic) out.reject(at, "Unbound local")
        up.size + 1
    }

    fun resolveCaptures(parent: VmBindings, at: Int): Array<Prototype.Upvaldesc> {
        up.keys.forEach(parent::markCaptured)
        return parent.descriptors(up.keys.toList(), at)
    }

    // Upvalues (including synthetic cleanup captures) must still pass through GET/SETUPVAL.
    fun register(id: Int): Int? = locals[id]

    fun read(id: Int, dest: Int, at: Int) {
        val slot = locals[id]
        if (slot == null) out.abc(at, OP_GETUPVAL, dest, inherited(id, at))
        else out.abc(at, OP_MOVE, dest, slot)
    }

    fun write(id: Int, src: Int, at: Int) {
        val slot = locals[id]
        if (slot == null) out.abc(at, OP_SETUPVAL, src, inherited(id, at))
        else out.abc(at, OP_MOVE, slot, src)
    }

    fun descriptors(ids: List<Int>, at: Int): Array<Prototype.Upvaldesc> {
        // Slot zero is always _ENV, never a user local.
        return Array(ids.size + 1) { index ->
            if (index == 0) Prototype.Upvaldesc(Lexer.ENVN, 0, false, 0)
            else {
                val id = ids[index - 1]
                val local = locals[id]
                Prototype.Upvaldesc(out.debug?.name(id) ?: LuaString.newStr("local@$id"),
                    local ?: inherited(id, at), local != null, 0)
            }
        }
    }
}
