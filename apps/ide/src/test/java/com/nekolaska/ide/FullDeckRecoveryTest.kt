package com.nekolaska.ide

import com.nekolaska.io.EditorDocumentConflict
import com.nekolaska.io.EditorDocuments
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A8Live-shaped cold starts. Freeze private state before resume can change the last-file hint. */
class FullDeckRecoveryTest {
    @get:Rule val temp = TemporaryFolder(System.getenv("NELUAJ_TEST_TEMP")?.let(::File))
    private val root by lazy { temp.newFolder("project").canonicalFile }
    private val state by lazy { temp.newFolder("private").canonicalFile }
    private val identity = ProjectIdentity.fresh()
    private val main by lazy { file("main.lua") }
    private val config by lazy { file("nelua.json", "{}") }
    private val files by lazy {
        // The Windows fixture writes CRLF (13,521 bytes per filler).
        val filler = "local v=1\r\n" + "-- 1234567890\r\n".repeat(900) + "return v\r\n"
        listOf(main, file("fix.lua"), file("input.lua")) +
            (0..12).map { file("t${it.toString().padStart(2, '0')}.lua", filler) }
    }

    private fun file(path: String, text: String = "return 'original'") = root.resolve(path).apply {
        requireNotNull(parentFile).mkdirs()
        writeText(text)
    }

    private fun documents(dir: File) = EditorDocuments(dir, root, identity.key)
    private fun deck(dir: File) = DocumentDeck(documents(dir), DraftCopies(dir, root, identity))
    private fun persist(deck: DocumentDeck, dir: File) {
        deck.suspendEditing(requireNotNull(deck.active))
        DeckHistory(dir, root, identity).save(deck)
        deck.historySaved()
    }

    private fun baseline(paths: List<File>, selected: File, drafts: Map<File, String> = emptyMap()) {
        assertEquals(16, paths.size)
        val open = deck(state)
        for (path in paths) {
            val entry = open.open(path)
            open.update(entry, drafts[path] ?: entry.text, 8, 2)
        }
        open.open(selected)
        persist(open, state)
    }

    private fun fork(): File = temp.newFolder().canonicalFile.also { check(state.copyRecursively(it)) }

    private fun resume(dir: File, paths: List<File>, selected: File): DocumentDeck {
        val before = paths.associateWith { if (it.exists()) it.readBytes() else null }
        val restored = deck(dir)
        val rows = DeckHistory(dir, root, identity).load()
        val active = restored.resume(rows, null, main, config)
        assertEquals(paths.map { it.relativeTo(root) }, restored.entries.map { it.file.relativeTo(root) })
        assertEquals(selected, active.file)
        assertEquals(selected, documents(dir).resumeFile())
        for ((path, bytes) in before) {
            if (bytes == null) assertFalse(path.exists()) else assertArrayEquals(path.name, bytes, path.readBytes())
        }
        return restored
    }

    @Test fun cleanExternalChangeSkipsOnlyTheObsoleteHintAndManualReopenSurvivesRestart() {
        baseline(files, files.last())
        val clean = resume(fork(), files, files.last())
        assertTrue(clean.entries.all { !it.dirty && it.anchor == 8 && it.caret == 2 })
        val dir = fork()
        main.writeText("return 'external'")
        val skipped = resume(dir, files - main, files.last())
        assertFalse(skipped.tabs(root).any { it.dirty || it.conflict })
        assertEquals("return 'external'", main.readText())
        persist(skipped, dir)
        val reopened = skipped.open(main)
        assertEquals("return 'external'", reopened.text)
        assertEquals(reopened.caret, reopened.anchor)
        persist(skipped, dir)
        resume(dir, files - main + main, main)
        assertEquals(16, DeckHistory(state, root, identity).load().size)
    }

    @Test fun obsoleteActiveHintFallsBackWithoutLosingParkedDraft() {
        val middle = files[7]
        baseline(files, middle, mapOf(main to "return 'parked'"))
        middle.writeText(middle.readText().replace("v=1", "v=2"))
        val restored = resume(fork(), files - middle, files.last())
        assertEquals(mapOf(main to "return 'parked'"), restored.drafts())
        assertEquals("return 'original'", main.readText())
        assertTrue(middle.readText().startsWith("local v=2"))
    }

    @Test fun rewrittenActiveAndDeletedSameNameDraftKeepBothVersionsAndRejectOverwrite() {
        val sibling = file("lib/main.lua")
        val paths = files.dropLast(1) + sibling
        val dirty = mapOf(main to "return 'editor'", sibling to "return 'sibling'")
        baseline(paths, main, dirty)
        val cleanDisk = resume(fork(), paths, main)
        assertFalse(cleanDisk.tabs(root).any { it.conflict })
        val expected = cleanDisk.entries.associateBy { it.file }
        main.writeText("return 'external'")
        assertTrue(sibling.delete())
        val dir = fork()
        val restored = resume(dir, paths, main)
        assertEquals(dirty.keys, restored.tabs(root).filter { it.conflict }.map { it.file }.toSet())
        for (entry in restored.entries) {
            val old = expected.getValue(entry.file)
            assertEquals(old.version, entry.version)
            assertEquals(dirty[entry.file] ?: old.text, entry.text)
            assertEquals(8 to 2, entry.anchor to entry.caret)
        }
        for ((path, text) in dirty) {
            val entry = restored.open(path)
            assertThrows(EditorDocumentConflict::class.java) { restored.save(entry) }
            assertEquals(text, documents(dir).open(path).text)
            val copy = restored.create(entry, root.resolve("recovered-${path.parentFile!!.name}.lua"), copy = true)
            assertEquals(text, copy.file.readText())
            assertFalse(copy.dirty)
        }
        assertFalse(DraftCopies(dir, root, identity).pending())
        assertEquals("return 'external'", main.readText())
        assertFalse(sibling.exists())
    }

    @Test fun draftAlreadyOnDiskKeepsItsTabAndSelectionButAdoptsTheNewDiskVersion() {
        val text = "return 'matching draft'"
        baseline(files, main, mapOf(main to text))
        val dir = fork()
        val previous = DeckHistory(dir, root, identity).load().single { it.selected }
        assertEquals(DeckHistory.digest(text), previous.fingerprint)
        main.writeText(text)
        // Another reader may already have retired the duplicate recovery record.
        val published = documents(dir).open(main)
        assertFalse(published.dirty)
        assertNotEquals(previous.fingerprint, published.version)
        val restored = resume(dir, files, main)
        val active = requireNotNull(restored.active)
        assertEquals(text, active.text)
        assertEquals(8 to 2, active.anchor to active.caret)
        assertFalse(active.dirty || active.document.conflict)
        assertEquals(published.version, active.version)
        persist(restored, dir)
        assertEquals(published.version, DeckHistory(dir, root, identity).load().single { it.selected }.fingerprint)
        main.writeText("return 'intervening change'")
        val edit = restored.update(active, "my next draft", 4, 2)
        assertThrows(EditorDocumentConflict::class.java) { restored.save(edit) }
        assertEquals("return 'intervening change'", main.readText())
        assertEquals(edit.text, documents(dir).open(main).text)
    }

    @Test fun newerPrivateTextInvalidatesOnlyItsSelectionAndLeavesDiskUntouched() {
        baseline(files, main, mapOf(main to "return 'draft'"))
        val dir = fork()
        val writer = documents(dir)
        writer.draft(writer.open(main), "return 'latest'", 5)
        val restored = resume(dir, files, main)
        val active = requireNotNull(restored.active)
        assertEquals("return 'latest'", active.text)
        assertEquals(5 to 5, active.anchor to active.caret)
        assertTrue(restored.entries.drop(1).all { it.anchor == 8 && it.caret == 2 })
        assertEquals("return 'original'", main.readText())
        assertEquals("return 'draft'", documents(state).open(main).text)
    }
}
