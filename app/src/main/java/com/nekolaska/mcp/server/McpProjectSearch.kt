package com.nekolaska.mcp.server

import com.nekolaska.io.FileMutationEngine
import com.nekolaska.io.FileMutationFailure
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.FileVisitResult.CONTINUE
import java.nio.file.FileVisitResult.TERMINATE
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

private const val MAX_SEARCH_ENTRIES = 2000
private const val MAX_SEARCH_BYTES = 4L * 1024 * 1024
private const val MAX_FILE_HITS = 5
private const val MAX_PAGE_HITS = 80
private const val MAX_SNIPPET_LENGTH = 160

private data class SearchMatch(val path: String, val filenameMatch: Boolean, val content: SearchContent?)
private data class SearchContent(val hits: List<SearchHit>, val truncated: Boolean)
private data class SearchHit(val line: Int, val snippet: String, val truncated: Boolean)

internal fun searchProject(
    project: McpProjectRegistry,
    root: Path,
    query: String,
    includeContent: Boolean,
    offset: Int,
    limit: Int,
    checkCancelled: () -> Unit
): JSONObject {
    checkCancelled()
    val searchRoot = project.resolve(project.relative(root), true)
    val matches = mutableListOf<SearchMatch>()
    var visited = 0
    var chargedBytes = 0L
    var truncated = false

    fun scanContent(path: Path, relative: String, size: Long): SearchContent? {
        if (size > FileMutationEngine.MAX_BYTES || size > MAX_SEARCH_BYTES - chargedBytes) {
            truncated = true
            return null
        }
        // Keep the charge even if the file cannot be read or decoded.
        chargedBytes += size
        val data = try {
            FileMutationEngine.readFileBytes(path, size.toInt())
        } catch (e: IOException) {
            if (e is FileMutationFailure && e.code == "SCOPE_REVOKED") throw e
            null
        }
        checkCancelled()
        project.resolve(relative, true)
        if (data == null || data.size.toLong() != size) {
            truncated = true
            return null
        }
        val text = FileMutationEngine.decodeUtf8(data) ?: return null
        return findSearchHits(text, query, checkCancelled)
    }

    // The default walk does not follow links; resolve each entry before using it.
    Files.walkFileTree(searchRoot, object : SimpleFileVisitor<Path>() {
        private fun beginEntry(): Boolean {
            checkCancelled()
            if (visited == MAX_SEARCH_ENTRIES) {
                truncated = true
                return false
            }
            visited++
            return true
        }

        private fun visitEntry(path: Path, attrs: BasicFileAttributes): FileVisitResult {
            if (!beginEntry()) return TERMINATE
            if (attrs.isSymbolicLink) return CONTINUE
            val relative = project.relative(path)
            val safe = project.resolve(relative, true)
            val filenameMatch = path.fileName.toString().contains(query, ignoreCase = true)
            val content = if (includeContent && attrs.isRegularFile) scanContent(safe, relative, attrs.size()) else null
            if (filenameMatch || content != null) matches.add(SearchMatch(relative, filenameMatch, content))
            return CONTINUE
        }

        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes) = visitEntry(dir, attrs)

        override fun visitFile(file: Path, attrs: BasicFileAttributes) = visitEntry(file, attrs)

        override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
            if (file == searchRoot) {
                project.requireActive()
                throw exc
            }
            if (!beginEntry()) return TERMINATE
            truncated = true
            return CONTINUE
        }

        override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
            if (exc != null) truncated = true
            return CONTINUE
        }
    })

    checkCancelled()
    project.requireActive()
    matches.sortBy { it.path }
    val paths = JSONArray()
    val details = JSONArray()
    var remainingHits = MAX_PAGE_HITS
    var matchesTruncated = false
    for (match in matches.asSequence().drop(offset).take(limit)) {
        val fileHits = match.content?.hits.orEmpty()
        val keptHits = minOf(remainingHits, fileHits.size)
        val hitsTruncated = match.content?.truncated == true || keptHits < fileHits.size
        val hits = JSONArray()
        for (index in 0 until keptHits) {
            val hit = fileHits[index]
            hits.put(JSONObject().put("line", hit.line).put("snippet", hit.snippet).put("truncated", hit.truncated))
        }
        remainingHits -= keptHits
        matchesTruncated = matchesTruncated || hitsTruncated
        paths.put(match.path)
        details.put(JSONObject().put("path", match.path).put("filenameMatch", match.filenameMatch)
            .put("hits", hits).put("hitsTruncated", hitsTruncated))
    }
    val nextOffset = offset + limit
    return JSONObject().put("paths", paths).put("truncated", truncated).put("visited", visited)
        .put("nextOffset", if (nextOffset < matches.size) nextOffset else JSONObject.NULL)
        .put("matches", details).put("matchesTruncated", matchesTruncated)
}

private fun findSearchHits(text: String, query: String, checkCancelled: () -> Unit): SearchContent? {
    var match = text.indexOf(query)
    if (match < 0) return null
    val hits = ArrayList<SearchHit>(MAX_FILE_HITS)
    forEachMcpLine(text) { line, start, end, next ->
        if (line % 256 == 0) checkCancelled()
        if (match >= next) return@forEachMcpLine
        hits.add(searchHit(text, line, start, end, match, query.length))
        checkCancelled()
        // Search from the next line, even if this match continued across it.
        match = text.indexOf(query, next)
        if (match < 0 || hits.size == MAX_FILE_HITS) return SearchContent(hits, truncated = match >= 0)
    }
    return SearchContent(hits, truncated = false)
}

private fun searchHit(text: String, line: Int, start: Int, end: Int, match: Int, queryLength: Int): SearchHit {
    if (end - start <= MAX_SNIPPET_LENGTH) return SearchHit(line, text.substring(start, end), truncated = false)

    // A query starting in the line break belongs to this line, anchored at its end.
    val anchor = minOf(match, end)
    val matchLength = minOf(queryLength, end - anchor)
    val context = (MAX_SNIPPET_LENGTH - matchLength).coerceIn(0, MAX_SNIPPET_LENGTH / 4)
    var from = (anchor - context).coerceIn(start, end - MAX_SNIPPET_LENGTH)
    if (from > start && Character.isLowSurrogate(text[from])) {
        from += if (from == anchor) -1 else 1
    }
    var to = minOf(end, from + MAX_SNIPPET_LENGTH)
    if (to < end && Character.isLowSurrogate(text[to])) to--
    return SearchHit(line, text.substring(from, to), truncated = true)
}
