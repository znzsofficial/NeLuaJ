package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource.Token

/** A completion-only snapshot. Missing delimiters are zero-width tokens at the caret.
 * No recovered snapshot is used for diagnostics, formatting or module exports. */
internal class LuaCompletionSyntax private constructor(
    val tokens: List<Token>, val scopes: LuaScopes, val missing: List<MissingEnd>
) {
    data class MissingEnd(val opener: Int, val expected: String)

    companion object {
        private val boundaries = setOf(";", "end", "else", "elseif", "catch", "finally", "until")
        private val delimiters = mapOf("(" to ")", "[" to "]", "{" to "}")

        // Model a pending method call without re-lexing or shifting later UTF-16 offsets.
        // A synthetic close must never count as a completed call for argument inference.
        fun pendingCall(tokens: List<Token>, member: Int): List<Token> {
            val last = tokens[member]
            fun symbol(text: String) = Token(text, "symbol", last.line, last.column + last.end - last.start,
                start = last.end, end = last.end)
            return tokens.toMutableList().apply { addAll(member + 1, listOf(symbol("("), symbol(")"))) }
        }

        fun parse(tokens: List<Token>, eof: Boolean, caret: Int = -1): LuaCompletionSyntax {
            try {
                return LuaCompletionSyntax(tokens, LuaScopes(tokens, completion = true), emptyList())
            } catch (open: LuaScopeIndex.Unclosed) {
                if (eof) return recover(tokens, tokens.size, open, true)
            } catch (bad: IllegalStateException) {
                // An existing block end may meet an unclosed call before EOF.
                if (eof) throw bad
            }
            // A newline alone may continue an expression. Never discard trailing
            // statements or synthesize a scope boundary before later mutations.
            val split = tokens.indexOfFirst { it.start >= caret && it.end > it.start }
            check(split > 0 && tokens[split - 1].end <= caret && tokens[split].text in boundaries)
            try {
                LuaScopes(tokens.subList(0, split))
            } catch (open: LuaScopeIndex.Unclosed) {
                return recover(tokens, split, open, false)
            }
            error("No missing delimiter at caret")
        }

        // Raw NeLua annotations can prevent lexical binding. Pair delimiters before
        // projecting those annotations away, without requiring a successful rebind.
        fun missingAtEnd(tokens: List<Token>): List<MissingEnd> = try {
            LuaScopeIndex(tokens, pairingOnly = true)
            emptyList()
        } catch (open: LuaScopeIndex.Unclosed) {
            endings(tokens, open, true)
        }

        private fun endings(tokens: List<Token>, open: LuaScopeIndex.Unclosed, eof: Boolean): List<MissingEnd> {
            val ends = mutableListOf<MissingEnd>()
            for (index in open.starts.asReversed()) {
                val word = tokens[index].text
                if (!eof && word !in delimiters) break
                if (ends.size == 8) throw open
                val close = delimiters[word] ?: when (word) {
                    "function", "local", "do", "if", "try", "while", "for", "switch", "when" -> "end"
                    else -> throw open // repeat requires an actual until condition
                }
                ends.add(MissingEnd(index, close))
            }
            if (ends.isEmpty()) throw open
            return ends
        }

        private fun recover(tokens: List<Token>, split: Int, open: LuaScopeIndex.Unclosed,
                            eof: Boolean): LuaCompletionSyntax {
            val ends = endings(tokens, open, eof)
            val last = tokens[split - 1]
            val extended = tokens.toMutableList()
            extended.addAll(split, ends.map {
                Token(it.expected, if (it.expected == "end") "name" else "symbol",
                    last.line, last.column + last.end - last.start, start = last.end, end = last.end)
            })
            return LuaCompletionSyntax(extended, LuaScopes(extended, completion = true), ends)
        }
    }
}
