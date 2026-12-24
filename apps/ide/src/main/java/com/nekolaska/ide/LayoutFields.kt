package com.nekolaska.ide

import com.nekolaska.editor.LayoutEdits.Node
import com.nekolaska.editor.LuaAstParser
import com.nekolaska.layout.LayoutSpec.Property

/** Titles and input affordances only. LayoutSpec and LayoutEdits own validation. */
internal object LayoutFields {
    /** Editor endpoints are UTF-16 offsets. A range spanning siblings selects their container. */
    fun selected(nodes: List<Node>, caret: Int, anchor: Int): Node? {
        val from = minOf(caret, anchor)
        val to = maxOf(caret, anchor)
        return nodes.filter { it.start <= from && from < it.end && to <= it.end }
            .maxByOrNull { it.depth }
    }

    fun snippet(source: String): String {
        if (source.length <= 600) return source
        val start = if (source[299].isHighSurrogate()) 299 else 300
        val end = source.length - 240
        return source.take(start) + "…（节选）…" + source.substring(
            if (source[end].isLowSurrogate()) end + 1 else end)
    }

    fun name(property: Property) = when (property) {
        Property.id -> "标识"
        Property.style -> "样式"
        Property.padding -> "内边距"
        Property.gap -> "子项间距"
        Property.width -> "宽度"
        Property.height -> "高度"
        Property.weight -> "权重"
        Property.text -> "文字"
        Property.textSize -> "字号"
        Property.bold -> "粗体"
        Property.textColor -> "文字颜色"
        Property.background -> "背景颜色"
        Property.hint -> "输入提示"
        Property.singleLine -> "单行输入"
        Property.checked -> "选中"
        Property.enabled -> "启用"
        Property.src -> "图片来源"
        Property.description -> "无障碍描述"
        Property.scale -> "缩放方式"
    }

    fun displayType(node: Node) = node.widget?.name?.substringAfterLast('.') ?: node.kind.name
    fun javaType(node: Node) = node.widget?.name ?: node.kind.viewClassName()
    fun title(node: Node) = displayType(node) + (node.id?.let { "  #$it" } ?: "")

    data class Copy(val label: String, val value: String)

    fun copies(node: Node): List<Copy> = buildList {
        node.id?.let { id ->
            val quoted = LuaAstParser.reserved(id) || id == "global"
            add(Copy("控件引用", if (quoted) "views[\"$id\"]" else "views.$id"))
            add(Copy("控件 ID", id))
        }
        val type = javaType(node)
        add(Copy("控件 Java 类型", type))
        if (node.depth == 0 && node.widget == null && node.kind.rootClassName() != type)
            add(Copy("loadlayout 返回类型", node.kind.rootClassName()))
    }

    fun choices(property: Property): List<String> = when (property) {
        Property.bold, Property.checked, Property.singleLine, Property.enabled -> listOf("true", "false")
        Property.scale -> listOf("fit", "crop", "center")
        Property.width, Property.height -> listOf("match", "wrap")
        else -> emptyList()
    }

    fun hint(property: Property) = buildString {
        append(when (property) {
            Property.text, Property.hint, Property.description -> "直接输入文字，保留首尾空格和换行"
            Property.id -> "字母或下划线开头，可含数字，全页唯一"
            else -> property.detail
        })
        val type = property.resourceType()
        if (type != null && property != Property.style) append("\n可引用 @$type/名称")
        if (type == "color" || type == "dimen") append(" 或 ?$type/名称")
    }
}
