package com.nekolaska.mcp.server

import com.nekolaska.io.FileMutationFailure
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption.APPEND
import java.util.concurrent.CancellationException

class McpProjectSearchTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun filenameSearchIsLiteralCaseInsensitiveSortedAndPaged() {
        val project = project()
        Files.createFile(project.resolve("z-A[B].lua"))
        Files.createDirectory(project.resolve("m-A[B]"))
        Files.writeString(project.resolve("m-A[B]/nested.lua"), "a[b]")
        Files.createFile(project.resolve("a-A[b].lua"))
        Files.createFile(project.resolve("ab.lua"))

        val first = search(project, "a[b]", includeContent = false, limit = 2)
        assertEquals(listOf("a-A[b].lua", "m-A[B]"), first.paths())
        assertEquals(first.paths(), first.matches().map { it.getString("path") })
        assertTrue(first.matches().all { it.getBoolean("filenameMatch") && it.hits().isEmpty() })
        assertEquals(6, first.getInt("visited"))
        assertEquals(2, first.getInt("nextOffset"))
        assertFalse(first.getBoolean("truncated"))

        val second = search(project, "a[b]", includeContent = false, offset = 2, limit = 2)
        assertEquals(listOf("z-A[B].lua"), second.paths())
        assertTrue(second.isNull("nextOffset"))
    }

    @Test fun contentReasonsAreIndependentOfFilenameAndOnlyValidUtf8IsSearched() {
        val project = project()
        Files.writeString(project.resolve("needle-both.lua"), "header\r\nneedle needle\rNeedle\nneedle\n")
        Files.writeString(project.resolve("name-only-NEEDLE.lua"), "Needle")
        Files.writeString(project.resolve("content-only.lua"), "a needle b")
        Files.writeString(project.resolve("no-match.lua"), "NEEDLE")
        Files.write(project.resolve("invalid.lua"), byteArrayOf(-1) + "needle".toByteArray())

        val result = search(project, "needle")
        assertEquals(listOf("content-only.lua", "name-only-NEEDLE.lua", "needle-both.lua"), result.paths())
        val (contentOnly, nameOnly, both) = result.matches()
        assertFalse(contentOnly.getBoolean("filenameMatch"))
        assertEquals(1, contentOnly.hits().single().getInt("line"))
        assertTrue(nameOnly.getBoolean("filenameMatch"))
        assertTrue(nameOnly.hits().isEmpty())
        assertTrue(both.getBoolean("filenameMatch"))
        assertEquals(listOf(2, 4), both.hits().map { it.getInt("line") })
        assertEquals(listOf("needle needle", "needle"), both.hits().map { it.getString("snippet") })
        assertFalse(both.getBoolean("hitsTruncated"))
        assertFalse(result.getBoolean("truncated"))
    }

    @Test fun multilineQueriesKeepExactNewlinesAndReportOverlappingStartLines() {
        val project = project()
        val path = "data.txt"
        Files.writeString(project.resolve(path), "hit\r\nhit\r\nhit\r")

        for (query in listOf("hit\r\nhit", "\nhit")) {
            val result = search(project, query, path = path)
            assertEquals(listOf(path), result.paths())
            assertEquals(1, result.getInt("visited"))
            val hits = result.matches().single().hits()
            assertEquals(listOf(1, 2), hits.map { it.getInt("line") })
            assertEquals(listOf("hit", "hit"), hits.map { it.getString("snippet") })
        }
        assertTrue(search(project, "hit\nhit", path = path).paths().isEmpty())
    }

    @Test fun longSnippetsStayNearTheFirstHitAndPreserveSurrogatePairs() {
        val project = project()
        val face = "\uD83D\uDE42"
        val longLine = "x".repeat(120) + face + "y".repeat(39) + "needle" +
            "z".repeat(114) + face + "w".repeat(120) + "needle"
        val fullLine = "x".repeat(154) + "needle"
        Files.writeString(project.resolve("data.txt"), "$longLine\n$fullLine")

        val match = search(project, "needle").matches().single()
        val (clipped, full) = match.hits()
        val snippet = clipped.getString("snippet")
        assertTrue(snippet.length <= 160)
        assertTrue(snippet.contains("yyyyneedlezzzz"))
        assertTrue(Charsets.UTF_8.newEncoder().canEncode(snippet))
        assertTrue(clipped.getBoolean("truncated"))
        assertEquals(fullLine, full.getString("snippet"))
        assertFalse(full.getBoolean("truncated"))
        assertFalse(match.getBoolean("hitsTruncated"))
    }

    @Test fun hitLimitsDoNotChangePathPagination() {
        val project = project()
        val paths = (0..17).map { "file-${it.toString().padStart(2, '0')}.lua" }
        for ((index, path) in paths.withIndex()) {
            Files.writeString(project.resolve(path), "needle\n".repeat(if (index == 0) 6 else 5))
        }

        val first = search(project, "needle", limit = 17)
        val matches = first.matches()
        assertEquals(paths.take(17), first.paths())
        assertEquals(first.paths(), matches.map { it.getString("path") })
        assertEquals(17, first.getInt("nextOffset"))
        assertEquals(80, matches.sumOf { it.hits().size })
        assertEquals(5, matches.first().hits().size)
        assertTrue(matches.first().getBoolean("hitsTruncated"))
        assertFalse(matches[1].getBoolean("hitsTruncated"))
        assertTrue(matches.last().hits().isEmpty())
        assertTrue(matches.last().getBoolean("hitsTruncated"))
        assertTrue(first.getBoolean("matchesTruncated"))
        assertFalse(first.getBoolean("truncated"))

        val second = search(project, "needle", offset = 17, limit = 17)
        assertEquals(paths.takeLast(1), second.paths())
        assertEquals(5, second.matches().single().hits().size)
        assertFalse(second.getBoolean("matchesTruncated"))
        assertTrue(second.isNull("nextOffset"))
    }

    @Test fun byteBudgetsKeepFilenameMatchesAndMarkTheScanPartial() {
        val project = project()
        val fileBytes = ByteArray(1536 * 1024) { 'x'.code.toByte() }
        "needle".toByteArray().copyInto(fileBytes)
        repeat(3) { Files.write(project.resolve("needle-$it.txt"), fileBytes) }
        Files.write(project.resolve("needle-oversize.txt"), fileBytes.copyOf(fileBytes.size + 1))

        val result = search(project, "needle")
        assertEquals(listOf("needle-0.txt", "needle-1.txt", "needle-2.txt", "needle-oversize.txt"), result.paths())
        val matches = result.matches()
        assertEquals(2, matches.count { it.hits().isNotEmpty() })
        assertTrue(matches.last().hits().isEmpty())
        assertTrue(result.getBoolean("truncated"))
        assertFalse(result.getBoolean("matchesTruncated"))
    }

    @Test fun entryBudgetCountsTheSearchRootAndBoundsVisited() {
        val project = project()
        val root = project.resolve("", true)
        repeat(2000) { Files.createFile(root.resolve("entry-$it")) }

        val result = search(project, "entry-", includeContent = false, offset = 1998, limit = 1)
        assertEquals(2000, result.getInt("visited"))
        assertEquals(1, result.paths().size)
        assertTrue(result.isNull("nextOffset"))
        assertTrue(result.getBoolean("truncated"))
    }

    @Test fun missingSearchRootIsRejected() {
        val project = project()
        assertThrows(NoSuchFileException::class.java) { search(project, "needle", path = "missing") }
    }

    @Test fun growthAndDisappearanceMarkTheScanPartial() {
        val project = project()
        val changes = listOf<(Path) -> Unit>({ Files.writeString(it, "extra", APPEND) }, { Files.delete(it) })
        for ((index, change) in changes.withIndex()) {
            val path = "needle-$index.txt"
            val file = project.resolve(path)
            Files.writeString(file, "needle")
            var checks = 0
            val result = search(project, "needle", path = path) {
                // The first entry callback runs after the walk has read its attributes.
                if (++checks == 2) change(file)
            }
            assertEquals(listOf(path), result.paths())
            assertTrue(result.matches().single().hits().isEmpty())
            assertTrue(result.getBoolean("truncated"))
        }
    }

    @Test fun linksAreCountedWithoutMatchingOrTraversingThem() {
        val project = project()
        val outside = temporary.newFolder().toPath().toRealPath()
        Files.writeString(outside.resolve("secret.txt"), "needle")
        val link = project.resolve("needle-link")
        try {
            Files.createSymbolicLink(link, outside)
        } catch (e: Exception) {
            assumeNoException(e)
        }

        try {
            val result = search(project, "needle")
            assertTrue(result.paths().isEmpty())
            assertEquals(2, result.getInt("visited"))
            assertFalse(result.getBoolean("truncated"))
        } finally {
            Files.deleteIfExists(link)
        }
    }

    @Test fun cancellationAndRevocationEscapeTheSearch() {
        val project = project()
        val path = "data.txt"
        Files.writeString(project.resolve(path), "needle")
        val stopped = CancellationException("cancelled")
        var checks = 0
        assertSame(stopped, assertThrows(CancellationException::class.java) {
            search(project, "needle", path = path) { if (++checks == 2) throw stopped }
        })

        checks = 0
        val failure = assertThrows(FileMutationFailure::class.java) {
            search(project, "needle", path = path) { if (++checks == 3) project.revoke() }
        }
        assertEquals("SCOPE_REVOKED", failure.code)
    }

    private fun project() = McpProjectRegistry(temporary.newFolder().toPath().toRealPath().toString(), false)

    private fun search(
        project: McpProjectRegistry,
        query: String,
        includeContent: Boolean = true,
        offset: Int = 0,
        limit: Int = 100,
        path: String = "",
        checkCancelled: () -> Unit = {}
    ) = searchProject(project, project.resolve(path, true), query, includeContent, offset, limit, checkCancelled)

    private fun JSONObject.paths(): List<String> = getJSONArray("paths").let { paths ->
        (0 until paths.length()).map(paths::getString)
    }

    private fun JSONObject.matches() = getJSONArray("matches").objects()

    private fun JSONObject.hits() = getJSONArray("hits").objects()

    private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)
}
