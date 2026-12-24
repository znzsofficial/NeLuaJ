package com.nekolaska.compiler

import com.nekolaska.language.LuaToken
import org.luajvm.core.LuaString
import org.luajvm.core.Prototype

/** Lua's dumper stores live ranges in declaration order, not register numbers.
 * Keep one active entry for every bound slot, including hidden loop and cleanup
 * registers. The debugger skips parenthesized names without skipping their slots. */
internal class VmDebugLocals(private val tokens: List<LuaToken>) {
    private val declarations = ArrayList<Prototype.LocVar>()
    private val live = ArrayList<Prototype.LocVar>()

    fun child() = VmDebugLocals(tokens)

    fun name(id: Int): LuaString {
        val token = tokens.getOrNull(tokens.binarySearchBy(id) { it.start })
        val name = when {
            token == null -> "(internal)"
            token.kind == "name" -> token.text
            token.text == "(" -> "self" // implicit method parameter
            token.kind == "string" -> (token.literal as? String)?.substringAfterLast('.') ?: "(import)"
            else -> "(internal)"
        }
        return LuaString.newStr(name)
    }

    fun bind(id: Int?, pc: Int) {
        val variable = Prototype.LocVar().apply {
            varname = if (id != null) name(id) else LuaString.newStr("(internal)")
            startpc = pc
            ridx = live.size
        }
        declarations.add(variable)
        live.add(variable)
    }

    // Recursive names are bound before closure construction but are not
    // observable until the closure (or async wrapper) actually occupies the slot.
    fun initialized(pc: Int) { live.last().startpc = pc }

    fun release(mark: Int, pc: Int) {
        while (live.size > mark) live.removeAt(live.lastIndex).endpc = pc
    }

    fun finish(proto: Prototype) {
        release(0, proto.sizecode)
        proto.locvars = declarations.toTypedArray()
        proto.sizelocvars = declarations.size
    }
}
