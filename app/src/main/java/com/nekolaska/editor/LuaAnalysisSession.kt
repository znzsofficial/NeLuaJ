package com.nekolaska.editor

/** Owned by the weak, exact-text buffer entry. No paths, disk state, synthetic
 * closing tokens, UI handles or query budgets may outlive a request here. */
internal class LuaAnalysisSession(source: String, val tokens: LuaBufferTokens) {
    val scopeIndex by lazy { LuaScopeIndex(tokens) }
    val syntax by lazy { LuaAstSnapshot.strict(tokens) }
    val docs by lazy { if ("---@" in source) LuaDocTypes(source, tokens) else null }

    companion object {
        fun read(source: String): LuaAnalysisSession? {
            if (source.length > LuaBufferTokens.MAX_UNITS) return null
            return (LuaBufferTokens.read(source) as? LuaBufferTokens)?.session
        }
    }
}
