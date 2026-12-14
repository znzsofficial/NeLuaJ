package com.androlua.layout

/** A bounded, non-evaluating reader for literal layout tables, not a general Lua AST. */
internal class LayoutSource(private val source: String, private val verifyBlock: ((String) -> Unit)? = null) {
    data class Token(val text: String, val kind: String, val line: Int, val column: Int, val literal: Any? = null,
                     val start: Int = 0, val end: Int = 0)
    data class StringCall(val callee: String, val argument: Token)
    data class Value(val token: Token, val kind: String, val literal: Any? = null,
                     val fields: List<Field> = emptyList(), val expression: String = "",
                     val last: Token = token, val complete: Boolean = true, val grouped: Boolean = false,
                     val expressionStart: Int = token.start, val expressionEnd: Int = last.end,
                     val stringCall: StringCall? = null)
    data class Field(val key: String?, val index: Int?, val token: Token, val value: Value,
                     val bracketKey: Value?, val positional: Boolean, val last: Token, val separator: Token?)
    data class Root(val value: Value?, val token: Token, val reason: String? = null)
    data class EditorRoot(val value: Value, val wrapped: Boolean, val boundClasses: Map<String, Token>,
                          val inlineBindClass: Boolean)
    private data class Local(val kind: String, val argument: Token? = null)
    private val tokens = ArrayList<Token>()
    private val pairs = HashMap<Int, Int>()
    private val unsupported = ArrayList<Token>()
    private val editing = verifyBlock != null
    private fun Token.isSymbol(symbol: String): Boolean = kind == "symbol" && text == symbol
    private fun Token.isSeparator(): Boolean = kind == "symbol" && text in listOf(",", ";")

    private fun prepare() {
        tokenize()
        val stack = ArrayList<Int>()
        for (i in tokens.indices) {
            val t = tokens[i]
            if (t.kind != "symbol") continue
            when (t.text) {
                "{", "(", "[" -> stack.add(i)
                "}", ")", "]" -> {
                    check(stack.isNotEmpty()) { "Unbalanced source at ${t.line}:${t.column}" }
                    val open = stack.removeAt(stack.lastIndex)
                    check(tokens[open].text == when (t.text) { "}" -> "{"; ")" -> "("; else -> "[" })
                    pairs[open] = i
                }
            }
            check(stack.size <= 64) { "Layout source exceeds 64 delimiter levels" }
        }
        if (editing) check(stack.isEmpty()) { "Unbalanced layout source" }
    }

    fun roots(): List<Root> {
        prepare()
        val roots = ArrayList<Root>()
        val seen = HashSet<Int>()
        // Calls inside functions are inspected too, but never invoked. Table ranges belonging
        // to an already selected root are not rediscovered as separate return layouts.
        var coveredUntil = -1
        for (i in tokens.indices) {
            if (i <= coveredUntil) continue
            val token = tokens[i]
            if (token.kind != "name") continue
            val start = when {
                token.text == "return" -> i + 1
                token.text == "loadlayout" && tokens.getOrNull(i - 1)?.text !in listOf(".", ":", "function") ->
                    if (tokens.getOrNull(i + 1)?.text == "(") i + 2 else i + 1
                else -> continue
            }
            val first = tokens.getOrNull(start) ?: continue
            if (token.text == "return" && first.kind == "name" && first.text == "loadlayout") continue
            if (first.text == "{" && first.kind == "symbol") {
                val end = pairs[start] ?: continue
                // Ignore non-layout return values (e.g. {ok=true}); report an unknown rather
                // than treating arbitrary application data as an invalid View tree.
                val table = table(start, end, 0)
                if (seen.add(start)) roots.add(Root(table, token))
                coveredUntil = end
            } else if (token.text == "loadlayout" || token.text == "return") {
                roots.add(Root(null, first))
            }
            check(roots.size <= 256) { "Too many layout candidates (limit 256)" }
        }
        return roots + unsupported.map { Root(null, it, "Unsupported block expression; remaining fields cannot be inspected reliably") }
    }

    /** Select the returned table of the chunk, rather than every candidate the static checker visits. */
    fun editorRoot(): EditorRoot? {
        prepare()
        val end = tokens.indexOfLast { !it.isSymbol(";") } + 1
        val inlineBindClass = hasInlineBindClass()
        if (tokens.firstOrNull()?.isSymbol("{") == true) {
            val table = value(0, end, -1).takeIf { it.kind == "table" } ?: return null
            return EditorRoot(table, false, emptyMap(), inlineBindClass)
        }
        var pos = 0
        var lastLocal = -1
        while (pos < end) {
            when {
                keyword(pos, "return") -> {
                    val returned = value(pos + 1, end, -1)
                    val locals = if (returned.kind == "name") {
                        if (lastLocal < 0) return null
                        // Allow the simple local declarations, but not the Screen module preamble.
                        templateLocals(lastLocal)?.takeUnless { it["Screen"]?.kind == "screen" } ?: return null
                    } else templateLocals(pos).orEmpty()
                    val classes = locals.mapNotNull { (name, local) -> local.argument?.let { name to it } }.toMap()
                    return when (returned.kind) {
                        "table" -> EditorRoot(returned, false, classes, inlineBindClass)
                        "name" -> localTable(lastLocal, pos, returned.expression, locals)
                            ?.let { EditorRoot(it, false, classes, inlineBindClass) }
                        else -> wrappedTable(pos + 1, end, locals)?.let { EditorRoot(it, true, classes, inlineBindClass) }
                    }
                }
                keyword(pos, "function") -> {
                    val before = unsupported.size
                    val declaration = tokens.getOrNull(pos + 1)?.kind == "name"
                    pos = readBlock(pos, end, declaration)
                    if (unsupported.size != before) return null
                }
                else -> {
                    if (keyword(pos, "local")) lastLocal = pos
                    pos = pairs[pos]?.plus(1) ?: pos + 1
                }
            }
        }
        return null
    }

    private fun localTable(start: Int, returnAt: Int, name: String, locals: Map<String, Local>): Value? {
        if (name == "_ENV" || name in locals || tokens.getOrNull(start + 1)?.text != name ||
            tokens.getOrNull(start + 2)?.isSymbol("=") != true) return null
        var end = returnAt
        while (end > start && tokens[end - 1].isSymbol(";")) end--
        // The initializer must consume everything before the return. The new local is
        // not in scope during construction, and no statement can reach it afterward.
        return value(start + 3, end, -1).takeIf { it.kind == "table" }
    }

    /** The generated preamble is a sequence of simple locals. Unknown statements could rebind Screen or its method. */
    private fun templateLocals(end: Int): Map<String, Local>? {
        val locals = HashMap<String, Local>()
        var pos = 0
        while (pos < end) {
            if (tokens[pos].isSymbol(";")) { pos++; continue }
            if (!keyword(pos, "local") || tokens.getOrNull(pos + 1)?.kind != "name") return null
            val name = tokens[pos + 1].text
            if (name == "_ENV" || name == "Screen" && name in locals) return null
            val assignment = pos + 2
            var next = assignment
            while (next < end && !tokens[next].isSymbol(";") && !keyword(next, "local"))
                next = pairs[next]?.plus(1) ?: next + 1
            if (assignment == next) {
                locals[name] = Local("other")
            } else {
                if (!tokens[assignment].isSymbol("=")) return null
                locals[name] = templateLocal(assignment + 1, next, name, locals) ?: return null
            }
            pos = next
        }
        return locals
    }

    private fun templateLocal(start: Int, end: Int, name: String, locals: Map<String, Local>): Local? {
        // A table initializer is outside this preamble grammar. Don't parse unrelated
        // data tables before a plain layout return, which needs no recognized preamble.
        val first = (start until end).firstOrNull { !tokens[it].isSymbol("(") } ?: return null
        if (tokens[first].isSymbol("{")) return null
        val initializer = value(start, end, -1)
        val call = initializer.stringCall
        return when {
            initializer.kind == "boolean" -> Local("boolean")
            initializer.kind in setOf("string", "number", "nil") -> Local("other")
            initializer.kind == "name" && initializer.expression == BIND_CLASS && "luajava" !in locals -> Local("binder")
            call?.callee == "require" && "require" !in locals && name == "Screen" &&
                call.argument.literal == "app.screen" -> Local("screen")
            call != null && (locals[call.callee]?.kind == "binder" || call.callee == BIND_CLASS && "luajava" !in locals) ->
                Local("class", call.argument)
            locals["Screen"]?.kind == "screen" && end == start + 5 && member(start, "Screen", "colors") &&
                tokens[start + 3].isSymbol("(") && pairs[start + 3] == end - 1 -> Local("other")
            else -> null
        }
    }

    private fun wrappedTable(start: Int, end: Int, locals: Map<String, Local>): Value? {
        if (locals["Screen"]?.kind != "screen" || !member(start, "Screen", "wrap")) return null
        val open = start + 3
        if (tokens.getOrNull(open)?.isSymbol("(") != true || pairs[open] != end - 1) return null
        val content = open + 1
        if (!tokens[content].isSymbol("{")) return null
        val close = pairs[content] ?: return null
        if (close + 1 != end - 1) {
            if (!tokens[close + 1].isSymbol(",")) return null
            val flag = value(close + 2, end - 1, -1)
            if (flag.kind != "boolean" && (flag.kind != "name" || locals[flag.expression]?.kind != "boolean")) return null
        }
        return table(content, close, 0)
    }

    private fun member(start: Int, receiver: String, name: String): Boolean =
        tokens.getOrNull(start)?.let { it.kind == "name" && it.text == receiver } == true &&
            tokens.getOrNull(start + 1)?.isSymbol(".") == true &&
            tokens.getOrNull(start + 2)?.let { it.kind == "name" && it.text == name } == true

    /** Leave inline bindings unclassified if the bridge can be shadowed or assigned in the source. */
    private fun hasInlineBindClass(): Boolean = tokens.indices.none { pos ->
        val token = tokens[pos]
        token.kind == "name" && when (token.text) {
            "_ENV", "_G" -> true
            "luajava" -> qualifiedMember(pos) || tokens.getOrNull(pos + 1)?.isSymbol(".") != true ||
                tokens.getOrNull(pos + 3)?.let { it.isSymbol("=") || it.isSymbol(",") } == true
            else -> false
        }
    }

    private fun qualifiedMember(pos: Int): Boolean = editing &&
        (tokens.getOrNull(pos - 1)?.isSymbol(".") == true || tokens.getOrNull(pos - 1)?.isSymbol(":") == true)

    private fun keyword(pos: Int, name: String): Boolean =
        tokens[pos].kind == "name" && tokens[pos].text == name && !qualifiedMember(pos)

    private fun table(start: Int, end: Int, depth: Int): Value {
        check(depth <= 48) { "Layout tables exceed 48 levels" }
        val fields = ArrayList<Field>()
        var pos = start + 1
        var index = 1
        var complete = true
        while (pos < end) {
            if (tokens[pos].isSeparator()) { pos++; continue }
            val fieldToken = tokens[pos]
            var key: String? = null
            var fieldIndex: Int? = null
            var bracketKey: Value? = null
            if (tokens[pos].kind == "name" && tokens.getOrNull(pos + 1)?.text == "=") {
                key = tokens[pos].text
                pos += 2
            } else if (tokens[pos].text == "[" && pairs[pos]?.let { tokens.getOrNull(it + 1)?.text == "=" } == true) {
                val close = pairs.getValue(pos)
                val constant = value(pos + 1, close, depth)
                bracketKey = constant
                key = constant.literal as? String
                fieldIndex = (constant.literal as? Double)?.takeIf { it % 1.0 == 0.0 }?.toInt()
                pos = close + 2
            } else {
                fieldIndex = index++
            }
            val from = pos
            val unsupportedBefore = unsupported.size
            while (pos < end && !tokens[pos].isSeparator()) {
                pos = when {
                    pairs.containsKey(pos) -> pairs.getValue(pos) + 1
                    tokens[pos].kind == "name" && !qualifiedMember(pos) &&
                        (tokens[pos].text in BLOCK_EXPRESSIONS || editing && tokens[pos].text == "if") -> readBlock(pos, end)
                    keyword(pos, "lambda") || tokens[pos].isSymbol("\\") -> {
                        if (editing) {
                            // A lambda's ungrouped return list can absorb the table's commas.
                            unsupported.add(tokens[pos])
                            end
                        } else skipLambdaParameters(pos, end)
                    }
                    else -> pos + 1
                }
            }
            if (unsupported.size != unsupportedBefore) complete = false
            fields.add(Field(key, fieldIndex, fieldToken, value(from, pos, depth), bracketKey,
                fieldIndex != null && bracketKey == null, tokens[pos - 1], tokens.getOrNull(pos)?.takeIf { it.isSeparator() }))
        }
        return Value(tokens[start], "table", fields = fields, last = tokens[end], complete = complete)
    }

    private fun readBlock(start: Int, limit: Int, declaration: Boolean = false): Int {
        val before = unsupported.size
        val end = skipBlock(start, limit)
        if (verifyBlock != null && before == unsupported.size) {
            val block = source.substring(tokens[start].start, tokens[end - 1].end)
            // Check the inferred end in isolation. An omitted loop 'do', for example,
            // can make the bounded reader mistake a later nested 'do' for a delimiter.
            try {
                verifyBlock(if (declaration) block else "return ($block)")
            } catch (_: Exception) {
                unsupported.add(tokens[start])
            }
        }
        return end
    }

    private fun skipLambdaParameters(start: Int, limit: Int): Int {
        var pos = start + 1
        while (pos < limit) {
            if (pairs.containsKey(pos)) { pos = pairs.getValue(pos) + 1; continue }
            if (tokens[pos].text == ":") return pos + 1
            if (tokens[pos].text in listOf("-", "=") && tokens.getOrNull(pos + 1)?.text == ">") return pos + 2
            pos++
        }
        unsupported.add(tokens[start])
        return limit
    }

    private fun skipBlock(start: Int, limit: Int): Int {
        val blocks = arrayListOf(tokens[start].text)
        var pos = start + 1
        val pendingDo = HashSet<Int>()
        while (pos < limit) {
            val t = tokens[pos]
            if (pairs.containsKey(pos)) {
                pos = pairs.getValue(pos) + 1
                continue
            }
            if (t.kind == "name" && !qualifiedMember(pos)) when (t.text) {
                "function", "if", "repeat", "switch", "when", "try" -> blocks.add(t.text)
                "for", "while" -> { blocks.add(t.text); pendingDo.add(blocks.lastIndex) }
                "do" -> if (!pendingDo.remove(blocks.lastIndex)) blocks.add("do")
                "end", "until" -> {
                    pendingDo.remove(blocks.lastIndex)
                    if (blocks.isNotEmpty()) blocks.removeAt(blocks.lastIndex)
                    if (blocks.isEmpty()) return pos + 1
                }
            }
            pos++
        }
        unsupported.add(tokens[start])
        return limit // Unsupported extension: keep the expression opaque, never guess a value.
    }

    private fun value(from: Int, until: Int, depth: Int): Value {
        var start = from
        var end = until
        while (editing && start < end && tokens[start].isSymbol("(") && pairs[start] == end - 1) {
            start++
            end--
        }
        val grouped = start != from
        val t = tokens.getOrNull(start) ?: Token("", "unknown", 1, 1)
        if (start >= end) return Value(t, "unknown")
        if (t.isSymbol("{") && pairs[start] == end - 1) {
            val table = table(start, end - 1, depth + 1)
            return if (grouped) table.copy(grouped = true, expressionStart = tokens[from].start,
                expressionEnd = tokens[until - 1].end) else table
        }
        if (end == start + 1) {
            if (t.kind == "string" && (editing || t.literal != null)) return Value(t, "string", t.literal, grouped = grouped)
            if (t.kind == "number" && (editing || t.literal != null)) return Value(t, "number", t.literal, grouped = grouped)
            if (t.kind == "name" && t.text in listOf("true", "false")) return Value(t, "boolean", t.text == "true", grouped = grouped)
            if (t.kind == "name" && t.text == "nil") return Value(t, "nil", grouped = grouped)
        }
        if (end == start + 2 && (if (editing) t.isSymbol("-") else t.text == "-") && tokens[start + 1].kind == "number") {
            return Value(t, "number", (tokens[start + 1].literal as? Double)?.let { -it }, last = tokens[start + 1], grouped = grouped)
        }
        val range = tokens.subList(start, end)
        val qualified = range.indices.all { i ->
            if (i % 2 == 0) range[i].kind == "name" && range[i].text !in setOf("function", "nil", "true", "false")
            else if (editing) range[i].isSymbol(".") else range[i].text == "."
        } && range.size % 2 == 1
        val expression = range.joinToString("") { it.text }.let { if (editing && qualified) it else it.take(200) }
        return Value(t, if (qualified) "name" else "unknown", expression = expression, last = range.last(), grouped = grouped,
            stringCall = if (editing && !qualified) stringCall(start, end) else null)
    }

    private fun stringCall(start: Int, end: Int): StringCall? {
        if (tokens[start].kind != "name") return null
        var argument = start + 1
        while (argument + 1 < end && tokens[argument].isSymbol(".") && tokens[argument + 1].kind == "name") argument += 2
        val string = when {
            argument + 1 == end -> tokens[argument]
            argument + 3 == end && tokens[argument].isSymbol("(") && pairs[argument] == end - 1 -> tokens[argument + 1]
            else -> return null
        }
        if (string.kind != "string") return null
        return StringCall(tokens.subList(start, argument).joinToString("") { it.text }, string)
    }

    private fun tokenize() {
        var pos = 0
        var line = 1
        var column = 1
        fun newline(c: Char) = c == '\n' || editing && c == '\r'
        fun pairedNewline(at: Int): Boolean = editing && source.getOrNull(at + 1)?.let {
            newline(it) && newline(source[at]) && it != source[at]
        } == true
        fun advance(end: Int) {
            while (pos < end) {
                val c = source[pos]
                if (newline(c)) {
                    // The runtime treats a CR/LF or LF/CR pair as one line break.
                    if (pos + 1 < end && pairedNewline(pos)) pos++
                    line++
                    column = 1
                } else column++
                pos++
            }
        }
        fun longEnd(at: Int): Pair<Int, String>? {
            if (source.getOrNull(at) != '[') return null
            var p = at + 1
            while (source.getOrNull(p) == '=') p++
            if (source.getOrNull(p) != '[') return null
            val close = "]" + "=".repeat(p - at - 1) + "]"
            val finish = source.indexOf(close, p + 1)
            check(finish >= 0) { "Unterminated long string/comment at $line:$column" }
            val raw = source.substring(p + 1, finish)
            var content = if (editing) raw.replace(EDITOR_NEWLINE, "\n") else raw.replace("\r\n", "\n").replace('\r', '\n')
            if (content.startsWith('\n')) content = content.substring(1)
            return finish + close.length to content
        }
        while (pos < source.length) {
            check(tokens.size < 40_000) { "Layout source exceeds 40000 tokens" }
            val c = source[pos]
            // The LuaJ++ lexer reads bytes; Unicode whitespace/identifier rules
            // could change positional keys. Do not infer source addresses in
            // this case. Strings and comments are consumed as whole tokens.
            if (editing) check(c in ' '..'~' || c in '\t'..'\r' || (pos == 0 && c == '\uFEFF')) {
                "Cannot locate layout source safely: unsupported character at $line:$column outside a string or comment"
            }
            if (c.isWhitespace() || (pos == 0 && c == '\uFEFF')) {
                advance(pos + if (pairedNewline(pos)) 2 else 1)
                continue
            }
            val atChunkStart = pos == 0 || editing && pos == 1 && source[0] == '\uFEFF'
            if (source.startsWith("--", pos) || (atChunkStart && source.startsWith("#!", pos))) {
                val long = if (source.startsWith("--", pos)) longEnd(pos + 2) else null
                var finish = long?.first ?: pos + 2
                if (long == null) while (finish < source.length && !newline(source[finish])) finish++
                advance(finish)
                continue
            }
            val start = pos
            val startLine = line
            val startColumn = column
            var kind = "symbol"
            var literal: Any? = null
            var end = pos + 1
            val long = if (c == '[') longEnd(pos) else null
            when {
                long != null -> { kind = "string"; end = long.first; literal = long.second }
                c == '\'' || c == '"' -> {
                    kind = "string"
                    var p = pos + 1
                    val decoded = StringBuilder()
                    var known = true
                    while (p < source.length && source[p] != c) {
                        var ch = source[p++]
                        if (ch == '\\') {
                            check(p < source.length) { "Unterminated string" }
                            ch = source[p++]
                            when (ch) {
                                'a' -> decoded.append('\u0007'); 'b' -> decoded.append('\b')
                                'f' -> decoded.append('\u000c'); 'n' -> decoded.append('\n')
                                'r' -> decoded.append('\r'); 't' -> decoded.append('\t'); 'v' -> decoded.append('\u000b')
                                '\\', '\'', '"' -> decoded.append(ch)
                                '\n' -> decoded.append('\n')
                                '\r' -> { if (source.getOrNull(p) == '\n') p++; decoded.append('\n') }
                                'z' -> while (p < source.length && source[p].isWhitespace()) p++
                                else -> if (ch in '0'..'9') {
                                    var digits = ch.toString()
                                    while (digits.length < 3 && source.getOrNull(p) in '0'..'9') digits += source[p++]
                                    decoded.append(digits.toInt().toChar())
                                } else known = false
                            }
                        } else decoded.append(ch)
                    }
                    check(p < source.length) { "Unterminated string at $line:$column" }
                    end = p + 1
                    if (known) literal = decoded.toString()
                }
                c.isLetter() || c == '_' -> {
                    kind = "name"
                    while (end < source.length && (!editing || source[end] <= '\u007f') &&
                        (source[end].isLetterOrDigit() || source[end] == '_')) end++
                }
                c.isDigit() || (c == '.' && source.getOrNull(pos + 1)?.isDigit() == true) -> {
                    kind = "number"
                    // Keep non-decimal/extended numerals opaque unless they can be decoded exactly.
                    while (end < source.length) {
                        val ch = source[end]
                        if (editing && ch > '\u007f') break
                        if (ch.isLetterOrDigit() || ch == '.' && !source.startsWith("..", end) ||
                            ch in "+-" && source[end - 1] in "eEpP") end++ else break
                    }
                    val raw = source.substring(start, end)
                    literal = if (raw.startsWith("0x", true)) raw.substring(2).toLongOrNull(16)?.toDouble()
                        else raw.toDoubleOrNull()
                }
                editing -> {
                    val symbol = EDITOR_SYMBOLS.firstOrNull { source.startsWith(it, pos) }
                    if (symbol != null) end = pos + symbol.length
                }
            }
            tokens.add(Token(source.substring(start, end), kind, startLine, startColumn, literal, start, end))
            advance(end)
        }
    }

    companion object {
        // Share the bounded, comment-aware lexer without parsing a layout or running the chunk.
        fun sourceTokens(text: String): List<Token> = LayoutSource(text) {}.apply { tokenize() }.tokens

        private const val BIND_CLASS = "luajava.bindClass"
        private val BLOCK_EXPRESSIONS = setOf("function", "when", "switch", "try")
        private val EDITOR_SYMBOLS = listOf("...", "..", "==", "->", "=>", "::")
        private val EDITOR_NEWLINE = Regex("\r\n|\n\r|\r")
    }
}
