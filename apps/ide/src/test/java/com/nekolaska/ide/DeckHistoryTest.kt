package com.nekolaska.ide

import com.nekolaska.io.EditorDocuments
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DeckHistoryTest {
    @get:Rule val temp = TemporaryFolder(System.getenv("NELUAJ_TEST_TEMP")?.let(::File))
    private val root by lazy { temp.newFolder("project").canonicalFile }
    private val state by lazy { temp.newFolder("private").canonicalFile }
    private val history by lazy { DeckHistory(state, root) }
    private val index get() = state.listFiles()!!.single { it.extension == "tabs" }
    private fun file(name: String) = root.resolve(name).apply {
        requireNotNull(parentFile).mkdirs()
        writeText("return 1")
    }
    private fun fresh() = DocumentDeck(EditorDocuments(state, root))

    @Test fun interruptedNinthTabRestoresLatestDraftAndEvictsOnlyACleanHint() {
        val files = (1..DocumentDeck.LIMIT).map { file("tab$it.lua") }
        val ninth = file("new.lua")
        val old = fresh()
        files.forEach { old.open(it) }
        history.save(old)
        val docs = EditorDocuments(state, root)
        // The history predates these edits, so neither end of the tab list is safe to drop.
        for (path in files - files[3]) docs.draft(docs.open(path), "draft ${path.name}", 1)
        docs.draft(docs.open(ninth), "newest", 4)
        val restored = fresh()
        val latest = restored.resume(history.load(), null, files.first(), root.resolve("nelua.json"))
        assertEquals(ninth, latest.file)
        assertEquals("newest", latest.text)
        assertEquals(4, latest.caret)
        assertEquals(files - files[3] + ninth, restored.entries.map { it.file })
        assertTrue(restored.entries.all { it.dirty })
        assertEquals(ninth, docs.resumeFile())
        assertEquals("return 1", ninth.readText())
    }

    @Test fun fullDirtyDeckKeepsItsSelectionAndLeavesAnotherWindowsDraftRecoverable() {
        val files = (1..DocumentDeck.LIMIT).map { file("tab$it.lua") }
        val old = fresh()
        for (path in files) old.update(old.open(path), "draft ${path.name}", 0, 0)
        old.open(files.first())
        history.save(old)
        val extra = file("other.lua")
        val docs = EditorDocuments(state, root)
        docs.draft(docs.open(extra), "other window", 0)
        val restored = fresh()
        assertEquals(files.first(), restored.resume(history.load(), null, files.first(), root.resolve("nelua.json")).file)
        assertEquals(files, restored.entries.map { it.file })
        assertEquals("other window", docs.open(extra).text)
    }

    @Test fun interruptedHistoryWriteKeepsTheNewDraftAndAnUnreadableLastFileCannotBlockEntry() {
        val main = file("main.lua")
        val config = file("nelua.json")
        val missing = file("new.lua")
        val previous = fresh()
        previous.open(main)
        history.save(previous)
        val docs = EditorDocuments(state, root)
        docs.draft(docs.open(missing), "unsynced", 3)
        val restored = fresh()
        val selected = restored.resume(history.load(), null, main, config)
        assertEquals(missing, selected.file)
        assertEquals("unsynced", selected.text)
        assertEquals(3, selected.caret)
        assertEquals(listOf(main, missing), restored.entries.map { it.file })
        val bad = file("binary.lua")
        docs.open(bad)
        bad.writeBytes(byteArrayOf(0))
        assertEquals(main, fresh().resume(emptyList(), null, main, config).file)
        main.writeBytes(byteArrayOf(0))
        assertEquals(config, fresh().resume(emptyList(), null, main, config).file)
        assertEquals("unsynced", docs.open(missing).text)
    }

    @Test fun restartRestoresOrderActiveSelectionAndOldDraftWithoutCopyingSource() {
        val first = file("a/main.lua")
        val second = file("b/main.lua")
        val docs = EditorDocuments(state, root)
        docs.draft(docs.open(first), "😀private text", 2)
        assertTrue(history.load().isEmpty())
        val deck = fresh()
        deck.open(first)
        deck.update(deck.open(second), "return 1", 1, 5)
        deck.checkpoint(deck.update(deck.open(first), "😀private text", 8, 2))
        history.save(deck)
        assertFalse(index.readText().contains("private text"))
        assertTrue(DeckHistory(state, temp.newFolder("other").canonicalFile).load().isEmpty())
        val restored = fresh()
        val selected = restored.restore(DeckHistory(state, root).load())!!
        assertEquals(listOf(first, second), restored.entries.map { it.file })
        assertEquals(first, selected.file)
        assertEquals("😀private text", selected.text)
        assertEquals(8, selected.anchor)
        assertEquals(2, selected.caret)
        assertEquals(1, restored.entries.last().anchor)
        assertEquals(5, restored.entries.last().caret)
        assertEquals(first, docs.resumeFile())
    }

    @Test fun staleMissingAndMalformedRowsNeverHideValidSiblings() {
        val stale = file("stale.lua")
        val gone = file("gone.lua")
        val valid = file("valid.lua")
        val deck = fresh()
        deck.open(stale)
        deck.open(gone)
        deck.open(valid)
        history.save(deck)
        stale.writeText("changed")
        assertTrue(gone.delete())
        val rows = index.readLines()
        val bad = rows.last().substringBeforeLast('\t') + "\t../outside.lua"
        val header = (rows.first() + "\n" + bad + "\n").toByteArray()
        index.writeBytes(header + byteArrayOf(-1, 10) + rows.drop(1).joinToString("\n").toByteArray())
        assertEquals(3, history.load().size)
        val restored = fresh()
        assertEquals(valid, restored.restore(history.load())!!.file)
        assertEquals(listOf(valid), restored.entries.map { it.file })
        index.writeText("x".repeat(32769))
        assertTrue(history.load().isEmpty())
    }

    @Test fun externalDraftWinsOverStaleSelectionAndRepairKeepsOtherTabs() {
        val a = file("a.lua")
        val config = file("nelua.json")
        val deck = fresh()
        deck.checkpoint(deck.update(deck.open(a), "local draft", 7, 1))
        history.save(deck)
        val other = EditorDocuments(state, root)
        other.draft(other.open(a), "different", 3)
        a.writeText("external")
        val recovered = fresh()
        assertEquals(config, recovered.restore(history.load(), config)!!.file)
        val parked = recovered.entries.first()
        assertTrue(parked.document.conflict)
        assertEquals("different", parked.text)
        assertEquals(3, parked.caret)
        assertEquals(3, parked.anchor)
        assertEquals("external", a.readText())
    }
}
