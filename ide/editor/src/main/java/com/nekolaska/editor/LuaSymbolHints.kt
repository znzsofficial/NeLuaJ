package com.nekolaska.editor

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
}
