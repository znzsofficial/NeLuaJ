package com.nekolaska.mcp.server

import com.nekolaska.io.FileMutationFailure
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

internal const val MCP_AGENT_DOC_CATALOG = "res/doc/agent_docs.md"
internal const val MAX_DOC_QUERY_CHARS = 160
internal const val MAX_DOC_ID_CHARS = 96
internal const val MAX_DOC_SEARCH_RESULTS = 20
internal const val DEFAULT_DOC_SEARCH_RESULTS = 8
internal const val MAX_DOC_ASSETS = 128
internal const val MAX_DOC_READ_CHARS = 12000
internal const val DEFAULT_DOC_READ_CHARS = 4000
internal val MCP_DOC_LANGUAGES = listOf("en", "zh")

private const val MAX_DOC_SOURCE_CHARS = 64 * 1024
private const val MAX_OUTLINE_SECTIONS = 40
private const val MAX_RELATED_DOCS = 16
private const val MAX_SNIPPET_CHARS = 180
private const val MAX_TITLE_CHARS = 160
private const val MAX_DESCRIPTION_CHARS = 280
private val catalogEntry = Regex("""^- `(res/doc/([A-Za-z0-9][A-Za-z0-9_+-]{0,95})\.(html|md))`:\s*(.+)$""")
private val languageSuffix = Regex("_(zh|en)$")
// Explicit Unicode White_Space: Android and the desktop JVM interpret \s differently.
private val whitespace = Regex("""[\u0009-\u000D \u0085\u00A0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000]+""")

/** The installed catalog is the allowlist. Request arguments never become asset paths. */
internal class McpDocumentation(private val document: (String) -> String) {
    private class Entry(val id: String, val asset: String, val category: String, val description: String,
                         val isHtml: Boolean, val languageHint: String?, load: () -> McpDocText) {
        val page by lazy(load)
    }

    private data class Match(val entry: Entry, val sectionIndex: Int, val rank: Int)

    private val catalog: Map<String, List<Entry>> by lazy {
        val source = load(MCP_AGENT_DOC_CATALOG)
        val entries = mutableListOf<Entry>()
        var category = ""
        for (line in source.lineSequence()) {
            if (line.startsWith("## ")) category = line.substring(3).trim()
            val match = catalogEntry.matchEntire(line) ?: continue
            val (asset, stem, extension, description) = match.destructured
            val lowerStem = stem.lowercase()
            val id = languageSuffix.replace(lowerStem, "")
            val languageHint = languageSuffix.find(lowerStem)?.groupValues?.get(1)
            val isHtml = extension == "html"
            entries.add(Entry(id, asset, category, description, isHtml, languageHint) {
                val text = if (asset == MCP_AGENT_DOC_CATALOG) source else load(asset)
                if (isHtml) parseMcpDocHtml(text, stem) else parseMcpDocMarkdown(text, stem)
            })
        }
        if (entries.isEmpty() || entries.size > MAX_DOC_ASSETS) {
            throw FileMutationFailure("DOC_UNAVAILABLE", "Bundled documentation catalog is missing or exceeds its entry limit")
        }
        entries.groupBy { it.id }
    }

    private val catalogByFilename by lazy {
        catalog.values.flatten().associateBy { it.asset.substringAfterLast('/') }
    }

    fun search(args: JSONObject, checkCancelled: () -> Unit): JSONObject {
        val rawQuery = args.optString("query", "")
        require(rawQuery.length <= MAX_DOC_QUERY_CHARS) { "query must be at most $MAX_DOC_QUERY_CHARS characters" }
        val query = rawQuery.trim()
        val terms = whitespace.split(query).filter { it.isNotEmpty() }.distinct()
        val language = preferredLanguage(args, if (prefersChineseDocs(query)) "zh" else "en")
        val offset = boundedInt(args, "offset", 0, 0..MAX_DOC_ASSETS)
        val limit = boundedInt(args, "limit", DEFAULT_DOC_SEARCH_RESULTS, 1..MAX_DOC_SEARCH_RESULTS)
        checkCancelled()

        val matches = catalog.values.mapNotNull { versions ->
            preferredVersions(versions, language, checkCancelled).firstNotNullOfOrNull { entry ->
                checkCancelled()
                match(entry, terms)
            }
        }.sortedByDescending { it.rank }
        val items = JSONArray()
        for ((entry, index) in matches.drop(offset).take(limit)) {
            val section = entry.page.sections[index]
            val text = whitespace.replace(section.text, " ").trim().ifEmpty { entry.description }
            val at = terms.firstNotNullOfOrNull { term -> text.indexOf(term, ignoreCase = true).takeIf { it >= 0 } } ?: 0
            val from = text.safeEnd((at - 45).coerceAtLeast(0))
            val end = text.safeEnd((from + MAX_SNIPPET_CHARS).coerceAtMost(text.length))
            items.put(metadata(entry, catalog.getValue(entry.id)).put("section", sectionInfo(section, index))
                .put("snippet", text.substring(from, end)).put("snippetTruncated", from > 0 || end < text.length))
        }
        val more = offset + limit < matches.size
        return JSONObject().put("matches", items).put("totalMatches", matches.size)
            .put("nextOffset", if (more) offset + limit else JSONObject.NULL).put("truncated", more)
    }

    fun read(args: JSONObject, checkCancelled: () -> Unit): JSONObject {
        val rawId = args.getString("docId")
        require(rawId.length in 1..MAX_DOC_ID_CHARS) { "docId must contain 1..$MAX_DOC_ID_CHARS characters" }
        val maxChars = boundedInt(args, "maxChars", DEFAULT_DOC_READ_CHARS, 2..MAX_DOC_READ_CHARS)
        val language = preferredLanguage(args, "en")
        checkCancelled()
        val versions = catalog[rawId.lowercase()]
            ?: throw FileMutationFailure("NOT_FOUND", "Unknown docId; use search_docs to find bundled documents")
        val entry = preferredVersions(versions, language, checkCancelled).first()
        val sections = entry.page.sections
        val index = boundedInt(args, "section", 1, 1..sections.size) - 1
        val section = sections[index]
        val text = section.text
        val start = boundedInt(args, "offset", 0, 0..text.length)
        require(start == text.safeEnd(start)) { "offset splits a Unicode character; use nextOffset" }
        var end = text.safeEnd((start + maxChars).coerceAtMost(text.length))
        if (end < text.length) {
            val lineEnd = text.lastIndexOf('\n', end - 1) + 1
            if (lineEnd >= start + maxChars / 2) end = lineEnd
        }
        return metadata(entry, versions).put("section", sectionInfo(section, index)).put("sectionCount", sections.size)
            .put("nextSection", if (index + 1 < sections.size) index + 2 else JSONObject.NULL)
            .put("text", text.substring(start, end)).put("mimeType", if (entry.isHtml) "text/plain" else "text/markdown")
            .put("relatedDocs", relatedDocs(entry))
            .put("offset", start).put("nextOffset", if (end < text.length) end else JSONObject.NULL)
            .put("truncated", end < text.length).apply {
                if (!args.has("section")) {
                    put("sections", JSONArray(sections.take(MAX_OUTLINE_SECTIONS).mapIndexed { i, item -> sectionInfo(item, i) }))
                    put("sectionsTruncated", sections.size > MAX_OUTLINE_SECTIONS)
                }
            }
    }

    private fun load(asset: String): String {
        val text = try {
            document(asset)
        } catch (_: IOException) {
            throw FileMutationFailure("DOC_UNAVAILABLE", "Unable to read bundled documentation")
        }
        if (text.length > MAX_DOC_SOURCE_CHARS) {
            throw FileMutationFailure("DOC_UNAVAILABLE", "Bundled document exceeds its source limit")
        }
        return text.removePrefix("\ufeff")
    }

    private fun preferredVersions(versions: List<Entry>, language: String, checkCancelled: () -> Unit): List<Entry> =
        versions.sortedByDescending { entry ->
            checkCancelled()
            entry.page.language == language
        }

    private fun match(entry: Entry, terms: List<String>): Match? {
        if (terms.isEmpty()) return Match(entry, 0, 0)
        val keys = "${entry.id} ${entry.page.title}"
        val metadata = "$keys ${entry.category} ${entry.description}"
        val missing = terms.filterNot { metadata.contains(it, ignoreCase = true) }
        val docRank = when {
            terms.size == 1 && entry.id.equals(terms.first(), ignoreCase = true) -> 5
            terms.all { keys.contains(it, ignoreCase = true) } -> 4
            missing.isEmpty() -> 2
            else -> 1
        }
        var best: Match? = null
        var bestFocus = 0
        for ((index, section) in entry.page.sections.withIndex()) {
            val heading = (section.parents + section.title).joinToString(" ")
            if (missing.any { !heading.contains(it, ignoreCase = true) && !section.text.contains(it, ignoreCase = true) }) continue
            val headingHits = terms.count { heading.contains(it, ignoreCase = true) }
            val rank = if (headingHits == terms.size) maxOf(docRank, 3) else docRank
            // For a heading-only match, prefer a substantive child to a blank parent.
            val focus = (if (section.text.isNotBlank()) terms.size + 1 else 0) +
                terms.count { section.title.contains(it, ignoreCase = true) } + terms.count { section.text.contains(it, ignoreCase = true) }
            if (best == null || rank > best.rank || (rank == best.rank && focus > bestFocus)) {
                best = Match(entry, index, rank)
                bestFocus = focus
            }
        }
        return best
    }

    private fun metadata(entry: Entry, versions: List<Entry>): JSONObject = JSONObject().put("docId", entry.id)
        .put("title", entry.page.title.abbreviate(MAX_TITLE_CHARS)).put("category", entry.category.abbreviate(MAX_TITLE_CHARS))
        .put("description", entry.description.abbreviate(MAX_DESCRIPTION_CHARS))
        .put("language", entry.page.language).put("availableLanguages", JSONArray(versions.map { it.page.language }.distinct().sorted()))
        .put("source", JSONObject().put("asset", entry.asset).put("mimeType", if (entry.isHtml) "text/html" else "text/markdown")
            .put("charset", "UTF-8"))

    private fun relatedDocs(entry: Entry): JSONArray = JSONArray(
        entry.page.linkTargets.asSequence()
            .mapNotNull { catalogByFilename[it] }
            .filter { it.asset != entry.asset }
            .take(MAX_RELATED_DOCS)
            .map { target ->
                JSONObject().put("docId", target.id).put("asset", target.asset).put("language", target.languageHint)
            }.toList()
    )

    private fun sectionInfo(section: McpDocSection, index: Int) = JSONObject()
        .put("id", index + 1).put("title", section.title.abbreviate(MAX_TITLE_CHARS)).put("level", section.level)
        .put("parents", JSONArray(section.parents.map { it.abbreviate(MAX_TITLE_CHARS) }))

    private fun preferredLanguage(args: JSONObject, default: String): String = args.optString("language", default).also {
        require(it in MCP_DOC_LANGUAGES) { "language must be en or zh" }
    }

    private fun boundedInt(args: JSONObject, name: String, default: Int, range: IntRange): Int =
        args.optLong(name, default.toLong()).also {
            require(it in range.first.toLong()..range.last.toLong()) { "$name must be ${range.first}..${range.last}" }
        }.toInt()

    private fun String.safeEnd(index: Int): Int = if (index in 1 until length && this[index].isLowSurrogate()) index - 1 else index

    private fun String.abbreviate(limit: Int): String = if (length <= limit) this else substring(0, safeEnd(limit - 1)) + "…"
}
