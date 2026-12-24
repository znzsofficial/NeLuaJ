package com.nekolaska.editor

import com.nekolaska.language.LuaLexer
import com.nekolaska.language.LuaToken
import com.nekolaska.language.ModernLua
import com.nekolaska.language.NeLuaSource
import com.nekolaska.layout.LayoutClass
import com.nekolaska.layout.LayoutSpec
import com.nekolaska.layout.LayoutSpec.Kind
import com.nekolaska.layout.LayoutSpec.Property
import com.nekolaska.layout.ResourceCatalog

/** One immutable buffer revision. All offsets are UTF-16, end exclusive.
 * Neither reading nor editing evaluates a Lua expression or opens a file. */
object LayoutEdits {
    // No event registry exists in the editor. This marker carries neither source nor callable code.
    private val inertEvent = LayoutClass.Event(0)

    class Problem(val offset: Int, val line: Int, val detail: String) :
        IllegalArgumentException("第 $line 行：$detail")

    /** Exact UTF-16 range of the original value. Event bodies stay in the source,
     * not in the static preview table or the Android event registry. */
    data class Member(val name: String, val start: Int, val end: Int, val line: Int, val event: Boolean)

    class Node internal constructor(
        val index: Int, val parentIndex: Int, val depth: Int,
        val start: Int, val end: Int, val line: Int, val kind: Kind, val widget: LayoutClass?,
        val values: Map<String, String>, val properties: List<Property>,
        internal val ast: LuaAst.Table, val members: List<Member>
    ) {
        val id get() = values["id"]
        val canContain get() = LayoutClass.canContain(kind, widget)
        internal fun key(raw: String) = if (widget == null) raw else LayoutClass.canonical(raw)
    }

    data class Edit(val start: Int, val end: Int, val text: String, val caret: Int) {
        // Provenance belongs to this exact validated splice. A copied or merged
        // edit is intentionally just text, never a reusable candidate model.
        private var validation: Pair<Model, Model>? = null
        internal constructor(change: Edit, before: Model, after: Model) :
            this(change.start, change.end, change.text, change.caret) {
            validation = before to after
        }

        internal fun candidate(before: Model): Model =
            requireNotNull(validation?.takeIf { it.first === before }?.second) { "布局已变化，请重新编辑" }
    }

    class Model internal constructor(
        val nodes: List<Node>, val table: Map<Any, Any>,
        private val text: String, private val tokens: List<LuaToken>, internal val catalog: ResourceCatalog?
    ) {
        internal val source get() = text

        /** Materialize a candidate from the same revision used for validation, never the live editor. */
        internal fun updatedSource(edit: Edit) = text.replaceRange(edit.start, edit.end, edit.text)

        /** Values are plain form input, not fragments of source code. */
        fun edit(node: Node, name: String, value: String): Edit {
            require(nodes.getOrNull(node.index) === node) { "布局已变化，请重新选择控件" }
            val prop = node.properties.singleOrNull { it.name == name }
                ?: throw IllegalArgumentException("${node.kind} 不支持属性 $name")
            require(value.length <= LuaLexer.MAX_BYTES && '\u0000' !in value &&
                Charsets.UTF_8.newEncoder().canEncode(value)) { "属性文本过长或编码无效" }
            val raw = when (prop) {
                Property.text, Property.hint, Property.description -> value
                else -> value.trim()
            }
            val old = node.ast.fields.firstOrNull { it.key?.let { key -> node.key(tokens[key.start].text) } == name }
            val token = old?.let { tokens[it.value.start] }
            val kind = tokens[node.ast.fields.first { it.key == null }.value.start]
            val quote = (token ?: kind).text.first().takeIf { it == '\'' } ?: '"'
            val number = raw.toIntOrNull()
            val code = when {
                prop.accepts(true) -> requireNotNull(raw.toBooleanStrictOrNull()) { "$name 需要布尔值" }.toString()
                number != null && prop.accepts(number) -> number.toString()
                else -> quoted(raw, quote)
            }
            val edit = if (token == null) insert(node.ast, name, code)
                else Edit(token.start, token.end, code, token.start + code.length)
            val expected = if (number != null && prop.accepts(number)) number.toString() else raw
            return verify(node, name, edit, expected)
        }

        /** The form supplies one Lua scalar literal. Only the IDE's event template
         * action can add a function, and existing callbacks must be edited in Sora. */
        internal fun editMember(node: Node, name: String, literal: String, event: Boolean = false): Edit {
            require(nodes.getOrNull(node.index) === node && node.widget != null) { "请重新选择 Java 控件" }
            require(Property.named(node.key(name)) == null && LayoutClass.extra(name, if (event) inertEvent else 0)) {
                "请使用对应的布局属性编辑器"
            }
            val previous = node.members.singleOrNull { it.name == name }
            require(previous?.event != true && (!event || previous == null)) { "请在源码中修改已有事件" }
            val raw = literal.trim()
            require(raw.isNotEmpty() && raw.length <= LuaLexer.MAX_BYTES && '\u0000' !in raw &&
                Charsets.UTF_8.newEncoder().canEncode(raw)) { "需要有效的属性值" }
            val edit = if (previous == null) insert(node.ast, name, raw)
                else Edit(previous.start, previous.end, raw, previous.start + raw.length)
            val candidate = parse(updatedSource(edit), catalog)
            val result = candidate.nodes.getOrNull(node.index)?.members?.singleOrNull { it.name == name }
            require(result != null && result.event == event && result.end == edit.caret &&
                result.start == result.end - raw.length && candidate.nodes.size == nodes.size) {
                "请输入单个静态值，字符串需加引号"
            }
            return validated(edit, candidate)
        }

        fun remove(node: Node, name: String): Edit {
            require(nodes.getOrNull(node.index) === node) { "布局已变化，请重新选择控件" }
            val field = node.ast.fields.singleOrNull { it.key?.let { key -> node.key(tokens[key.start].text) } == name }
                ?: throw IllegalArgumentException("没有可重置的属性 $name")
            var start = tokens[field.start].start
            var end = tokens[field.stop - 1].end
            val after = tokens[field.stop]
            val separated = after.text == "," || after.text == ";"
            if (separated) {
                end = after.end
            } else {
                val before = tokens[field.start - 1]
                require(before.text == "," || before.text == ";") { "无法确认属性分隔符" }
                start = before.start
            }
            require("--" !in text.substring(start, tokens[field.value.start].start) &&
                "--" !in text.substring(tokens[field.stop - 1].end, end)) {
                "属性内含注释，请在源码中重置"
            }
            if (separated) {
                val margin = text.lastIndexOfAny(charArrayOf('\n', '\r'), start) + 1
                while (text.getOrNull(end) == ' ' || text.getOrNull(end) == '\t') end++
                val newline = text.getOrNull(end)
                if ((newline == '\r' || newline == '\n') && text.substring(margin, start).isBlank()) {
                    start = margin
                    end++
                    if (text.getOrNull(end) == (if (newline == '\r') '\n' else '\r')) end++
                }
            }
            return verify(node, name, Edit(start, end, "", start), null)
        }

        fun appendChild(parent: Node, kind: Kind, id: String, caption: String): Edit {
            require(nodes.getOrNull(parent.index) === parent) { "布局已变化，请重新选择控件" }
            require(parent.canContain) { "${parent.widget?.name ?: parent.kind} 不能添加子控件" }
            require(parent.widget?.textField() != true) { LayoutClass.FIELD_CHILD }
            val child = linkedMapOf<Any, Any>(1 to kind.name)
            if (id.isNotEmpty()) {
                require(Property.id.accepts(id) && nodes.none { it.id == id }) { "控件 id 无效或重复" }
                child["id"] = id
            }
            if (kind.label() && caption.isNotEmpty()) {
                require(caption.length <= LuaLexer.MAX_BYTES && '\u0000' !in caption &&
                    Charsets.UTF_8.newEncoder().canEncode(caption)) { "控件文字过长或编码无效" }
                child[if (kind == Kind.Input) "hint" else "text"] = caption
            }

            val fields = parent.ast.fields
            val tail = fields.last()
            val end = tokens[tail.stop - 1].end
            val following = tokens[tail.stop]
            val trailing = following.text == "," || following.text == ";"
            val separator = if (trailing) following.text else if (tokens[tail.start - 1].text == ";") ";" else ","
            val at = if (trailing) following.end else end
            val gap = text.substring(at, parent.end - 1)
            require("--" !in text.substring(end, at) && gap.isBlank()) { "末尾注释归属不明确，请在源码中处理" }
            val quote = tokens[fields.first { it.key == null }.start].text.first().takeIf { it == '\'' } ?: '"'
            val assignment = fields.lastOrNull { it.key != null }?.let {
                text.substring(tokens[it.start].end, tokens[it.value.start].start)
                    .takeIf { space -> space.matches(Regex("[ \\t]*=[ \\t]*")) }
            } ?: " = "
            val space = if (fields.size > 1 && tokens[tail.start - 1].end == tokens[tail.start].start) "" else " "
            val code = child.entries.joinToString(separator + space, "{", "}") { (key, value) ->
                (if (key is String) key + assignment else "") + quoted(value as String, quote)
            }
            val newline = Regex("\\r\\n|\\n\\r|[\\r\\n]").find(gap)
            val prefix = if (newline == null) space else {
                val indent = fields.asReversed().firstNotNullOfOrNull {
                    val pos = tokens[it.start].start
                    text.substring(lineStart(pos), pos).takeIf { margin -> margin.isBlank() }
                } ?: (gap.substringAfterLast('\n').substringAfterLast('\r') + "    ")
                newline.value + indent
            }
            val before = (if (trailing) "" else separator) + prefix
            val edit = Edit(at, at, before + code + (if (trailing) separator else ""), at + before.length)
            return structure(parent, edit) { it.add(child) }
        }

        private fun lineStart(pos: Int) = text.lastIndexOfAny(charArrayOf('\r', '\n'), pos) + 1

        private fun parentOf(node: Node): Node {
            require(nodes.getOrNull(node.index) === node) { "布局已变化，请重新选择控件" }
            return requireNotNull(nodes.getOrNull(node.parentIndex)) { "不能移动或删除根控件" }
        }

        // Inspect only trivia beside this field. Comments and string contents inside
        // the subtree belong to it and move verbatim with the braces.
        private fun checkBoundary(parent: Node, node: Node) {
            val fields = parent.ast.fields
            val i = fields.indexOfFirst { it.value === node.ast }
            val left = tokens[fields[i - 1].stop - 1].end
            val right = fields.getOrNull(i + 1)?.let { tokens[it.start].start } ?: (parent.end - 1)
            require("--" !in text.substring(left, node.start) && "--" !in text.substring(node.end, right)) {
                "控件旁的注释归属不明确，请在源码中处理"
            }
        }

        fun moveChild(node: Node, delta: Int): Edit {
            val parent = parentOf(node)
            require(delta == -1 || delta == 1) { "只能上下移动一位" }
            val siblings = nodes.filter { it.parentIndex == parent.index }
            val index = siblings.indexOf(node)
            val other = requireNotNull(siblings.getOrNull(index + delta)) { "已到同级控件边界" }
            checkBoundary(parent, node)
            checkBoundary(parent, other)
            val first = if (delta < 0) other else node
            val last = if (delta < 0) node else other
            val middle = text.substring(first.end, last.start)
            val moved = text.substring(last.start, last.end) + middle + text.substring(first.start, first.end)
            val caret = if (delta < 0) first.start else first.start + last.end - last.start + middle.length
            return structure(parent, Edit(first.start, last.end, moved, caret)) {
                it.add(index + delta, it.removeAt(index))
            }
        }

        fun removeChild(node: Node): Edit {
            val parent = parentOf(node)
            checkBoundary(parent, node)
            val index = nodes.take(node.index).count { it.parentIndex == parent.index }
            val after = tokens[node.ast.stop]
            val separated = after.text == "," || after.text == ";"
            var start = node.start
            var end = if (separated) after.end else node.end
            val margin = lineStart(start)
            var next = end
            while (text.getOrNull(next) == ' ' || text.getOrNull(next) == '\t') next++
            val newline = text.getOrNull(next)
            if (separated) {
                if ((newline == '\r' || newline == '\n') && text.substring(margin, start).isBlank()) {
                    start = margin
                    end = next + 1
                    if (text.getOrNull(end) == (if (newline == '\r') '\n' else '\r')) end++
                } else if (text.getOrNull(next) != '}') end = next
            } else {
                start = tokens[node.ast.start - 1].start
            }
            return structure(parent, Edit(start, end, "", start)) { it.removeAt(index) }
        }

        private fun structure(parent: Node, edit: Edit, change: (MutableList<Any>) -> Unit): Edit {
            // Build the expected typed table independently of the source splice.
            // Integer slot 1 is the kind, and children occupy consecutive slots from 2.
            // parse() inserts entries in source order, visiting tables in preorder.
            var index = 0
            fun expected(current: Map<*, *>): Map<Any, Any> {
                val result = linkedMapOf<Any, Any>()
                val target = index++ == parent.index
                for ((key, value) in current) {
                    result[requireNotNull(key)] = if (value is Map<*, *>) expected(value) else requireNotNull(value)
                }
                if (target) {
                    val children = mutableListOf<Any>()
                    while (true) children.add(result.remove(children.size + 2) ?: break)
                    change(children)
                    children.forEachIndexed { i, child -> result[i + 2] = child }
                }
                return result
            }
            val updated = parse(updatedSource(edit), catalog)
            require(updated.table == expected(table)) { "修改后布局结构与预期不一致" }
            if (catalog == null) LayoutSpec.parse(updated.table)
            else for (night in listOf(false, true))
                LayoutSpec.parse(updated.table, LayoutSpec.Resources(catalog, "", night))
            return Edit(edit, this, updated)
        }

        private fun verify(node: Node, name: String, edit: Edit, expected: String?): Edit {
            val candidate = updatedSource(edit)
            val updated = parse(candidate, catalog)
            require(updated.nodes.size == nodes.size && updated.nodes[node.index].values[name] == expected) {
                "修改后的属性与预期不一致"
            }
            return validated(edit, updated, node.widget != null)
        }

        private fun validated(edit: Edit, updated: Model, javaWidget: Boolean = true): Edit {
            if (catalog != null) {
                for (night in listOf(false, true))
                    LayoutSpec.parse(updated.table, LayoutSpec.Resources(catalog, "", night))
            } else if (javaWidget) LayoutSpec.parse(updated.table)
            return Edit(edit, this, updated)
        }

        private fun insert(node: LuaAst.Table, name: String, code: String): Edit {
            // Append to the scalar header, ahead of child views. Keep existing
            // separators and comments, including comments on the previous line.
            val fields = node.fields.takeWhile { it.value !is LuaAst.Table }
            val tail = fields.last()
            val end = tokens[tail.stop - 1].end
            val next = tokens[tail.stop]
            val separated = next.text == "," || next.text == ";"
            val delimiter = if (separated) next.text else tokens.getOrNull(tail.start - 1)?.text
                ?.takeIf { it == ";" } ?: ","
            val assignment = fields.lastOrNull { it.key != null }?.let {
                text.substring(tokens[it.start].end, tokens[it.value.start].start)
                    .takeIf { gap -> gap.matches(Regex("[ \\t]*=[ \\t]*")) }
            } ?: " = "
            val field = name + assignment + code
            val at = if (separated) next.end else end
            val after = if (separated) tokens[tail.stop + 1] else next
            val gap = text.substring(at, after.start)
            // A newline inside a long comment is never an insertion point.
            val newline = Regex("\\r\\n|\\n\\r|[\\r\\n]").find(gap, gap.indexOfLast { !it.isWhitespace() } + 1)
            if (newline == null) {
                val prefix = if (!separated) delimiter else ""
                val space = if (gap.isEmpty() && fields.size > 1) "" else " "
                val item = prefix + space + field
                return Edit(at, at, item + if (separated) delimiter else "", at + item.length)
            }
            val lineStart = at + newline.range.last + 1
            val fieldStart = tokens[tail.start].start
            val indent = text.substring(text.lastIndexOfAny(charArrayOf('\r', '\n'), fieldStart) + 1, fieldStart)
            val margin = if (indent.isBlank()) indent else {
                val following = gap.substring(newline.range.last + 1).takeWhile { it == ' ' || it == '\t' }
                if (after.text == "}") following + "    " else following
            }
            val start = if (separated) lineStart else at
            val item = (if (separated) "" else delimiter + text.substring(at, lineStart)) + margin + field
            return Edit(start, lineStart, item + (if (separated) delimiter else "") + newline.value,
                start + item.length)
        }
    }

    private fun quoted(raw: String, quote: Char) = buildString {
        append(quote)
        for (ch in raw) when (ch) {
            '\\', quote -> append('\\').append(ch)
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (ch.code < 32) append('\\').append(ch.code.toString().padStart(3, '0')) else append(ch)
        }
        append(quote)
    }

    fun parse(text: String, catalog: ResourceCatalog? = null): Model = parse(text, catalog, null)

    internal fun parse(text: String, catalog: ResourceCatalog?, classes: JavaCatalog?): Model {
        val result = ModernLua.analyze(text)
        result.issues.firstOrNull()?.let {
            val at = it.offset.coerceIn(0, text.length)
            throw Problem(at, NeLuaSource.line(text, at), it.message)
        }
        val parsed = result.parsed ?: throw Problem(0, 1, "无法解析布局")
        val tokens = parsed.tokens
        fun problem(index: Int, message: String): Nothing {
            val token = tokens.getOrNull(index)
            throw Problem(token?.start ?: 0, token?.line ?: 1, message)
        }
        val statements = parsed.tree.statements
        val statement = statements.lastOrNull() as? LuaAst.Return
        val root = statement?.values?.singleOrNull() as? LuaAst.Table
        if (root == null || statements.dropLast(1).any { it !is LuaAst.Import })
            problem(0, "布局模块只支持静态 import 和 return { … }")
        val imports = LayoutImports.resolve(parsed, classes)
        LayoutAssistance.inspect(parsed).firstOrNull()?.let {
            throw Problem(it.start, NeLuaSource.line(text, it.start), it.message)
        }
        val nodes = mutableListOf<Node>()
        fun table(node: LuaAst.Table, parent: Node?): Map<Any, Any> {
            val depth = (parent?.depth ?: -1) + 1
            if (depth >= 24 || nodes.size >= 256 || node.fields.size > 272)
                problem(node.start, "布局嵌套过深或控件过多")
            val first = node.fields.firstOrNull { it.key == null }?.value ?: problem(node.start, "缺少控件名称")
            val widget = if (first is LuaAst.Name) imports[tokens[first.start].text]
                ?: problem(first.start, "请先导入支持的控件类") else null
            val orientation = if (widget == null) null else node.fields.firstOrNull {
                it.key?.let { key -> tokens[key.start].text } == "orientation"
            }?.value
            val kind = if (widget != null && orientation != null) {
                if (orientation !is LuaAst.Literal) problem(orientation.start, "orientation 需要静态方向")
                val token = tokens[orientation.start]
                val direction = if (token.kind == "number") token.text.toIntOrNull() else token.literal
                try { widget.oriented(direction, widget.name) }
                catch (_: IllegalArgumentException) {
                    problem(orientation.start, "只有线性布局可设置 orientation，值为 vertical、horizontal、1 或 0")
                }
            } else Kind.named(widget ?: tokens[first.start].literal) ?: problem(first.start, "未知布局控件")
            val entries = linkedMapOf<Any, Any>()
            val values = linkedMapOf<String, String>()
            val members = mutableListOf<Member>()
            val start = tokens[node.start]
            val current = Node(nodes.size, parent?.index ?: -1, depth, start.start,
                tokens[node.stop - 1].end, start.line, kind, widget, values,
                Property.values().filter { it.allowed(kind, parent?.kind, widget) }, node, members)
            nodes.add(current)
            var index = 1
            for (field in node.fields) {
                if (field.computed) problem(field.start, "不支持计算键")
                val key = field.key?.let { tokens[it.start].text } ?: index++
                if (key in entries) problem(field.start, "重复属性 $key")
                val value = field.value
                if (key is Int && key > 1 && (!current.canContain || value !is LuaAst.Table))
                    problem(value.start, "${widget?.name ?: kind} 此处不支持该子项")
                if (key is String && value is LuaAst.Table) problem(value.start, "$key 不支持表值")
                val token = tokens[value.start]
                val item = when {
                    key == 1 && widget != null -> widget
                    value is LuaAst.Table -> table(value, current)
                    widget != null && key is String && value is LuaAst.FunctionExpr &&
                        LayoutClass.extra(key, inertEvent) -> inertEvent
                    value !is LuaAst.Literal -> null
                    token.text == "true" -> true
                    token.text == "false" -> false
                    token.kind == "number" -> token.text.toIntOrNull() ?: if (widget != null &&
                        key is String && Property.named(current.key(key)) == null)
                        token.text.toDoubleOrNull()?.takeIf { it.isFinite() } else null
                    token.kind == "string" -> {
                        if (!token.text.startsWith('[') && !safeQuoted(token.text))
                            problem(value.start, "请直接使用 UTF-8 文本或长字符串")
                        token.literal as? String
                    }
                    else -> null
                } ?: problem(value.start, "预览只支持静态属性，导入控件的事件可使用函数字面量")
                entries[key] = item
                if (key is String) {
                    // Keep the renderer's original map intact and expose canonical keys in the editor.
                    val property = current.key(key)
                    if (widget != null && Property.named(property) == null) {
                        // FunctionExpr.start is the function keyword for async function,
                        // but already includes the modifier for an async arrow.
                        val firstValue = if (value is LuaAst.FunctionExpr && value.async &&
                            tokens.getOrNull(value.start - 1)?.text == "async") tokens[value.start - 1] else token
                        members.add(Member(key, firstValue.start, tokens[value.stop - 1].end,
                            firstValue.line, item === inertEvent))
                    }
                    val display = if (item === inertEvent) "事件函数（预览不执行）" else item.toString()
                    if (values.put(property, display) != null) problem(field.start, "重复属性 $property")
                    if (item is String && Property.referenceType(item) != null) {
                        if (!item.substringAfter('/').matches(Regex("[a-zA-Z_][a-zA-Z_0-9]{0,63}")))
                            problem(value.start, "无效的资源名称")
                        try {
                            Property.named(property)?.let { catalog?.validate(item, it) }
                        } catch (failure: IllegalArgumentException) {
                            problem(value.start, failure.message ?: "无法解析布局资源")
                        }
                    }
                }
            }
            return entries
        }
        val tree = table(root, null)
        return Model(nodes, tree, text, tokens, catalog)
    }

    // Lua numeric escapes represent bytes. Android strings cannot round-trip
    // an arbitrary byte sequence, so only ASCII byte escapes are unambiguous.
    private fun safeQuoted(raw: String): Boolean {
        var i = 1
        while (i < raw.lastIndex) {
            when (raw[i++]) {
                '\n', '\r' -> return false
                '\\' -> when (raw[i++]) {
                    in '0'..'9' -> {
                        val start = i - 1
                        while (i - start < 3 && raw[i] in '0'..'9') i++
                        if (raw.substring(start, i).toInt() > 127) return false
                    }
                    'z' -> while (raw[i] in " \r\n\t\u000b\u000c") i++
                    '\r' -> if (raw[i] == '\n') i++
                }
            }
        }
        return true
    }
}
