package com.nekolaska.ide

import com.nekolaska.io.EditorDocuments
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProjectTextSearchTest {
    @Test fun summaryDistinguishesLimitsFromUnreadableFiles() {
        val partial = ProjectTextSearch.Result(emptyList(), true, 2)
        assertEquals("工程内找到 0 处，结果已截断，2 项不可读", partial.summary)
        assertEquals("工程内找到 0 处", ProjectTextSearch.Result(emptyList(), false, 0).summary)
    }

    @get:Rule val temp = TemporaryFolder(System.getenv("NELUAJ_TEST_TEMP")?.let(::File))
    private val root by lazy { temp.newFolder("project").canonicalFile }
    private fun file(path: String, text: String) = root.resolve(path).apply {
        requireNotNull(parentFile).mkdirs()
        writeText(text)
    }

    @Test fun usesTabTextAndRejectsStaleDraftsAndDiskVersions() {
        val main = file("main.lua", "old")
        val tab = file("src/mod.lua", "saved")
        val disk = file("notes.txt", "foo")
        val drafts = mapOf(main to "😀\r\nFOO foo_bar foo", tab to "foo")
        val result = ProjectTextSearch.find(root, drafts, "foo", false, true)
        assertEquals(4, result.hits.size)
        val same = result.hits.first()
        assertEquals(4, same.start)
        assertEquals(2, same.location.line)
        assertTrue(ProjectTextSearch.confirm(root, drafts, same))
        assertFalse(ProjectTextSearch.confirm(root, drafts + (main to "foo"), same))
        val other = result.hits.single { it.location.path == tab.path }
        assertFalse(ProjectTextSearch.confirm(root, drafts - tab, other))
        val saved = result.hits.single { it.location.path == disk.path }
        disk.writeText("foO")
        assertFalse(ProjectTextSearch.confirm(root, drafts, saved))
        main.writeText("new")
        assertFalse(ProjectTextSearch.confirm(root, drafts, same))
    }

    @Test fun returningToDraftKeepsReverseSelectionAndRechecksTheNextHit() {
        val main = file("main.lua", "saved")
        val other = file("lib.lua", "foo\nfoo")
        val deck = DocumentDeck(EditorDocuments(temp.newFolder("private").canonicalFile, root))
        val origin = deck.update(deck.open(main), "😀\r\nFoo", 7, 4)
        val hits = ProjectTextSearch.find(root, deck.snapshot(origin), "foo", false, true)
            .hits.filter { it.location.path == other.path }
        val opened = deck.open(other, hits.first().location.version)
        deck.update(opened, opened.text, hits.first().start, hits.first().end)
        val returned = deck.open(main)
        assertEquals(origin.text, returned.text)
        assertEquals(7, returned.anchor)
        assertEquals(4, returned.caret)
        assertEquals("saved", main.readText())
        assertTrue(ProjectTextSearch.confirm(root, deck.snapshot(returned), hits[1]))
        other.writeText("foo\nbar")
        assertFalse(ProjectTextSearch.confirm(root, deck.snapshot(returned), hits[1]))
    }

    @Test fun honorsEditorScopeAndReportsInvalidText() {
        file(".private/a.lua", "foo")
        file("build/test.lua", "foo")
        file("key.properties", "foo")
        file("bad.lua", "foo\u0000")
        file("src/a.lua", "Foo\r\nfoo\r\nfoo")
        val result = ProjectTextSearch.find(root, emptyMap(), "foo", true, true)
        assertEquals(listOf(5, 10), result.hits.map { it.start })
        assertEquals(1, result.unreadable)
        assertFalse(result.truncated)
        val multiline = ProjectTextSearch.find(root, emptyMap(), "foo\nfoo", true, true).hits.single()
        assertEquals(13, multiline.end)
    }

    @Test fun reportsBothResultAndTimeLimits() {
        file("main.lua", "x".repeat(120 * 1024))
        val result = ProjectTextSearch.find(root, emptyMap(), "x", true, false)
        assertTrue(result.truncated)
        assertEquals(ProjectTextSearch.MAX_HITS, result.hits.size)
        var now = 0L
        val timeout = ProjectTextSearch.find(root, emptyMap(), "x", true, false) { now.also { now += 3_000_000_000L } }
        assertTrue(timeout.truncated)
        assertTrue(timeout.hits.isEmpty())
    }

    @Test fun canStopInsideOneLongLineWithoutAMatch() {
        file("main.lua", "x".repeat(120 * 1024))
        var now = 0L
        val result = ProjectTextSearch.find(root, emptyMap(), "xyz", false, true) { now.also { now += 150_000_000 } }
        assertTrue(result.truncated)
        assertTrue(result.hits.isEmpty())
    }
}
