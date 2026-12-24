package com.nekolaska.ide

internal enum class Guide(val title: String, val file: String) {
    API("运行时 API", "nelua_api.html"),
    PROJECT("手机工程与打包", "nelua_project.html"),
    LANGUAGE("语言入门", "nelua_language.html"),
    LAYOUT("布局属性", "nelua_layout.html"),
    LEGACY("Legacy 迁移对照", "nelua_legacy.html"),
    AI("AI 编码参考", "nelua_ai.html")
}

/** Only consumes the fixed, escaped output of render-nelua-help.ps1. Neither
 * search queries nor a WebView URL are used to construct HTML or asset paths. */
internal class HelpBook(read: (String) -> String) {
    class Chapter(val guide: Guide, val anchor: String, val title: String, val body: String) {
        val href = guide.file + if (anchor.isEmpty()) "" else "#$anchor"
        val text = plain(body)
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

    private val css = read("doc.css")
    val chapters = Guide.entries.flatMap { guide ->
        val source = read(guide.file)
        val body = source.substringAfter("<main class=\"markdown-export\">").substringBefore("</main>")
        val headings = heading.findAll(body).toList()
        headings.mapIndexed { i, match ->
            val end = headings.getOrNull(i + 1)?.range?.first ?: body.length
            Chapter(guide, match.groupValues[1], match.groupValues[2], body.substring(match.range.first, end))
        }.also { require(it.first().anchor.isEmpty()) { guide.file } }
    }

    fun lookup(href: String) = chapters.firstOrNull { it.href == href }

    fun search(query: String): List<Chapter> {
        val words = query.trim().take(128).split(space).filter { it.isNotEmpty() }.distinct()
        return chapters.filter { ch ->
            words.all { ch.text.contains(it, ignoreCase = true) || ch.label.contains(it, ignoreCase = true) }
        }.sortedByDescending { ch -> words.count { ch.title.contains(it, ignoreCase = true) } }
    }

    data class Page(val html: String, val snippets: List<String>)

    fun html(current: Chapter) = render(current).html

    fun render(current: Chapter, dark: Boolean = false, accent: Int? = null): Page {
        val i = chapters.indexOf(current)
        val snippets = mutableListOf<String>()
        val body = block.replace(current.body) { match ->
            val language = match.groupValues[1]
            val source = decode(match.groupValues[2])
            val index = snippets.size
            snippets += source
            val content = if (language == "lua" || language == "nelua") GuideCode.highlight(source)
                else match.groupValues[2]
            """<div class="code-block"><div class="code-toolbar"><span>${language.ifEmpty { "代码" }}</span>""" +
                """<a class="copy-code" href="/copy/$i/$index">复制代码</a></div><pre><code>$content</code></pre></div>"""
        }
        val color = accent?.let { ":root { --accent:#%06x; }".format(it and 0xffffff) }.orEmpty()
        // Only the native reader can dispatch this action. Shared static docs have no such URL.
        val contract = if (current.guide == Guide.API && current.anchor.isNotEmpty())
            """<p><a class="contract" href="/contract">复制此接口的 JSON</a></p>""" else ""
        val nav = listOfNotNull(chapters.getOrNull(i - 1), chapters.getOrNull(i + 1))
            .joinToString("") { ch ->
                val direction = if (ch === chapters.getOrNull(i - 1)) "上一篇" else "下一篇"
                """<a href="${ch.href}">$direction ${ch.title}</a>"""
            }
        return Page("""
            <!doctype html><html lang="zh-CN" class="${if (dark) "dark" else "light"}"><head><meta charset="utf-8">
            <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <style>$css
            $color</style></head><body><main class="markdown-export">
            $body
            $contract
            <nav>$nav</nav></main></body></html>
        """.trimIndent(), snippets)
    }

    companion object {
        private val block = Regex("""<pre><code(?: class="language-([a-zA-Z0-9_+-]+)")?>([^<]*)</code></pre>""")
        private val heading = Regex("""<h[123](?: id="([^"]+)")?>([^<]+)</h[123]>""")
        private val tag = Regex("<[^>]+>")
        private val space = Regex("\\s+")
        private fun decode(html: String) = html.replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
        private fun plain(html: String) = decode(tag.replace(html, " ")).replace(space, " ").trim()
    }
}
