package com.nekolaska.ide

import com.nekolaska.config.JsonSyntax
import org.json.JSONObject
import org.json.JSONTokener

/** Every edit replaces spans of one validated snapshot. Neither numbers nor
 * untouched strings ever pass through a serializer. */
internal class JsonTree private constructor(val source: String, val root: Node) {
    enum class Type(val title: String, val initial: String) {
        OBJECT("对象", "{}"), ARRAY("数组", "[]"), STRING("字符串", ""),
        NUMBER("数字", "0"), BOOLEAN("布尔", "true"), NULL("空值", "null");
        val container get() = this == OBJECT || this == ARRAY
    }

    class Node internal constructor(
        val type: Type, val key: String?, val keyStart: Int, val keyEnd: Int,
        val start: Int, val end: Int, val children: List<Node>
    ) {
        var parent: Node? = null
            private set
        var index = 0
            private set
        init { children.forEachIndexed { i, child -> child.parent = this; child.index = i } }
        val first get() = if (key == null) start else keyStart
        val label get() = key?.ifEmpty { "\"\"" } ?: if (parent == null) "根节点" else "[$index]"
    }

    private val newline = if ("\r\n" in source) "\r\n" else "\n"

    fun raw(node: Node) = source.substring(node.start, node.end)

    /** Value shown in a type-specific input. Strings are edited as plain text. */
    fun input(node: Node): String = if (node.type == Type.STRING)
        JSONTokener(source.substring(node.start + 1, node.end)).nextString('"') else raw(node)

    fun search(query: String): List<Node> = buildList {
        fun visit(node: Node) {
            if (node.label.contains(query, true) ||
                !node.type.container && input(node).contains(query, true)) add(node)
            node.children.forEach(::visit)
        }
        visit(root)
    }

    private fun checkOwner(node: Node) {
        require(generateSequence(node) { it.parent }.last() === root) { "JSON 已变化，请重新选择节点" }
    }

    private fun encode(type: Type, text: String): String {
        if (type == Type.STRING) return JSONObject.quote(text)
        val value = text.trim()
        require(parse(value).root.type == type) { "请填写有效的" + type.title }
        return value
    }

    fun edit(node: Node, key: String?, type: Type, text: String): JsonTree {
        checkOwner(node)
        require((key == null) == (node.key == null)) { "只允许修改对象的键名" }
        val value = if (node.type == type && input(node) == text) raw(node) else encode(type, text)
        val head = if (key == node.key) source.substring(node.first, node.start)
            else JSONObject.quote(key) + source.substring(node.keyEnd, node.start)
        return parse(source.replaceRange(node.first, node.end, head + value))
    }

    fun remove(node: Node): JsonTree {
        checkOwner(node)
        val parent = requireNotNull(node.parent) { "不能删除根节点" }
        val next = parent.children.getOrNull(node.index + 1)
        val previous = parent.children.getOrNull(node.index - 1)
        val start = if (next == null && previous != null) previous.end else node.first
        return parse(source.removeRange(start, next?.first ?: node.end))
    }

    fun add(parent: Node, key: String?, type: Type, text: String): JsonTree {
        checkOwner(parent)
        require(parent.type.container && (parent.type == Type.OBJECT) == (key != null)) { "请选择对象或数组" }
        val last = parent.children.lastOrNull()
        val at = last?.end ?: (parent.start + 1)
        val first = parent.children.firstOrNull()
        val leading = source.substring(parent.start + 1, first?.first ?: (parent.end - 1))
        val gap = when {
            '\n' in leading && first == null -> leading + "  "
            '\n' in leading -> leading
            last == null -> ""
            else -> " "
        }
        val head = if (key == null) "" else JSONObject.quote(key) + ": "
        val entry = (if (last == null) "" else ",") + gap + head + encode(type, text)
        return parse(source.replaceRange(at, at, entry))
    }

    fun formatted(indent: String = "  "): String {
        require(indent.length in 1..16 && indent.all { it == ' ' || it == '\t' }) { "无效的缩进" }
        val out = StringBuilder()
        fun write(node: Node, depth: Int) {
            if (node.key != null) out.append(source, node.keyStart, node.keyEnd).append(": ")
            if (!node.type.container) out.append(source, node.start, node.end)
            else {
                out.append(source[node.start])
                node.children.forEachIndexed { index, child ->
                    if (index != 0) out.append(',')
                    out.append(newline).append(indent.repeat(depth + 1))
                    write(child, depth + 1)
                }
                if (node.children.isNotEmpty()) out.append(newline).append(indent.repeat(depth))
                out.append(source[node.end - 1])
            }
            require(out.length <= LIMIT) { "格式化后超出大小限制" }
        }
        if (source.startsWith('\uFEFF')) out.append('\uFEFF')
        write(root, 0)
        if (source.endsWith('\n')) out.append(newline)
        return out.toString().also { require(it.toByteArray().size <= LIMIT) { "格式化后超出大小限制" } }
    }

    companion object {
        private const val LIMIT = 1024 * 1024
        fun parse(source: String): JsonTree {
            val levels = mutableMapOf<Int, MutableList<Node>>()
            var count = 0
            val result = JsonSyntax.inspect(source, { Thread.currentThread().isInterrupted }, LIMIT) {
                    depth, key, ks, ke, start, end ->
                require(++count <= 32_768) { "JSON 节点超过 32768 个，请使用源码编辑" }
                val type = when (source[start]) {
                    '{' -> Type.OBJECT
                    '[' -> Type.ARRAY
                    '"' -> Type.STRING
                    'n' -> Type.NULL
                    't', 'f' -> Type.BOOLEAN
                    else -> Type.NUMBER
                }
                val children = levels.remove(depth + 1).orEmpty()
                levels.getOrPut(depth) { mutableListOf() }.add(Node(type, key, ks, ke, start, end, children))
            }
            requireNotNull(result) { "JSON 超过 1 MiB、嵌套过深或编码无效" }
            require(result.line == 0) {
                "第 " + result.line + " 行  " + if (result.message == "Duplicate JSON key") "键名重复" else result.message
            }
            return JsonTree(source, levels.getValue(0).single())
        }
    }
}
