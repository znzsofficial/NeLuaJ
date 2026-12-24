package com.nekolaska.ide

import com.nekolaska.io.EditorDocumentConflict
import com.nekolaska.io.EditorDocuments
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DocumentDeckTest {
    @get:Rule val temp = TemporaryFolder(System.getenv("NELUAJ_TEST_TEMP")?.let(::File))
    private val root by lazy { temp.newFolder("project").canonicalFile }
    private val state by lazy { temp.newFolder("private").canonicalFile }
    private fun store() = EditorDocuments(state, root)
    private val deck by lazy { DocumentDeck(store()) }
    private fun file(name: String) = root.resolve(name).apply {
        requireNotNull(parentFile).mkdirs()
        writeText("return 1")
    }
    private fun rejected(block: () -> Unit) = assertThrows(EditorDocumentConflict::class.java) { block() }

    @Test fun staleWindowRetainsItsOwnTextAcrossProcessDeathWithoutOverwritingNewerDraft() {
        val file = file("main.lua")
        val first = DocumentDeck(store(), DraftCopies(state, root))
        val local = first.update(first.open(file), "first", 0, 5)
        val other = store()
        other.draft(other.open(file), "other", 0)
        rejected { first.checkpoint(local) }
        val copies = DraftCopies(state, root)
        val stale = copies.inspect().readable.single()
        val latest = first.update(local, "😀\r\nlast", 2, 2)
        rejected { first.suspendEditing(latest) }
        assertThrows(IllegalArgumentException::class.java) { copies.export(stale, store(), "bad.lua") }
        assertFalse(root.resolve("bad.lua").exists())
        val saved = copies.inspect().readable.single()
        rejected { copies.export(saved, store(), "main.lua") }
        assertTrue(copies.pending())
        assertEquals("😀\r\nlast", copies.export(saved, store(), "backup.lua").readText())
        assertFalse(copies.pending())
        assertEquals("return 1", file.readText())
        assertEquals("other", store().open(file).text)
    }

    @Test fun backgroundChecksParkedDraftsAndSkipsDiskConflictsWithIntactRecovery() {
        val a = file("a.lua")
        val b = file("b.lua")
        val copies = DraftCopies(state, root)
        val first = DocumentDeck(store(), copies)
        first.update(first.open(a), "parked", 0, 0)
        val active = first.update(first.open(b), "current", 0, 0)
        b.writeText("external")
        rejected { first.save(active) }
        assertFalse(copies.pending())
        val other = store()
        other.draft(other.open(a), "replacement", 0)
        first.suspendEditing(active)
        assertEquals(b, store().resumeFile())
        assertEquals("parked", copies.inspect().readable.single().preview)
        assertEquals("replacement", store().open(a).text)
        assertEquals("current", store().open(b).text)
        assertEquals("external", b.readText())
    }

    @Test fun independentSessionsNeverRetireAnotherWindowsConflictCopy() {
        val file = file("main.lua")
        val copies = DraftCopies(state, root)
        val first = DocumentDeck(store(), copies)
        val second = DocumentDeck(store(), DraftCopies(state, root))
        val a = first.update(first.open(file), "left", 0, 0)
        val b = second.update(second.open(file), "right", 0, 0)
        val third = store()
        third.draft(third.open(file), "third", 0)
        rejected { first.checkpoint(a) }
        rejected { second.checkpoint(b) }
        assertEquals(2, copies.inspect().readable.size)
        first.create(a, root.resolve("left.lua"), copy = true)
        assertEquals("right", copies.inspect().readable.single().preview)
        assertEquals("third", store().open(file).text)
    }

    @Test fun saveAsBeforeNextCheckpointKeepsDifferentRescueWithSamePreview() {
        val source = file("main.lua")
        val first = DocumentDeck(store(), DraftCopies(state, root))
        val prefix = "x".repeat(64)
        val local = first.update(first.open(source), prefix + "original", 0, 0)
        val other = store()
        other.draft(other.open(source), "other", 0)
        rejected { first.checkpoint(local) }

        val edited = first.update(local, prefix + "edited", 0, 0)
        val target = root.resolve("edited.lua")
        first.create(edited, target, copy = true)

        val restored = DraftCopies(state, root)
        val rescue = restored.inspect().readable.single()
        assertEquals(local.text, restored.export(rescue, store(), "original.lua").readText())
        assertEquals(edited.text, target.readText())
        assertEquals("other", store().open(source).text)
        assertEquals("return 1", source.readText())
    }

    @Test fun unreadableSlotCannotHideAnotherRescueOrBeReused() {
        val copies = DraftCopies(state, root)
        val deck = DocumentDeck(store(), copies)
        val bad = state.resolve(DeckHistory.digest(root.path) + ".0.rescue")
        bad.writeText("partial")
        val entry = deck.open(file("main.lua"))
        copies.retain(deck.update(entry, "safe", 0, 0))
        val listing = copies.inspect()
        assertEquals(1, listing.unavailable)
        assertEquals("safe", listing.readable.single().preview)
        assertEquals("partial", bad.readText())
    }

    @Test fun shortestLabelsAndTabOrderStayIndependentOfRecency() {
        val left = file("pages/edit/main.lua")
        val right = file("res/layout/main.lua")
        val rootFile = file("main.lua")
        deck.open(left)
        deck.open(right)
        deck.update(deck.open(left), "changed", 0, 1)
        val tabs = deck.tabs(root)
        assertEquals(listOf("edit/main.lua", "layout/main.lua"), tabs.map { it.label })
        assertTrue(tabs.first().selected && tabs.first().dirty)
        assertEquals(listOf(left, right), deck.entries.map { it.file })
        deck.open(rootFile)
        assertEquals(listOf("edit/main.lua", "layout/main.lua", "./main.lua"), deck.tabs(root).map { it.label })
    }

    @Test fun sameNameSwitchRestoresBackwardsSelectionAndRejectsStaleCallbacks() {
        val a = file("a/main.lua")
        val b = file("b/main.lua")
        val initial = deck.open(a)
        val changed = deck.update(initial, "😀abc", 10, 1)
        rejected { deck.checkpoint(initial) }
        val second = deck.open(b)
        assertEquals("return 1", second.text)
        assertEquals("😀abc", store().open(a).text)
        assertEquals("return 1", a.readText())
        rejected { deck.open(a, initial.version) }
        assertTrue(deck.current(second))
        val restored = deck.open(a)
        assertEquals(listOf(a, b), deck.entries.map { it.file })
        assertNotSame(changed.document, restored.document)
        assertEquals("😀abc", restored.text)
        assertEquals(5, restored.anchor)
        assertEquals(0, restored.caret)
        rejected { deck.save(changed) }
        rejected { deck.update(second, "late", 0, 0) }
        val saved = deck.save(restored)
        assertFalse(saved.dirty)
        assertEquals(5, saved.anchor)
        assertEquals("😀abc", a.readText())
        rejected { deck.checkpoint(restored) }
    }

    @Test fun snapshotIncludesActiveAndEveryDirtySiblingWithoutPublishing() {
        val a = file("a.lua")
        val b = file("b.lua")
        val c = file("c.lua")
        val first = deck.update(deck.open(a), "A", 1, 1)
        assertEquals(mapOf(a to "A"), deck.snapshot(first))
        val second = deck.open(b)
        assertEquals(mapOf(a to "A", b to "return 1"), deck.snapshot(second))
        val edited = deck.update(second, "B", 0, 1)
        val drafts = deck.drafts()
        assertEquals(mapOf(a to "A"), drafts)
        val frozen = deck.snapshot(edited)
        assertEquals(mapOf(a to "A", b to "B"), frozen)
        assertEquals("return 1", a.readText())
        assertEquals("return 1", b.readText())
        assertEquals(b, store().resumeFile())
        rejected { deck.snapshot(first) }
        assertSame(edited, deck.active)
        deck.save(edited)
        deck.open(c)
        assertEquals(listOf(a, b, c), deck.entries.map { it.file })
        val restored = deck.open(a)
        assertEquals(mapOf(a to "A"), deck.snapshot(restored))
        assertEquals(mapOf(a to "A"), drafts)
        assertTrue(deck.drafts().isEmpty())
        assertEquals("B", frozen[b])
        assertEquals("A", restored.text)
        assertEquals("B", b.readText())
    }

    @Test fun snapshotRejectsParkedDiskOrDraftChangesEvenForIdenticalText() {
        val a = file("a.lua")
        val b = file("b.lua")
        val c = file("c.lua")
        deck.update(deck.open(a), "draft", 0, 1)
        deck.update(deck.open(b), "other", 0, 1)
        val active = deck.open(c)
        a.writeText("external")
        rejected { deck.snapshot(active) }
        assertTrue(deck.tabs(root).first().conflict)
        assertSame(active, deck.active)
        assertEquals(c, store().resumeFile())
        deck.close(active, a)
        val concurrent = store()
        val parked = concurrent.open(b)
        concurrent.draft(parked, "temporary", 1)
        concurrent.draft(parked, "other", 1)
        rejected { deck.snapshot(active) }
        assertEquals("external", a.readText())
        assertEquals("return 1", b.readText())
        assertTrue(deck.tabs(root).first().conflict)
    }

    @Test fun fullDeckEvictsOnlyACleanSlotAndNeverOnFailedOpen() {
        val files = (0..DocumentDeck.LIMIT).map { file("file$it.lua") }
        for (path in files.dropLast(1)) deck.update(deck.open(path), "draft", 0, 2)
        rejected { deck.open(files.last()) }
        assertEquals(files.dropLast(1), deck.entries.map { it.file })
        deck.save(deck.open(files[3]))
        deck.open(files[0])
        assertThrows(java.io.IOException::class.java) { deck.open(root.resolve("missing.lua")) }
        assertEquals(files.dropLast(1), deck.entries.map { it.file })
        deck.open(files.last())
        assertEquals(files - files[3], deck.entries.map { it.file })
        assertTrue(deck.entries.dropLast(1).all { it.dirty })
    }

    @Test fun closingActiveAndParkedTabsRetainsBothDraftsAndSelectsNeighbor() {
        val a = file("a.lua")
        val b = file("b.lua")
        val c = file("c.lua")
        deck.update(deck.open(a), "first", 0, 4)
        deck.update(deck.open(b), "second", 0, 3)
        deck.open(c)
        val middle = deck.open(b)
        val next = deck.close(middle, b)
        assertEquals(c, next.file)
        assertSame(next, deck.close(next, a))
        rejected { deck.close(next, c) }
        assertEquals("first", store().open(a).text)
        assertEquals("second", store().open(b).text)
        assertEquals("return 1", a.readText())
        assertEquals("return 1", b.readText())
    }

    @Test fun batchConflictKeepsActiveEditableAndReportsPartialPublication() {
        val a = file("a.lua")
        val b = file("b.lua")
        val c = file("c.lua")
        deck.update(deck.open(a), "A", 0, 1)
        deck.update(deck.open(b), "B", 0, 1)
        val active = deck.update(deck.open(c), "C", 1, 0)
        b.writeText("external")
        rejected { deck.saveAll(active) }
        assertSame(active, deck.active)
        val tabs = deck.tabs(root)
        assertEquals(listOf(false, true, true), tabs.map { it.dirty })
        assertEquals(listOf(false, true, false), tabs.map { it.conflict })
        assertEquals("A", a.readText())
        assertEquals("external", b.readText())
        assertEquals("return 1", c.readText())
        assertEquals(c, store().resumeFile())
        assertEquals("C", store().open(c).text)
        deck.update(active, "C2", 2, 0)
        deck.reload(deck.open(b))
        assertFalse(deck.tabs(root)[1].conflict)
        val result = deck.saveAll(deck.open(c))
        assertEquals("C2", c.readText())
        assertEquals(2, result.anchor)
        assertFalse(deck.tabs(root).any { it.dirty })
    }

    @Test fun createAndSaveAsPreserveSiblingsAndReplaceOnlySourceSlot() {
        val original = file("original.lua")
        val draft = deck.update(deck.open(original), "pending", 1, 3)
        val created = deck.create(draft, root.resolve("new.lua"), copy = false)
        assertEquals("", created.text)
        assertEquals("", created.file.readText())
        val source = deck.open(original)
        rejected { deck.create(source, created.file, copy = true) }
        val copy = deck.create(source, root.resolve("copy.lua"), copy = true)
        assertEquals(listOf(copy.file, created.file), deck.entries.map { it.file })
        assertEquals("pending", copy.file.readText())
        assertEquals("return 1", original.readText())
        assertEquals(1, copy.anchor)
        assertFalse(store().open(original).dirty)
    }

    @Test fun diskMutationWhileParkedPreservesConflictAndRecoveryBytes() {
        val a = file("a.lua")
        val b = file("b.lua")
        deck.update(deck.open(a), "mine", 3, 2)
        deck.open(b)
        a.writeText("theirs")
        val conflicted = deck.open(a)
        assertTrue(conflicted.document.conflict)
        assertEquals(3, conflicted.anchor)
        rejected { deck.save(conflicted) }
        rejected { deck.snapshot(conflicted) }
        assertSame(conflicted, deck.active)
        assertEquals("mine", store().open(a).text)
        assertEquals("theirs", a.readText())
    }

    @Test fun diskAndDraftRacesCannotBePassedToCompilerOrOverwriteParkedWork() {
        val a = file("a.lua")
        val b = file("b.lua")
        val initial = deck.open(a)
        a.writeText("external")
        rejected { deck.snapshot(initial) }
        val current = deck.open(a)
        assertEquals("external", current.text)
        deck.update(current, "first draft", 2, 2)
        val other = deck.open(b)
        val concurrent = store()
        concurrent.draft(concurrent.open(a), "newer draft", 1)
        rejected { deck.open(a) }
        rejected { deck.close(other, a) }
        assertSame(other, deck.active)
        assertEquals("first draft", deck.entries.first().text)
        assertEquals("newer draft", store().open(a).text)
    }
}
