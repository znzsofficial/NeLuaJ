package com.nekolaska.layout

import org.luaj.Globals
import org.luaj.LuaString
import org.luaj.LuaTable
import org.luaj.LuaValue
import org.luaj.lib.jse.JsePlatform

/** Source edits for the layout helper. Compilation checks syntax; no chunk is invoked. */
object LayoutEditorSource {
    private const val MAX_BYTES = 128 * 1024
    private const val MAX_NODES = 2_000
    private const val DECIMAL_LONG_LIMIT = Long.MAX_VALUE - 1
    private const val STRUCTURAL_ERROR = "Structural changes need consecutive literal child tables without explicit array keys or ambiguous comments"
    private val identifier = Regex("[A-Za-z_][A-Za-z0-9_]*")
    private val stringReference = Regex("""res\.string(?:\.([A-Za-z_][A-Za-z0-9_]*)|\[(['"])([A-Za-z_][A-Za-z0-9_]*)\2])""")
    private val binaryClassName = Regex("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)+")
    private val keywords = ("and break case catch continue default do else elseif end false finally for function " +
        "goto if in lambda local nil not or repeat return switch then true try until when while").split(' ').toSet()

    @JvmStatic
    fun inspect(source: String): LuaTable = report {
        val document = readNodes(source, JsePlatform.sandboxGlobals())
        success("nodes", LuaTable().apply {
            for ((path, node) in document.nodes) set(path, LuaTable().apply {
                set("className", LuaValue.valueOf(utf8(node.className)))
                node.boundClass?.let { set("boundClass", it) }
                set("line", node.table.token.line)
                set("column", node.table.token.column)
                val canEditChildren = literalChildren(source, document, path, node) != null
                set("canEditChildren", LuaValue.valueOf(canEditChildren))
                set("canInsert", LuaValue.valueOf(canEditChildren && canAppend(source, document, node)))
                set("fields", LuaTable().apply {
                    for ((key, property) in node.properties) set(LuaValue.valueOf(utf8(key)), LuaTable().apply {
                        set("editable", LuaValue.valueOf(property.literal != null))
                        set("kind", property.kind)
                        property.literal?.let { set("value", it) }
                        if (property.kind == "expression") {
                            stringReference.matchEntire(property.value?.expression.orEmpty())?.let { match ->
                                set("stringResource", match.groupValues[1].ifEmpty { match.groupValues[3] })
                            }
                        }
                    })
                })
            })
        }).apply { if (document.wrapped) set("wrapped", LuaValue.TRUE) }
    }

    @JvmStatic
    fun edit(source: String, path: String, property: String, value: LuaValue?): LuaTable = report {
        require(property.length <= MAX_BYTES) { "Layout property exceeds 128 KiB" }
        val replacement = value ?: LuaValue.NIL
        require(replacement.type() in listOf(LuaValue.TNIL, LuaValue.TBOOLEAN, LuaValue.TSTRING, LuaValue.TNUMBER)) {
            "Expected a string, finite number, boolean or nil"
        }
        require(replacement.type() != LuaValue.TNUMBER || replacement.todouble().isFinite()) { "Expected a finite number" }
        val globals = JsePlatform.sandboxGlobals()
        val node = readNodes(source, globals).node(path)
        val existing = node.properties[property]
        val updated = if (existing == null) {
            if (replacement.isnil()) source else {
                val key = if (identifier.matches(property) && property !in keywords) property
                    else "[${quote(LuaValue.valueOf(utf8(property)), '"')}]"
                insert(source, node, "$key = ${serialize(replacement, '"')}")
            }
        } else {
            val original = existing.literal ?: error("Property '${property.take(100)}' is ${existing.kind} at $path")
            if (original.raweq(replacement)) source
            else replace(source, checkNotNull(existing.value), replacement)
        }
        if (updated != source) verify(globals, updated)
        success("text", LuaValue.valueOf(utf8(updated)))
    }

    @JvmStatic
    fun insertChild(source: String, parentPath: String, className: String): LuaTable = report {
        require(className.length <= MAX_BYTES && binaryClassName.matches(className)) { "Expected a fully qualified Java class name" }
        val globals = JsePlatform.sandboxGlobals()
        val document = readNodes(source, globals)
        val parent = document.node(parentPath)
        val children = literalChildren(source, document, parentPath, parent) ?: error(STRUCTURAL_ERROR)
        check(canAppend(source, document, parent)) { "Cannot safely append a child after the last layout field" }
        val child = "{luajava.bindClass(\"$className\"), layout_width = \"wrap\", layout_height = \"wrap\"}"
        val path = "$parentPath/${children.size + 2}"
        val updated = insert(source, parent, child)
        check(readNodes(updated, globals).node(path).boundClass == className) { "Cannot locate the inserted child" }
        edited(updated, path)
    }

    @JvmStatic
    fun removeChild(source: String, path: String): LuaTable = report {
        val globals = JsePlatform.sandboxGlobals()
        val document = readNodes(source, globals)
        val child = document.node(path)
        val parentPath = path.substringBeforeLast('/', "")
        val parent = document.node(parentPath)
        val children = literalChildren(source, document, parentPath, parent) ?: error(STRUCTURAL_ERROR)
        val (field, before, after) = children.firstOrNull { it.field.value === child.table }
            ?: error("Only direct literal children can be removed")
        val updated = remove(source, field, before, after)
        verify(globals, updated)
        edited(updated, parentPath)
    }

    @JvmStatic
    fun moveChild(source: String, path: String, direction: Int): LuaTable = report {
        require(direction == -1 || direction == 1) { "Expected -1 to move up or 1 to move down" }
        val globals = JsePlatform.sandboxGlobals()
        val document = readNodes(source, globals)
        val child = document.node(path)
        val parentPath = path.substringBeforeLast('/', "")
        val parent = document.node(parentPath)
        val children = literalChildren(source, document, parentPath, parent) ?: error(STRUCTURAL_ERROR)
        val index = children.indexOfFirst { it.field.value === child.table }
        check(index >= 0) { "Only direct literal children can be moved" }
        val other = children.getOrNull(index + direction)?.field ?: error("No sibling in that direction")
        val field = children[index].field
        val first = if (direction == 1) field else other
        val second = if (direction == 1) other else field
        val updated = source.replaceRange(second.token.start, second.last.end, source.substring(first.token.start, first.last.end))
            .replaceRange(first.token.start, first.last.end, source.substring(second.token.start, second.last.end))
        verify(globals, updated)
        edited(updated, "$parentPath/${other.index}")
    }

    @JvmStatic
    fun copyNode(source: String, path: String): LuaTable = report {
        val table = readNodes(source, JsePlatform.sandboxGlobals()).node(path).table
        success("text", LuaValue.valueOf(utf8(source.substring(table.expressionStart, table.expressionEnd))))
    }

    private data class Property(val kind: String, val value: LayoutSource.Value? = null, val literal: LuaValue? = null)
    private data class Node(
        val table: LayoutSource.Value,
        val className: String,
        val boundClass: String?,
        val properties: Map<String, Property>,
        val expandingTail: Long?,
    )
    private data class Document(val nodes: Map<String, Node>, val wrapped: Boolean, val inlineBindClass: Boolean) {
        fun node(path: String): Node = nodes[path] ?: error("No unambiguous source node at ${path.take(200)}")
    }

    private fun readNodes(source: String, globals: Globals): Document {
        verify(globals, source)
        val root = LayoutSource(source) { verify(globals, it) }.editorRoot()
            ?: error("Expected a literal layout table, a local table returned unchanged, or the generated Screen.wrap template")
        val nodes = LinkedHashMap<String, Node>()
        val boundClasses = root.boundClasses.mapValues { (_, token) -> readClassName(token) }

        fun visit(table: LayoutSource.Value, path: String) {
            if (!table.complete) return
            val properties = LinkedHashMap<String, Property>()
            val indexed = LinkedHashMap<Long, LayoutSource.Value>()
            val conflicts = HashSet<Long>()

            for (field in table.fields) {
                val bracket = field.bracketKey
                val key = if (bracket == null) null else {
                    // Computed keys may overwrite the class, any named field or a child slot.
                    // A literal table key has its own identity and cannot do any of those.
                    if (bracket.kind == "table") continue
                    scalar(bracket) ?: return
                }
                val name = field.key.takeIf { bracket == null }
                    ?: key?.takeIf { it.type() == LuaValue.TSTRING }?.checkstring()
                        ?.takeIf { it.isValidUtf8() }?.bytes()?.toString(Charsets.UTF_8)
                if (name != null) {
                    val value = field.value
                    properties[name] = if (name in properties) Property("duplicate")
                    else Property(if (value.kind in listOf("name", "unknown")) "expression" else value.kind,
                        value, scalar(value)?.takeIf { it.type() != LuaValue.TNUMBER || it.todouble().isFinite() })
                }
                val index = if (field.positional) field.index?.toLong()
                    else key?.takeIf { it.type() == LuaValue.TNUMBER && it.isint() }?.tolong()
                if (index != null && index > 0 && indexed.put(index, field.value) != null) conflicts.add(index)
            }

            val classValue = indexed[1L] ?: return
            if (1L in conflicts) return
            val inlineClass = classValue.stringCall?.takeIf { root.inlineBindClass && it.callee == "luajava.bindClass" }
                ?.let { readClassName(it.argument) }
            val className = when {
                classValue.kind == "name" -> classValue.expression
                inlineClass != null -> source.substring(classValue.token.start, classValue.last.end)
                else -> return
            }
            val last = table.fields.last()
            val singleClass = last.value === classValue && inlineClass != null
            val expandingTail = if (last.positional && last.value.kind == "unknown" && !last.value.grouped && !singleClass)
                last.index?.toLong() else null
            check(nodes.size < MAX_NODES) { "Layout exceeds $MAX_NODES source nodes" }
            nodes[path] = Node(table, className, inlineClass ?: boundClasses[className], properties, expandingTail)
            for ((index, child) in indexed) {
                if (index > 1 && index !in conflicts && child.kind == "table" &&
                    (expandingTail == null || index < expandingTail)) visit(child, "$path/$index")
            }
            // Only the literal page arrays used by LuaLayout's pager attributes are addressable.
            val pages = properties["pages"]
            val titled = properties["pagesWithTitle"]
            if (properties["adapter"] != null) return
            val entries: List<LayoutSource.Field>?
            val pagePath: String
            if (pages != null && titled == null) {
                entries = literalArray(pages.value)
                pagePath = "$path/pages"
            } else if (titled != null && pages == null) {
                val pair = literalArray(titled.value)?.takeIf { it.size == 2 } ?: return
                val titles = literalArray(pair[1].value) ?: return
                if (titles.any { it.value.kind != "string" }) return
                entries = literalArray(pair[0].value)
                pagePath = "$path/pagesWithTitle/1"
            } else return
            if (entries != null && entries.all { it.value.kind == "table" && it.value.complete }) {
                for (entry in entries) visit(entry.value, "$pagePath/${entry.index}")
            }
        }

        visit(root.value, "root")
        check(nodes.isNotEmpty()) { "The root layout class or table fields are not unambiguous in source" }
        return Document(nodes, root.wrapped, root.inlineBindClass)
    }

    private fun readClassName(token: LayoutSource.Token): String? {
        if (token.text.startsWith('[')) return (token.literal as? String)?.takeIf(binaryClassName::matches)
        val name = readShortString(token.text)?.checkstring()?.takeIf { it.isValidUtf8() } ?: return null
        return name.bytes().toString(Charsets.UTF_8).takeIf(binaryClassName::matches)
    }

    private fun literalArray(value: LayoutSource.Value?): List<LayoutSource.Field>? = value
        ?.takeIf { it.kind == "table" && it.complete && it.fields.all { field -> field.positional } }?.fields

    private data class Child(val field: LayoutSource.Field, val before: LayoutSource.Token, val after: LayoutSource.Token)

    private fun literalChildren(source: String, document: Document, path: String, node: Node): List<Child>? {
        val fields = node.table.fields
        val children = ArrayList<Child>()
        for ((index, field) in fields.withIndex()) {
            if (field.bracketKey != null && field.bracketKey.kind != "string") return null
            if (!field.positional || field.index == 1) continue
            if ("$path/${field.index}" !in document.nodes) return null
            val previous = fields[index - 1]
            val before = previous.separator ?: return null
            val after = fields.getOrNull(index + 1)?.token ?: node.table.last
            val separator = field.separator
            if (!whitespace(source, previous.last.end, before.start) || !whitespace(source, before.end, field.token.start) ||
                !whitespace(source, field.last.end, separator?.start ?: after.start) ||
                separator != null && !whitespace(source, separator.end, after.start)) return null
            children.add(Child(field, before, after))
        }
        return children
    }

    private fun canAppend(source: String, document: Document, parent: Node): Boolean {
        if (!document.inlineBindClass || document.nodes.size >= MAX_NODES) return false
        val last = parent.table.fields.last()
        val close = parent.table.last.start
        val separator = last.separator ?: return whitespace(source, last.last.end, close)
        return whitespace(source, last.last.end, separator.start) && whitespace(source, separator.end, close)
    }

    private fun whitespace(source: String, start: Int, end: Int): Boolean = (start until end).all { source[it].isWhitespace() }

    private fun remove(source: String, field: LayoutSource.Field, before: LayoutSource.Token, after: LayoutSource.Token): String {
        val start = field.token.start
        val end = field.separator?.end ?: field.last.end
        val indent = lineIndent(source, start)
        val lineBreak = (end until after.start).firstOrNull { source[it] == '\n' || source[it] == '\r' }
        val updated = when {
            indent != null && lineBreak != null -> {
                val next = source.getOrNull(lineBreak + 1)
                val paired = (next == '\r' || next == '\n') && next != source[lineBreak]
                val afterBreak = lineBreak + if (paired) 2 else 1
                source.removeRange(start - indent.length, afterBreak)
            }
            field.separator != null && lineBreak == null -> source.removeRange(start, after.start)
            else -> source.removeRange(start, end)
        }
        if (field.separator != null) return updated
        val separatorEnd = if ((before.end until start).none { source[it] in listOf('\n', '\r') }) start else before.end
        return updated.removeRange(before.start, separatorEnd)
    }

    private fun edited(text: String, path: String): LuaTable =
        success("text", LuaValue.valueOf(utf8(text))).apply { set("path", path) }

    private fun scalar(value: LayoutSource.Value): LuaValue? = when (value.kind) {
        "string" -> if (value.token.text.startsWith('[')) LuaValue.valueOf(utf8(value.literal as String))
            else readShortString(value.token.text)
        "number" -> readNumber(value.last.text)?.let { if (value.token != value.last) it.neg() else it }
        "boolean" -> LuaValue.valueOf(value.literal as Boolean)
        "nil" -> LuaValue.NIL
        else -> null
    }

    private fun readNumber(text: String): LuaValue? {
        if (text.startsWith("0x", ignoreCase = true)) {
            // Plain hex integers wrap to 64 bits in the shipped compiler. Hex fractions
            // and exponents have dialect-specific semantics, so leave them opaque.
            var number = 0L
            for (digit in text.substring(2)) number = number * 16 + (digit.digitToIntOrNull(16) ?: return null)
            return LuaValue.valueOf(number)
        }
        val integer = text.toLongOrNull()
        if (integer != null && integer < DECIMAL_LONG_LIMIT) return LuaValue.valueOf(integer)
        return text.toDoubleOrNull()?.let { LuaValue.valueOf(it) }
    }

    private fun readShortString(text: String): LuaValue? {
        // Lua decimal/hex escapes write bytes. Decode to bytes first so escaped UTF-8
        // and raw Unicode compare as the same key, and byte strings stay lossless.
        val input = utf8(text)
        val output = ByteArray(input.size)
        var pos = 1
        var size = 0
        val end = input.lastIndex
        while (pos < end) {
            val byte = input[pos++]
            if (byte != '\\'.code.toByte()) {
                output[size++] = byte
                continue
            }
            val escaped = input.getOrNull(pos++)?.toInt()?.toChar() ?: return null
            val decoded = when (escaped) {
                'a' -> 7
                'b' -> 8
                'f' -> 12
                'n' -> 10
                'r' -> 13
                't' -> 9
                'v' -> 11
                '\\', '\'', '"' -> escaped.code
                '\n', '\r' -> {
                    val second = if (escaped == '\r') '\n' else '\r'
                    if (input.getOrNull(pos)?.toInt() == second.code) pos++
                    '\n'.code
                }
                'z' -> {
                    while (pos < end && (input[pos].toInt() in 9..13 || input[pos].toInt() == 32)) pos++
                    continue
                }
                'x' -> {
                    if (pos + 2 > end) return null
                    val high = input[pos++].toInt().toChar().digitToIntOrNull(16) ?: return null
                    val low = input[pos++].toInt().toChar().digitToIntOrNull(16) ?: return null
                    high * 16 + low
                }
                in '0'..'9' -> {
                    var number = escaped.digitToInt()
                    val limit = minOf(end, pos + 2)
                    while (pos < limit && input[pos].toInt() in 48..57) {
                        number = number * 10 + input[pos++].toInt() - 48
                    }
                    number
                }
                else -> return null // Dialect-specific escapes remain read-only.
            }
            output[size++] = decoded.toByte()
        }
        return LuaValue.valueOf(output, 0, size)
    }

    private fun serialize(value: LuaValue, quote: Char): String = when (value.type()) {
        LuaValue.TSTRING -> quote(value, quote)
        LuaValue.TNUMBER -> if (value.isint()) {
            val number = value.tolong()
            // The parser treats the very top decimal longs as doubles; hex retains all bits.
            if (number >= DECIMAL_LONG_LIMIT || number <= -DECIMAL_LONG_LIMIT)
                "0x${number.toULong().toString(16)}" else number.toString()
        } else value.todouble().toString()
        LuaValue.TBOOLEAN -> value.toboolean().toString()
        else -> "nil"
    }

    private fun quote(value: LuaValue, delimiter: Char): String {
        val string = value.checkstring()
        require(string.rawlen() <= MAX_BYTES) { "Layout value exceeds 128 KiB" }
        return buildString {
            append(delimiter)
            val bytes = string.bytes()
            if (string.isValidUtf8()) {
                for (c in bytes.toString(Charsets.UTF_8)) when (c) {
                    delimiter, '\\' -> append('\\').append(c)
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    in '\u0000'..'\u001f', '\u007f' -> appendByteEscape(c.code)
                    else -> append(c)
                }
            } else {
                for (byte in bytes) appendByteEscape(byte.toInt() and 0xff)
            }
            append(delimiter)
        }
    }

    private fun StringBuilder.appendByteEscape(byte: Int) {
        append('\\').append(byte.toString().padStart(3, '0'))
    }

    private fun LuaString.bytes(): ByteArray = ByteArray(rawlen()).also { copyInto(0, it, 0, it.size) }

    private fun replace(source: String, value: LayoutSource.Value, replacement: LuaValue): String {
        val oldQuote = value.token.text.firstOrNull()?.takeIf { it == '\'' || it == '"' } ?: '"'
        val encoded = serialize(replacement, oldQuote)
        val text = if (value.token == value.last) encoded else {
            // A comment or line break can separate the unary minus from its number.
            val trivia = source.substring(value.token.end, value.last.start)
            if (encoded.startsWith('-')) "-$trivia${encoded.substring(1)}" else trivia + encoded
        }
        return source.replaceRange(value.token.start, value.last.end, text)
    }

    private fun insert(source: String, node: Node, assignment: String): String {
        val last = node.table.fields.last()
        val separator = node.table.fields.asReversed().firstNotNullOfOrNull { it.separator?.text } ?: ","
        if (node.expandingTail != null) {
            // Keep a possibly multivalued final array expression final.
            val anchor = last.token.start
            val indent = lineIndent(source, anchor)
            return if (indent == null) source.replaceRange(anchor, anchor, "$assignment$separator ")
                else source.replaceRange(anchor, anchor, "$assignment$separator${newlineBefore(source, anchor - indent.length)}$indent")
        }
        val close = node.table.last.start
        val closeIndent = lineIndent(source, close)
        val trailing = last.separator?.text.orEmpty()
        val at: Int
        val addition: String
        if (closeIndent != null) {
            at = close - closeIndent.length
            val fieldIndent = node.table.fields.asReversed().firstNotNullOfOrNull { field ->
                lineIndent(source, field.token.start)?.takeIf { it.length > closeIndent.length }
            } ?: "$closeIndent  "
            addition = "$fieldIndent$assignment$trailing${newlineBefore(source, at)}"
        } else {
            at = close
            val spaced = source[close - 1].isWhitespace()
            addition = (if (spaced) "" else " ") + assignment + trailing + (if (spaced) " " else "")
        }
        val updated = source.replaceRange(at, at, addition)
        return if (last.separator != null) updated else updated.replaceRange(last.last.end, last.last.end, separator)
    }

    private fun lineIndent(source: String, position: Int): String? {
        var start = position
        while (start > 0 && (source[start - 1] == ' ' || source[start - 1] == '\t')) start--
        return when (source.getOrNull(start - 1)) {
            null, '\n', '\r' -> source.substring(start, position)
            else -> null
        }
    }

    private fun newlineBefore(source: String, lineStart: Int): String {
        if (lineStart >= 2 && source.substring(lineStart - 2, lineStart) in listOf("\r\n", "\n\r"))
            return source.substring(lineStart - 2, lineStart)
        return if (source.getOrNull(lineStart - 1) == '\r') "\r" else "\n"
    }

    private fun utf8(text: String): ByteArray {
        require(text.length <= MAX_BYTES) { "Layout source or value exceeds 128 KiB" }
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES) { "Layout source or value exceeds 128 KiB" }
        require(bytes.toString(Charsets.UTF_8) == text) { "Expected valid Unicode text" }
        return bytes
    }

    private fun verify(globals: Globals, source: String) {
        // Use UTF-8 text bytes, as the Lua preview does, including supplementary characters.
        globals.load(utf8(source).inputStream(), "@layout_editor", "t", globals)
    }

    private fun success(key: String, value: LuaValue) = LuaTable().apply {
        set("ok", LuaValue.TRUE)
        set(key, value)
    }

    private inline fun report(action: () -> LuaTable): LuaTable = try {
        action()
    } catch (error: Exception) {
        failure(error.message ?: "Cannot edit layout source")
    } catch (_: StackOverflowError) {
        failure("Layout source nesting exceeds parser limits")
    }

    private fun failure(message: String) = LuaTable().apply {
        set("ok", LuaValue.FALSE)
        set("error", message.take(500))
    }
}
