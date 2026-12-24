package com.nekolaska.ide

import com.nekolaska.io.EditorDocumentConflict
import com.nekolaska.io.EditorDocuments
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProjectReplacementTest {
    @get:Rule val temp = TemporaryFolder(System.getenv("NELUAJ_TEST_TEMP")?.let(::File))
    private val root by lazy { temp.newFolder("project").canonicalFile }
    private val state by lazy { temp.newFolder("private").canonicalFile }
    private fun docs() = EditorDocuments(state, root)
    private val deck by lazy { DocumentDeck(docs()) }
    private fun file(name: String, text: String = "Foo") = root.resolve(name).apply { writeText(text) }
    private val request = ProjectReplacement("foo", "😀", false, true)

    @Test fun restartWithOldTabHistoryRecoversAllNewDraftsAndKeepsFocus() {
        val main = file("main.lua", "main")
        val a = file("a.lua", "call(Foo)\r\n")
        val b = file("b.lua")
        val old = deck.open(main)
        val history = DeckHistory(state, root)
        history.save(deck)
        val plan = deck.preview(old, request)
        val diff = plan.groups.getValue(a).single().diff(request.replacement)
        assertTrue(diff.contains("call(Foo)"))
        assertTrue(diff.contains("call(😀)"))
        deck.replace(old, plan, setOf(a, b))
        val restarted = DocumentDeck(docs())
        val active = restarted.resume(history.load(), null, main, root.resolve("nelua.json"))
        assertEquals(main, active.file)
        assertEquals(mapOf(a to "call(😀)\r\n", b to "😀"), restarted.drafts())
        history.save(restarted)
        restarted.historySaved()
        assertTrue(docs().batchDrafts().isEmpty())
    }

    @Test fun draftOnlyAndWholeUndoPreserveUnsavedTextAndSelection() {
        val a = file("a.lua", "disk")
        val b = file("b.lua", "Foo\r\nFoo_bar")
        val old = deck.update(deck.open(a), "😀\r\nFOO", 7, 4)
        val plan = deck.preview(old, request)
        val next = deck.replace(old, plan, setOf(a, b))
        assertEquals("😀\r\n😀", next.text)
        assertEquals(6, next.anchor)
        assertEquals(4, next.caret)
        assertNotSame(old.document, next.document)
        assertEquals("disk", a.readText())
        assertEquals("Foo\r\nFoo_bar", b.readText())
        assertEquals("😀\r\nFoo_bar", docs().open(b).text)
        val restored = deck.undoReplacement(next)
        assertEquals(old.text, restored.text)
        assertEquals(7, restored.anchor)
        assertEquals(old.text, docs().open(a).text)
        assertFalse(docs().open(b).dirty)
    }

    @Test fun privateDraftRaceAndDiskChangeRejectTheWholeSelection() {
        val a = file("a.lua")
        val b = file("b.lua")
        val current = deck.open(a)
        val plan = deck.preview(current, request)
        b.writeText("other")
        assertThrows(EditorDocumentConflict::class.java) { deck.replace(current, plan, setOf(a, b)) }
        b.writeText("Foo")
        val other = docs()
        other.draft(other.open(b), "private", 0)
        assertThrows(EditorDocumentConflict::class.java) { deck.replace(current, plan, setOf(a, b)) }
        assertThrows(EditorDocumentConflict::class.java) { deck.preview(current, request) }
        assertEquals("private", docs().open(b).text)
        assertFalse(docs().open(a).dirty)
        assertSame(current, deck.active)
    }

    @Test fun capacityRequiresSubsetAndUndoRefusesLaterEdits() {
        val files = (0..DocumentDeck.LIMIT).map { file("$it.lua") }
        val active = deck.open(files.first())
        val plan = deck.preview(active, request)
        assertThrows(IllegalArgumentException::class.java) { deck.replace(active, plan, files.toSet()) }
        val next = deck.replace(active, plan, files.take(2).toSet())
        val edit = deck.update(next, "later", 0, 0)
        assertThrows(EditorDocumentConflict::class.java) { deck.undoReplacement(edit) }
        deck.saveAll(edit)
        assertEquals("later", files.first().readText())
        assertEquals("😀", files[1].readText())
        assertEquals("Foo", files[2].readText())
    }

    @Test fun incompleteScanAndInvalidLastOutputNeverPublishEarlierDrafts() {
        val a = file("a.lua")
        val b = file("b.lua", "Foo ".repeat(101))
        val active = deck.open(a)
        assertThrows(IllegalArgumentException::class.java) { deck.preview(active, request) }
        b.writeText("\u0000")
        assertThrows(IllegalArgumentException::class.java) { deck.preview(active, request) }
        b.writeText("Foo\u001b")
        val plan = deck.preview(active, ProjectReplacement("Foo", "", true, false))
        assertThrows(IllegalArgumentException::class.java) { deck.replace(active, plan, setOf(a, b)) }
        assertFalse(docs().open(a).dirty)
        assertSame(active, deck.active)
    }
}
