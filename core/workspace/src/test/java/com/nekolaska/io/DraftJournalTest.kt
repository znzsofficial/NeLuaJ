package com.nekolaska.io

import com.nekolaska.io.EditorDocumentStore.Record
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class DraftJournalTest {
    @get:Rule val temp = TemporaryFolder(System.getenv("NELUAJ_TEST_TEMP")?.let(::File))
    private val root by lazy { temp.newFolder("project").canonicalFile }
    private val state by lazy { temp.newFolder("state").canonicalFile }
    private val key = "1".repeat(64)
    private fun store() = EditorDocumentStore(state, root.toPath(), key)
    private fun record(text: String?) = Record("a".repeat(64), 2, text)
    private class InterruptedWrite : Error()

    @Test fun fullBatchRecoversAfterNinthWriteAndCanBeRepublished() {
        val s = store()
        val rows = (1..EditorDocuments.MAX_OPEN).map { i ->
            val old = record("draft $i")
            s.put("$i.lua", old)
            DraftJournal.Change("$i.lua", old, record("edit $i"))
        }
        assertThrows(InterruptedWrite::class.java) { s.putBatch(rows) { if (it == 8) throw InterruptedWrite() } }
        EditorDocuments(state, root, key)
        for (row in rows) assertEquals(row.prior, store().load(row.name))
        store().putBatch(rows) { }
        assertEquals(rows.map { root.resolve(it.name) }, EditorDocuments(state, root, key).batchDrafts())
    }

    @Test fun actualWriteFailureLeavesJournalForRetryAndKeepsNewerRecord() {
        val s = store()
        val old = record("original")
        s.put("a.lua", old)
        val rows = listOf(DraftJournal.Change("a.lua", old, record("first")),
            DraftJournal.Change("b.lua", null, record("second")))
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest("b.lua".toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val obstruction = state.resolve(key).resolve("$hash.json")
        assertThrows(IOException::class.java) {
            s.putBatch(rows) { if (it == 0) {
                assertTrue(obstruction.mkdir())
                obstruction.resolve("occupied").writeText("another writer")
            } }
        }
        assertEquals(old, store().load("a.lua"))
        assertEquals("another writer", obstruction.resolve("occupied").readText())
        assertTrue(obstruction.resolve("occupied").delete())
        assertTrue(obstruction.delete())
        val newer = record("another session")
        store().put("b.lua", newer)
        EditorDocuments(state, root, key)
        assertEquals(old, store().load("a.lua"))
        assertEquals(newer, store().load("b.lua"))
    }

    @Test fun failureRestoresOriginalRevisionAndDeletesPreviouslyAbsentRecord() {
        val s = store()
        val old = record("旧😀\r\n")
        s.put("a.lua", old)
        val rows = listOf(DraftJournal.Change("a.lua", old, record(null)),
            DraftJournal.Change("b.lua", null, record("new")))
        assertThrows(IOException::class.java) { s.putBatch(rows) { if (it == 1) throw IOException("full") } }
        assertEquals(old, store().load("a.lua"))
        assertNull(store().load("b.lua"))
        assertNull(store().batchHints())
    }

    @Test fun restartAfterPartialUndoRestoresOnlyOwnedRevisions() {
        val s = store()
        val rows = listOf("a.lua", "b.lua", "c.lua").map { name ->
            val old = record("draft $name")
            s.put(name, old)
            DraftJournal.Change(name, old, record(null))
        }
        assertThrows(InterruptedWrite::class.java) { s.putBatch(rows) { if (it == 1) throw InterruptedWrite() } }
        assertEquals(rows[0].next, store().load("a.lua"))
        val newer = record(null)
        store().put("b.lua", newer)
        repeat(2) {
            EditorDocuments(state, root, key)
            assertEquals(rows[0].prior, store().load("a.lua"))
            assertEquals(newer, store().load("b.lua"))
            assertEquals(rows[2].prior, store().load("c.lua"))
        }
    }

    @Test fun restartAfterFinalWriteKeepsHintsUntilHistoryIsDurable() {
        val rows = listOf("a.lua", "b.lua").map { DraftJournal.Change(it, null, record("new")) }
        assertThrows(InterruptedWrite::class.java) { store().putBatch(rows) { if (it == 1) throw InterruptedWrite() } }
        val expected = rows.map { root.resolve(it.name) }
        assertEquals(expected, EditorDocuments(state, root, key).batchDrafts())
        val reopened = EditorDocuments(state, root, key)
        assertEquals(expected, reopened.batchDrafts())
        reopened.acknowledgeBatch()
        assertTrue(EditorDocuments(state, root, key).batchDrafts().isEmpty())
        assertEquals(rows[1].next, store().load("b.lua"))
    }
}
