package com.nekolaska.editor

import com.nekolaska.language.NeLuaSource

/** One immutable Sora revision. Never retain Content or project state on a worker. */
class SourceSnapshot @JvmOverloads constructor(
    val path: String, val version: Long, val source: String,
    private val onParse: ((recovery: Boolean) -> Unit)? = null
) {
    val analysis by lazy {
        onParse?.invoke(false)
        NeLuaSource.analyze(source)
    }

    /** UI-owned slot. The same path and version may recur after a tab is reopened. */
    class Slot {
        private var owner: Any? = null
        private var current: SourceSnapshot? = null

        fun capture(document: Any, version: Long, path: String, text: String): SourceSnapshot {
            current?.let {
                if (owner === document && it.version == version && it.path == path && it.source == text) return it
            }
            owner = document
            return SourceSnapshot(path, version, text).also { current = it }
        }

        fun clear() {
            owner = null
            current = null
        }
    }

    internal fun member(caret: Int, stub: Boolean) = sample(caret, caret, if (stub) "_" else "")
    internal fun sample(start: Int, caret: Int, replacement: String, suffix: String = "") =
        Sample(this, start, caret, replacement, suffix)

    /** A single replacement and optional EOF closers, always in UTF-16 units. */
    internal class Sample(val origin: SourceSnapshot, private val start: Int, val caret: Int,
                          private val insertion: String, private val suffix: String) {
        private val original = start == caret && insertion.isEmpty() && suffix.isEmpty()
        val text = if (original) origin.source else origin.source.replaceRange(start, caret, insertion) + suffix
        val end = start + insertion.length
        fun originalOffset(offset: Int): Int {
            require(offset in 0..text.length)
            return when {
                offset < start -> offset
                offset < end -> start
                else -> minOf(origin.source.length, caret + offset - end)
            }
        }
        fun recover(extra: String) = origin.sample(start, caret, insertion + extra, suffix)
        fun append(extra: String) = origin.sample(start, caret, insertion, suffix + extra)
        private val missing by lazy {
            if (text.substring(end).isNotBlank()) emptyList() else try {
                LuaCompletionSyntax.missingAtEnd(LuaBufferTokens.read(text))
            } catch (_: RuntimeException) { emptyList() }
        }
        fun balanced(call: Boolean): Sample? {
            if (missing.isEmpty()) return null
            val probe = if (call) recover("()") else this
            return probe.append("\n" + missing.joinToString(" ") { it.expected })
        }
        val analysis by lazy {
            if (original) origin.analysis else {
                origin.onParse?.invoke(true)
                NeLuaSource.analyze(text)
            }
        }
    }
}
