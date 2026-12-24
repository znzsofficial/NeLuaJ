package com.nekolaska.editor

import com.nekolaska.io.FileMutationEngine

/** UTF-16, end exclusive. Apply a plan only to the exact source revision and selection that produced it. */
object EditorTextTools {
    data class Hit(val start: Int, val end: Int, val index: Int, val count: Int)
    data class Edit(val start: Int, val end: Int, val replacement: String,
                    val anchor: Int, val active: Int, val count: Int)

    private const val LIMIT = FileMutationEngine.MAX_BYTES
    private const val TOO_LARGE = "替换后超过 1.5 MiB UTF-8 保存上限"

    private fun checkSelection(text: String, anchor: Int, active: Int) {
        require(text.length <= LIMIT) { "文本过长" }
        fun valid(i: Int) = i in 0..text.length && (i == 0 || i == text.length ||
            !(text[i - 1] == '\r' && text[i] == '\n' || Character.isSurrogatePair(text[i - 1], text[i])))
        require(valid(anchor) && valid(active)) { "选区已改变，请重新选择" }
    }

    private fun code(text: String, at: Int): Int {
        val c = text.codePointAt(at)
        require(c != 0 && c !in 0xd800..0xdfff) { "无效的 Unicode 文本" }
        return c
    }

    private fun bytes(text: String, from: Int = 0, to: Int = text.length): Int {
        var i = from
        var total = 0
        while (i < to) {
            val c = code(text, i)
            total += when {
                c < 128 -> 1
                c < 2048 -> 2
                c < 65536 -> 3
                else -> 4
            }
            i += Character.charCount(c)
        }
        return total
    }

    fun comment(text: String, anchor: Int, active: Int, style: String): Edit? {
        checkSelection(text, anchor, active)
        var start = minOf(anchor, active)
        var end = maxOf(anchor, active)
        if (start == end) {
            while (start > 0 && text[start - 1] !in "\r\n") start--
            while (end < text.length && text[end] !in "\r\n") end++
        }
        if (start == 0 && text.startsWith('\ufeff')) start++
        if (start >= end) return null
        val part = text.substring(start, end)
        val body = when (style) {
            "lua" -> luaBlock(part)
            "c" -> block(part, "/*", "*/") { "/*" in it || "*/" in it || it.endsWith('/') }
            "xml" -> block(part, "<!--", "-->") { "--" in it || it.endsWith('-') }
            else -> null
        } ?: return null
        require(bytes(text, 0, start) + bytes(body) + bytes(text, end) <= LIMIT) { TOO_LARGE }
        val left = start
        val right = start + body.length
        return if (anchor > active) plan(text, start, end, body, right, left, 1)
            else plan(text, start, end, body, left, right, 1)
    }

    private fun block(part: String, open: String, close: String, unsafe: (String) -> Boolean): String? {
        val unwrap = part.length >= open.length + close.length && part.startsWith(open) && part.endsWith(close)
        val body = if (unwrap) part.substring(open.length, part.length - close.length) else part
        if (unsafe(body)) return null
        return if (unwrap) body else open + body + close
    }

    private fun luaBlock(part: String): String {
        if (part.startsWith("--[")) {
            var i = 3
            while (part.getOrNull(i) == '=') i++
            if (part.getOrNull(i) == '[') {
                val close = "]" + part.substring(3, i) + "]"
                val first = part.indexOf(close, i + 1)
                if (first >= 0 && first + close.length == part.length) return part.substring(i + 1, first)
            }
        }
        // A trailing ]=== can form a premature close with the first ] of our own delimiter.
        val used = hashSetOf<Int>()
        var i = 0
        while (i < part.length) {
            if (part[i++] != ']') continue
            val begin = i
            while (part.getOrNull(i) == '=') i++
            if (i == part.length || part[i] == ']') used.add(i - begin)
        }
        var width = 0
        while (width in used) width++
        val eq = "=".repeat(width)
        return "--[" + eq + "[" + part + "]" + eq + "]"
    }

    fun find(text: String, anchor: Int, active: Int, query: String, forward: Boolean = true,
             matchCase: Boolean = false, wholeWord: Boolean = false): Hit? {
        checkSelection(text, anchor, active)
        val left = minOf(anchor, active)
        val right = maxOf(anchor, active)
        var start = 0
        var end = 0
        var count = 0
        var index = 0
        var found = false
        Literal(query, matchCase, wholeWord).scan(text) { from, to ->
            count++
            val eligible = if (forward) from >= left && !(from == left && to == right) else from < left
            // Remember the first (last for reverse) hit as the wraparound fallback.
            val take = if (forward) count == 1 || !found && eligible else !found || eligible
            if (take) {
                start = from
                end = to
                index = count
            }
            if (eligible) found = true
        }
        return if (count == 0) null else Hit(start, end, index, count)
    }

    fun replace(text: String, anchor: Int, active: Int, query: String, replacement: String,
                all: Boolean = false, matchCase: Boolean = false, wholeWord: Boolean = false): Edit? {
        checkSelection(text, anchor, active)
        require(replacement.length <= LIMIT) { TOO_LARGE }
        val cost = bytes(replacement)
        val left = minOf(anchor, active)
        val right = maxOf(anchor, active)
        val body = StringBuilder()
        var remaining = LIMIT
        var first = -1
        var last = 0
        var count = 0
        var caret = active
        // A manual selection can overlap a preceding hit. Match that exact range independently
        // while checking whole-word boundaries against the original document.
        val literal = Literal(query, matchCase, wholeWord)
        literal.scan(text, if (all) 0 else left, if (all) text.length else right) { from, to ->
            if (all || from == left && to == right) {
                // Count the emitted prefix only. A later Unicode match may shrink the original.
                remaining -= bytes(text, last, from) + cost
                require(remaining >= 0) { TOO_LARGE }
                if (count++ == 0) first = from else body.append(text, last, from)
                body.append(replacement)
                if (!all) caret = from + replacement.length
                else if (active >= from) caret += replacement.length - (minOf(active, to) - from)
                last = to
            }
        }
        if (count == 0) return null
        require(bytes(text, last) <= remaining) { TOO_LARGE }
        return plan(text, first, last, body.toString(), caret, caret, count)
    }

    private fun plan(text: String, start: Int, end: Int, body: String, anchor: Int, active: Int, count: Int): Edit {
        // Removing a match between CR and LF can create a new CRLF pair at the caret.
        fun unit(i: Int) = when {
            i < start -> text.getOrNull(i)
            i < start + body.length -> body[i - start]
            else -> text.getOrNull(end + i - start - body.length)
        }
        require(unit(0) != '\u001b' && !(unit(0) == '\ufeff' && unit(1) == '\u001b')) { "替换结果不是可编辑文本" }
        fun safe(i: Int) = if (unit(i - 1) == '\r' && unit(i) == '\n') i + 1 else i
        return Edit(start, end, body, safe(anchor), safe(active), count)
    }

    /** Linear literal matching, including rejected overlaps. No regex or list of all hits. */
    internal class Literal(query: String, private val matchCase: Boolean, private val wholeWord: Boolean) {
        private val pattern: IntArray
        private val prefix: IntArray
        private var size = 0

        init {
            require(query.isNotEmpty()) { "请输入查找内容" }
            require(query.length <= LIMIT) { "查找内容过长" }
            pattern = IntArray(query.length)
            prefix = IntArray(query.length)
            var i = 0
            while (i < query.length) {
                val value = symbol(query, i)
                pattern[size] = value
                if (size > 0) prefix[size] = advance(prefix[size - 1], value)
                size++
                i = next(query, i)
            }
        }

        // A search field may use LF even when the file uses CRLF. Keep source offsets intact.
        private fun symbol(s: String, i: Int): Int {
            val c = code(s, i)
            if (c == 13) return 10
            return if (matchCase) c else Character.toLowerCase(Character.toUpperCase(c))
        }

        private fun next(s: String, i: Int) =
            if (s[i].isHighSurrogate() || s[i] == '\r' && s.getOrNull(i + 1) == '\n') i + 2 else i + 1

        private fun advance(matched: Int, value: Int): Int {
            var n = matched
            while (n > 0 && value != pattern[n]) n = prefix[n - 1]
            return if (value == pattern[n]) n + 1 else n
        }

        private fun word(c: Int): Boolean = Character.isLetterOrDigit(c) || c == 0x200c || c == 0x200d ||
            when (Character.getType(c).toByte()) {
                Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK,
                Character.LETTER_NUMBER, Character.OTHER_NUMBER, Character.CONNECTOR_PUNCTUATION -> true
                else -> false
            }

        inline fun scan(text: String, from: Int = 0, to: Int = text.length,
                        stop: () -> Boolean = { false }, accept: (Int, Int) -> Unit) {
            if (to - from < size) return
            val offsets = IntArray(size)
            var slot = 0
            var matched = 0
            var i = from
            var checkpoint = from
            while (i < to) {
                if (i >= checkpoint) {
                    if (stop()) return
                    checkpoint = i + 4096
                }
                offsets[slot] = i
                if (++slot == size) slot = 0
                matched = advance(matched, symbol(text, i))
                i = next(text, i)
                if (matched != size) continue
                val start = offsets[slot]
                if (wholeWord && (start > 0 && word(text.codePointBefore(start)) ||
                        i < text.length && word(text.codePointAt(i)))) {
                    matched = prefix[size - 1]
                } else {
                    accept(start, i)
                    matched = 0
                }
            }
        }
    }
}
