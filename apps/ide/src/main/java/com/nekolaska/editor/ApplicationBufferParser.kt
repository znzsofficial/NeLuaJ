package com.nekolaska.editor

import com.nekolaska.language.NeLuaSource

/** Plain modules use the same APPLICATION dialect as the project snapshot.
 * NeLua header files already share ModernHighlight's typed AST with WorkbenchCheck. */
internal object BufferParser {
    const val ENGINE = "NeLua"
    fun check(text: String): LuaSyntax.Result {
        val lowered = LuaLocalLowering.lower(text, LuaLocalLowering.Dialect.APPLICATION)
        if (lowered.code != null) return LuaSyntax.Result(LuaSyntax.Status.OK, 0, "")
        val issue = lowered.issue ?: return LuaSyntax.Result(LuaSyntax.Status.UNAVAILABLE, 0, "")
        return LuaSyntax.Result(LuaSyntax.Status.ERROR, NeLuaSource.line(text, issue.offset),
            issue.message.take(500), issue.offset)
    }
}
