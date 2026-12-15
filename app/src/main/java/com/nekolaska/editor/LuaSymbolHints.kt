package com.nekolaska.editor

import org.luaj.LuaTable
import org.luaj.LuaValue

/** Read-only Sora rows. No filesystem lookup, partial binding or literal preview. */
object LuaSymbolHints {
    internal fun lookup(text: String, caret: Int): LuaLocalSymbols.Info? {
        if (caret !in 0..text.length) return null
        return try {
            val session = LuaAnalysisSession.read(text) ?: return null
            val index = session.tokens.indexOfFirst { it.kind == "name" && caret in it.start..it.end }
            if (index < 0 || session.tokens[index].text.length > 80 || session.syntax?.names == null) return null
            LuaLocalSymbols(session.tokens).info(index)
        } catch (_: RuntimeException) { null }
        catch (_: StackOverflowError) { null }
    }

    @JvmStatic fun describe(text: String, caret: Int): LuaValue {
        val info = lookup(text, caret) ?: return LuaValue.NIL
        val row = LuaTable().apply {
            set("label", info.name)
            set("kind", "local")
            set("role", info.role)
            set("line", info.line)
            info.type?.let { set("type", it) }
            info.source?.let { set("source", it) }
            if (info.editable) set("rename", LuaValue.TRUE)
        }
        return LuaTable().apply { set(1, row) }
    }
}
