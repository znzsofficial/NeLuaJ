package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
import com.nekolaska.layout.LayoutSource.Token
import com.nekolaska.language.LuaToken
import java.lang.ref.WeakReference

/** One immutable lexical snapshot. Content equality is the entire key: no caret,
 * path, bindings, recovered delimiters or disk state enter this cache. Concurrent
 * misses may duplicate work but never share mutable scopes or block the UI. */
internal class LuaBufferTokens private constructor(
    private val source: String, private val tokens: List<Token>
) : AbstractList<Token>(), RandomAccess {
    val session = LuaAnalysisSession(source, this)
    override val size get() = tokens.size
    override fun get(index: Int) = tokens[index]

    companion object {
        const val MAX_UNITS = 128 * 1024
        const val MAX_TOKENS = LuaToken.MAX_TOKENS

        @Volatile private var last = WeakReference<LuaBufferTokens>(null)

        fun read(source: String): List<Token> {
            if (source.length > MAX_UNITS) return LayoutSource.sourceTokens(source)
            last.get()?.let { if (it.source == source) return it }
            val tokens = LayoutSource.sourceTokens(source)
            if (tokens.size > MAX_TOKENS) return tokens
            return LuaBufferTokens(source, tokens).also { last = WeakReference(it) }
        }
    }
}
