package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource.Token
import com.nekolaska.editor.LuaAst.*
import java.lang.ref.WeakReference

/** Syntax only. Even when statements survive an edit, all bindings, offsets
 * and project facts are resolved against the new tokens. */
internal class LuaAstSnapshot private constructor(
    private val tokens: List<Token>, val tree: Block
) {
    val index by lazy(LazyThreadSafetyMode.PUBLICATION) { LuaAstIndex(tree) }
    val names: Names? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (incomplete) null else try {
            Bindings(tokens.size).also { LuaAstBindings.visit(tokens, tree, it::bind) }
        } catch (_: IllegalStateException) {
            null
        } catch (_: StackOverflowError) {
            null
        }
    }

    fun visitNames(onName: (Int, Int, Boolean) -> Unit): Boolean {
        val bindings = names ?: return false
        bindings.visit(onName)
        return true
    }

    val incomplete get() = tree.statements.lastOrNull() is LuaAst.Error

    /** One complete name map per parse. Never expose the arrays, or publish
     * partially collected identities if a binding is unsupported. */
    interface Names {
        operator fun get(i: Int): Int
        fun visit(action: (Int, Int, Boolean) -> Unit)
    }

    private class Bindings(size: Int) : Names {
        override fun get(i: Int) = owners[i]
        private val owners = IntArray(size) { -2 }
        private val captures = BooleanArray(size)

        fun bind(i: Int, id: Int, captured: Boolean) {
            owners[i] = id
            captures[i] = captured
        }

        override fun visit(action: (Int, Int, Boolean) -> Unit) {
            for (i in owners.indices) if (owners[i] != -2) action(i, owners[i], captures[i])
        }
    }

    companion object {
        // These words cannot continue the preceding expression or start a
        // suffix. Reuse a prefix only when the next statement's keyword itself
        // is unchanged. A bare line break never serves as a separator.
        private val restart = setOf("local", "return", "if", "while", "for", "repeat", "try", "switch")
        @Volatile private var latest = WeakReference<LuaAstSnapshot>(null)

        fun read(tokens: List<Token>, completion: Boolean = false): LuaAstSnapshot? {
            if (tokens.size > LuaBufferTokens.MAX_TOKENS) return null
            val strict = if (tokens is LuaBufferTokens) tokens.session.syntax else strict(tokens)
            if (strict != null || !completion) return strict
            return LuaAstParser.recover(tokens)?.let { LuaAstSnapshot(tokens, it) }
        }

        internal fun strict(tokens: List<Token>): LuaAstSnapshot? {
            // Only LuaBufferTokens guarantees that the backing list cannot be
            // mutated. Module files and caret-specific copies stay query-local.
            val cacheable = tokens is LuaBufferTokens
            val old = if (cacheable) latest.get() else null
            if (old != null && old.tokens === tokens) return old
            val root = old?.reparse(tokens) ?: LuaAstParser.parse(tokens)
            if (root == null) return null
            return LuaAstSnapshot(tokens, root).also {
                if (cacheable && !it.incomplete) latest = WeakReference(it)
            }
        }
    }

    // Split only at an established top-level boundary. The right edge must
    // remain an explicit separator outside the newly parsed statement.
    private fun reparse(next: List<Token>): Block? {
        fun same(i: Int): Boolean {
            val a = tokens[i]
            val b = next[i]
            if (a.text != b.text || a.kind != b.kind) return false
            // Whitespace can split a compound operator without changing tokens.
            return i == 0 || b.kind != "symbol" || tokens[i - 1].kind != "symbol" ||
                (tokens[i - 1].end == a.start) == (next[i - 1].end == b.start)
        }
        val size = minOf(tokens.size, next.size)
        var first = 0
        while (first < size && same(first)) first++
        if (first == size && tokens.size == next.size) return tree
        val statements = tree.statements
        var from = 0
        var prefix = 0
        for ((i, statement) in statements.withIndex()) {
            if (statement.stop >= first || statement is Return) break
            val nextWord = tokens[statement.stop].text
            if (nextWord == ";" || nextWord in restart) {
                from = statement.stop + if (nextWord == ";") 1 else 0
                prefix = i + 1
            }
        }

        // A shifted suffix needs new absolute token indices. Reparse it instead
        // of changing nodes that may still be in use on another worker.
        var stop = next.size
        var suffix = statements.size
        if (tokens.size == next.size) {
            var changed = size - 1
            while (changed > first && same(changed)) changed--
            for (i in prefix until statements.lastIndex) {
                val boundary = statements[i].stop
                if (boundary > changed && tokens[boundary].text == ";") {
                    stop = boundary + 1
                    suffix = i + 1
                    break
                }
            }
        }
        if (prefix == 0 && suffix == statements.size) return null
        val middle = LuaAstParser.parse(next, from, stop)
        val last = middle?.statements?.lastOrNull()
        // A lambda may take ownership of the old semicolon. A return may
        // terminate the block. Keep the safe prefix and reparse through EOF.
        val joined = if (suffix < statements.size && (middle == null || last is Return || last?.stop == stop)) {
            if (prefix == 0) return null
            val tail = LuaAstParser.parse(next, from, next.size) ?: return null
            statements.take(prefix) + tail.statements
        } else {
            if (middle == null) return null
            statements.take(prefix) + middle.statements + statements.drop(suffix)
        }
        return Block(0, next.size, joined)
    }
}
