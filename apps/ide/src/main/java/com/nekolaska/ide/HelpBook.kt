package com.nekolaska.ide

import org.json.JSONArray
import org.json.JSONObject

internal enum class Guide(val title: String, val file: String) {
    API("运行时 API", "nelua_api.html"),
    PROJECT("手机工程与打包", "nelua_project.html"),
    LANGUAGE("语言入门", "nelua_language.html"),
    LAYOUT("布局属性", "nelua_layout.html"),
    LEGACY("Legacy 迁移对照", "nelua_legacy.html"),
    AI("AI 编码参考", "nelua_ai.html")
}

internal class HelpBook(read: (String) -> String) {
    data class Run(val text: String, val bold: Boolean = false, val italic: Boolean = false,
                   val code: Boolean = false, val href: String? = null)

    sealed interface Block
    data class Text(val runs: List<Run>, val style: String = "", val prefix: String = "") : Block
    data class Code(val language: String, val source: String) : Block
    data class Table(val rows: List<List<List<Run>>>) : Block

    class Chapter(val guide: Guide, val anchor: String, val title: String, val blocks: List<Block>) {
        val href = guide.file + if (anchor.isEmpty()) "" else "#$anchor"
        val text = buildString {
            append(title)
            for (block in blocks) {
                append(' ')
                when (block) {
                    is Text -> {
                        append(block.prefix)
                        block.runs.forEach { append(it.text) }
                    }
                    is Code -> append(block.source)
                    is Table -> for (row in block.rows) for (cell in row) {
                        cell.forEach { append(it.text) }
                        append(' ')
                    }
                }
            }
        }.replace(space, " ").trim()
        val label = if (anchor.isEmpty()) guide.title else "$title（${guide.title}）"

        fun excerpt(query: String): String {
            val at = query.trim().split(space).firstNotNullOfOrNull { word ->
                text.indexOf(word, ignoreCase = true).takeIf { it >= 0 }
            } ?: 0
            var start = (at - 22).coerceAtLeast(0)
            if (start > 0 && text[start].isLowSurrogate()) start--
            var end = (start + 100).coerceAtMost(text.length)
            if (end < text.length && text[end].isLowSurrogate()) end--
            return (if (start > 0) "…" else "") + text.substring(start, end) + if (end < text.length) "…" else ""
        }
    }

    // Keep the original href for saved positions and cross-guide links.
    val chapters = Guide.entries.flatMap { guide ->
        val asset = guide.file.removeSuffix(".html") + ".json"
        val root = JSONObject(read(asset))
        require(root.get("version") == 1) { "Unsupported guide version: $asset" }
        val anchors = mutableSetOf<String>()
        root.getJSONArray("chapters").objects { chapter ->
            val anchor = chapter.string("anchor")
            require(anchors.add(anchor)) { "Duplicate anchor: $asset#$anchor" }
            Chapter(guide, anchor, chapter.string("title"), chapter.getJSONArray("blocks").objects(::block))
        }.also { require(it.firstOrNull()?.anchor == "") { "Missing guide root: $asset" } }
    }

    fun lookup(href: String) = chapters.firstOrNull { it.href == href }

    fun search(query: String): List<Chapter> {
        val words = query.trim().take(128).split(space).filter { it.isNotEmpty() }.distinct()
        return chapters.filter { ch ->
            words.all { ch.text.contains(it, ignoreCase = true) || ch.label.contains(it, ignoreCase = true) }
        }.sortedByDescending { ch -> words.count { ch.title.contains(it, ignoreCase = true) } }
    }

    companion object {
        private val space = Regex("\\s+")

        private fun <T> JSONArray.objects(parse: (JSONObject) -> T) = List(length()) { parse(getJSONObject(it)) }
        private fun JSONObject.string(key: String) = get(key) as? String ?: error("Expected string: $key")
        private fun JSONObject.optional(key: String) = if (has(key)) string(key) else null
        private fun JSONObject.flag(key: String): Boolean {
            if (!has(key)) return false
            require(get(key) == true) { key }
            return true
        }

        private fun JSONArray.runs() = objects {
            Run(it.string("text"), it.flag("bold"), it.flag("italic"), it.flag("code"), it.optional("href"))
        }

        private fun block(value: JSONObject): Block = when (val type = value.string("type")) {
            "text" -> {
                val style = value.optional("style")
                require(style == null || style == "quote" || style == "heading" || style == "item") { "Invalid style: $style" }
                Text(value.getJSONArray("runs").runs(), style.orEmpty(), value.optional("prefix").orEmpty())
            }
            "code" -> Code(value.string("language"), value.string("source"))
            "table" -> {
                val rows = value.getJSONArray("rows")
                require(rows.length() > 0) { "Missing table header" }
                val columns = rows.getJSONArray(0).length()
                require(columns > 0) { "Empty table header" }
                Table(List(rows.length()) { i ->
                    val row = rows.getJSONArray(i)
                    require(row.length() == columns) { "Inconsistent table columns" }
                    List(row.length()) { j -> row.getJSONArray(j).runs() }
                })
            }
            else -> error("Unknown block: $type")
        }
    }
}
