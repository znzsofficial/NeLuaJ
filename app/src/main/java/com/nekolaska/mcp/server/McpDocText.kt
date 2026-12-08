package com.nekolaska.mcp.server

internal data class McpDocSection(val title: String, val level: Int, val text: String, val parents: List<String> = emptyList())
internal data class McpDocText(
    val title: String, val language: String, val sections: List<McpDocSection>,
    val linkTargets: List<String> = emptyList()
)

private data class Heading(val title: String, val level: Int, val start: Int, val end: Int)

private val han = Regex("[\u3400-\u4dbf\u4e00-\u9fff]")
private val englishWords = Regex("[A-Za-z]+")
private val spaces = Regex("\\s+")
private val blankLines = Regex("\n{3,}")
private val markdownHeading = Regex("""^ {0,3}(#{1,6})[ \t]+(.+?)(?:[ \t]+#+)?[ \t]*$""")
private val markdownFence = Regex("""^ {0,3}(`{3,}|~{3,})(.*)$""")

// The bundled HTML is a static export with main, headings, lists, tables and pre/code.
// Page navigation contributes links, while section text stays focused on prose and code.
private const val ATTRIBUTES = """(?:[^"'<>]++|"[^"]*"|'[^']*')*+"""
private const val TAG_END = """(?=[\s/>])$ATTRIBUTES>"""
private val hiddenHtml = Regex("""(?is)<!--.*?(?:-->|\z)|<(script|style|template|noscript)$TAG_END.*?(?:</\1\s*>|\z)""")
private val navHtml = Regex("""(?is)<nav$TAG_END.*?</nav\s*>""")
private val mainHtml = Regex("""(?is)<main$TAG_END(.*?)</main\s*>""")
private val bodyHtml = Regex("""(?is)<body$TAG_END(.*?)</body\s*>""")
private val titleHtml = Regex("""(?is)<title$TAG_END(.*?)</title\s*>""")
private val headingHtml = Regex("""(?is)<h([1-6])$TAG_END(.*?)</h\1\s*>""")
private val preHtml = Regex("""(?is)<pre$TAG_END(.*?)</pre\s*>""")
private val inlineCodeHtml = Regex("""(?is)<code$TAG_END.*?</code\s*>""")
private val tagHtml = Regex("""(?i)<(/?)([a-z][a-z0-9:-]*)$TAG_END""")
private val attributeHtml = Regex("""\s+([^\s"'<>/=]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+)))?""")
private val codeLanguage = Regex("""\blanguage-([A-Za-z0-9_+-]+)""")
private val htmlEntity = Regex("""&(#(?:[xX][0-9a-fA-F]+|[0-9]+)|[a-zA-Z][a-zA-Z0-9]*);""")
private val namedEntities = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to "\u00a0")

internal fun prefersChineseDocs(query: String): Boolean = han.containsMatchIn(query)

internal fun parseMcpDocHtml(source: String, fallbackTitle: String): McpDocText {
    val page = hiddenHtml.replace(source, "")
    val body = bodyHtml.find(page)?.groupValues?.get(1) ?: page
    val html = navHtml.replace(page, "")
    val main = mainHtml.find(html)?.groupValues?.get(1) ?: bodyHtml.find(html)?.groupValues?.get(1) ?: html
    val headings = headingHtml.findAll(main).map { match ->
        Heading(htmlLabel(match.groupValues[2]), match.groupValues[1].toInt(), match.range.first, match.range.last + 1)
    }.toList()
    val pageTitle = titleHtml.find(html)?.groupValues?.get(1)?.let(::htmlLabel)
    val title = pageTitle?.takeIf { it.isNotEmpty() } ?: headings.firstOrNull()?.title ?: fallbackTitle
    // Exported lang attributes may be stale. Compare prose, excluding code and markup.
    val prose = htmlLabel(inlineCodeHtml.replace(preHtml.replace(main, " "), " "))
    return splitSections(main, title, prose, headings, ::renderHtml).copy(linkTargets = htmlLinkTargets(body))
}

internal fun parseMcpDocMarkdown(source: String, fallbackTitle: String): McpDocText {
    val headings = mutableListOf<Heading>()
    val prose = StringBuilder()
    var fence: String? = null
    forEachMcpLine(source) { _, start, end, next ->
        val line = source.substring(start, end)
        val delimiter = markdownFence.matchEntire(line)
        val openFence = fence
        if (openFence != null) {
            if (delimiter != null && delimiter.groupValues[1].startsWith(openFence) && delimiter.groupValues[2].isBlank()) {
                fence = null
            }
        } else if (delimiter != null) {
            fence = delimiter.groupValues[1]
        } else {
            prose.append(line).append('\n')
            markdownHeading.matchEntire(line)?.let { match ->
                headings.add(Heading(match.groupValues[2], match.groupValues[1].length, start, next))
            }
        }
    }
    val title = headings.firstOrNull { it.level == 1 }?.title ?: fallbackTitle
    return splitSections(source, title, prose.toString(), headings) { it.trim('\r', '\n') }
}

private fun splitSections(source: String, title: String, prose: String, headings: List<Heading>,
                          render: (String) -> String): McpDocText {
    val sections = mutableListOf<McpDocSection>()
    val intro = render(source.substring(0, headings.firstOrNull()?.start ?: source.length))
    if (intro.isNotBlank() || headings.isEmpty()) sections.add(McpDocSection(title, 1, intro))
    val parents = ArrayDeque<Heading>()
    for ((index, heading) in headings.withIndex()) {
        while (parents.lastOrNull()?.let { it.level >= heading.level } == true) parents.removeLast()
        val text = render(source.substring(heading.end, headings.getOrNull(index + 1)?.start ?: source.length))
        if (index != 0 || heading.title != title || text.isNotBlank() || headings.size == 1) {
            sections.add(McpDocSection(heading.title.ifBlank { title }, heading.level, text, parents.map { it.title }))
        }
        parents.addLast(heading)
    }
    val language = if (han.findAll(prose).count() > englishWords.findAll(prose).count()) "zh" else "en"
    return McpDocText(title, language, sections)
}

private fun htmlLabel(html: String): String = spaces.replace(decodeEntities(tagHtml.replace(html, "")), " ").trim()

private fun htmlLinkTargets(body: String): List<String> = tagHtml.findAll(body)
    .filter { it.groupValues[1].isEmpty() && it.groupValues[2].equals("a", ignoreCase = true) }
    .mapNotNull { anchor ->
        val href = attributeHtml.findAll(anchor.value).firstOrNull { it.groupValues[1].equals("href", ignoreCase = true) }
            ?: return@mapNotNull null
        (href.groups[2] ?: href.groups[3] ?: href.groups[4])?.value
    }
    .map { decodeEntities(it).substringBefore('#') }
    .distinct()
    .toList()

private fun renderHtml(html: String): String = buildList {
    var start = 0
    for (pre in preHtml.findAll(html)) {
        renderProse(html.substring(start, pre.range.first)).takeIf { it.isNotEmpty() }?.let { add(it) }
        val codeHtml = pre.groupValues[1]
        val language = tagHtml.find(codeHtml)?.takeIf { it.groupValues[2].equals("code", ignoreCase = true) }
            ?.let { codeLanguage.find(it.value)?.groupValues?.get(1) }.orEmpty()
        val code = decodeEntities(tagHtml.replace(codeHtml, "")).removePrefix("\r\n").removePrefix("\n")
        add(buildString {
            append("```").append(language).append('\n').append(code)
            if (!code.endsWith('\n')) append('\n')
            append("```")
        })
        start = pre.range.last + 1
    }
    renderProse(html.substring(start)).takeIf { it.isNotEmpty() }?.let { add(it) }
}.joinToString("\n\n")

private fun renderProse(html: String): String {
    val text = tagHtml.replace(spaces.replace(html, " ")) { tag ->
        val closing = tag.groupValues[1] == "/"
        when (tag.groupValues[2].lowercase()) {
            "p", "div", "blockquote", "table", "ul", "ol", "hr" -> "\n\n"
            "br", "tr" -> "\n"
            "li" -> if (closing) "\n" else "\n- "
            "th", "td" -> if (closing) " │ " else ""
            "code" -> "`"
            else -> ""
        }
    }
    return blankLines.replace(decodeEntities(text).lineSequence().joinToString("\n") { it.trim() }, "\n\n").trim()
}

private fun decodeEntities(text: String): String = htmlEntity.replace(text) { match ->
    val entity = match.groupValues[1]
    val value = when {
        entity.startsWith("#x", ignoreCase = true) -> entity.drop(2).toIntOrNull(16)
        entity.startsWith('#') -> entity.drop(1).toIntOrNull()
        else -> null
    }
    if (value != null && value in 1..0x10ffff && value !in 0xd800..0xdfff) String(Character.toChars(value))
    else namedEntities[entity] ?: match.value
}
