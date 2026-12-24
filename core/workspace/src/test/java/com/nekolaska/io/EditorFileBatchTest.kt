package com.nekolaska.io

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EditorFileBatchTest {
    @get:Rule val temp = TemporaryFolder(System.getenv("NELUAJ_TEST_TEMP")?.let(::File))
    private val root by lazy { temp.newFolder("project").canonicalFile }
    private val state by lazy { temp.newFolder("private").canonicalFile }
    private val docs by lazy { EditorDocuments(state, root) }
    private val ops get() = docs.files
    private val closed = emptyList<File>()
    private fun file(path: String) = root.resolve(path).apply { parentFile!!.mkdirs(); writeText("\uFEFF$path\r\n") }

    @Test fun partialRemovalChecksVersionsDraftsAndOpenFilesAgain() {
        val files = listOf("ok.lua", "main.lua", "nelua.json", "open.lua", "draft.lua", "external.lua").map(::file)
        val bytes = files.first().readBytes()
        val items = ops.prepareBatch(files, closed)
        docs.draft(docs.open(files[4]), "draft", 0)
        files.last().writeText("external")
        val results = ops.batch(items, TreeAction.REMOVE, "", listOf(files[3]))
        assertNull(results.first().error)
        assertTrue(results.drop(1).all { it.error != null && it.file.exists() })
        assertFalse(files.first().exists())
        val restarted = EditorDocuments(state, root).files
        val undo = restarted.undoList().single()
        files.first().writeText("occupied")
        assertNotNull(restarted.undo(listOf(undo), closed).single().error)
        assertEquals("occupied", files.first().readText())
        assertTrue(files.first().delete())
        assertNull(restarted.undo(listOf(undo), closed).single().error)
        assertArrayEquals(bytes, files.first().readBytes())
        assertTrue(restarted.undoList().isEmpty())
    }

    @Test fun duplicateNamesAndOccupiedTargetsNeverPickAWinner() {
        val files = listOf("one/a.lua", "two/A.lua", "existing.lua", "other.lua").map(::file)
        val occupied = file("to/existing.lua")
        val results = ops.batch(ops.prepareBatch(files, closed), TreeAction.MOVE, "to", closed)
        assertTrue(results.take(3).all { it.error != null && it.file.exists() })
        assertEquals("\uFEFFto/existing.lua\r\n", occupied.readText())
        assertFalse(files.last().exists())
        assertNull(ops.undo(ops.undoList(), closed).single().error)
        assertTrue(files.last().exists())
    }

    @Test fun previewStaysBoundToChosenRowsAndReturnsOnlyItsOwnUndoRecords() {
        val prior = file("previous.lua")
        ops.delete(ops.prepare(prior, closed), closed)
        val first = file("lib/alpha.lua")
        val second = file("ui/beta.lua")
        val occupied = file("archive/ALPHA.lua")
        file("backup/hidden.lua")
        val bytes = second.readBytes()
        val items = ops.prepareBatch(listOf(first, second), closed)
        val top = ops.preview(items, TreeAction.MOVE, "", closed)
        assertEquals(listOf("archive", "lib", "ui"), top.directories.map { it.relative })
        val preview = ops.preview(items, TreeAction.MOVE, "archive", closed)
        assertNotNull(preview.items.first().error)
        assertNull(preview.items.last().error)
        assertTrue(occupied.delete())
        val result = ops.batch(preview, closed)
        assertTrue(first.exists())
        assertFalse(second.exists())
        val tickets = result.mapNotNull { it.undo }
        assertEquals(1, tickets.size)
        assertNull(ops.undo(tickets, closed).single().error)
        assertArrayEquals(bytes, second.readBytes())
        assertFalse(prior.exists())
        assertEquals("previous.lua", ops.undoList().single().source)
    }

    @Test fun previewChecksNewTargetsAndDirectoryReplacementAtCommit() {
        val file = file("src/data.lua")
        val target = root.resolve("to").apply { mkdir() }
        val items = ops.prepareBatch(listOf(file), closed)
        val plan = ops.preview(items, TreeAction.MOVE, "to", closed)
        assertTrue(target.renameTo(root.resolve("previous")))
        assertTrue(target.mkdir())
        assertNotNull(ops.batch(plan, closed).single().error)
        assertTrue(file.exists())
        val next = ops.preview(items, TreeAction.MOVE, "to", closed)
        val occupied = target.resolve(file.name).apply { writeText("external") }
        assertNotNull(ops.batch(next, closed).single().error)
        assertEquals("external", occupied.readText())
        assertTrue(file.exists())
        assertTrue(ops.undoList().isEmpty())
    }

    @Test fun privateHistoryFollowsStableKeyAcrossProjectRename() {
        val key = "a".repeat(64)
        val before = EditorDocuments(state, root, key).files
        val source = file("lib/data.lua")
        val bytes = source.readBytes()
        before.delete(before.prepare(source, closed), closed)
        val renamed = temp.root.resolve("renamed").canonicalFile
        assertTrue(root.renameTo(renamed))
        val after = EditorDocuments(state, renamed, key).files
        assertNull(after.undo(after.undoList(), closed).single().error)
        assertArrayEquals(bytes, renamed.resolve("lib/data.lua").readBytes())
    }

    @Test fun undoCopyPreservesLastRemainingCopy() {
        val source = file("data.lua")
        val target = root.resolve("to").apply { mkdir() }.resolve(source.name)
        val items = ops.prepareBatch(listOf(source), closed)
        assertNull(ops.batch(items, TreeAction.COPY, "to", closed).single().error)
        assertTrue(source.delete())
        assertNotNull(ops.undo(ops.undoList(), closed).single().error)
        assertTrue(target.exists())
    }

    @Test fun interruptedIntentCannotAuthorizeDeletingIdenticalExternalFile() {
        val source = file("data.lua")
        val target = root.resolve("to").apply { mkdir() }.resolve(source.name)
        val items = ops.prepareBatch(listOf(source), closed)
        class Stop : Error()
        FileMutationEngine.checkpoint = { if (it == "staged:0") throw Stop() }
        try {
            assertThrows(Stop::class.java) { ops.batch(items, TreeAction.COPY, "to", closed) }
        } finally { FileMutationEngine.checkpoint = null }
        target.writeBytes(source.readBytes())
        assertTrue(EditorDocuments(state, root).files.undoList().isEmpty())
        assertArrayEquals(source.readBytes(), target.readBytes())
    }

    @Test fun restoreAsProtectsDraftsAndExistingFilesWhenParentIsGone() {
        val source = file("lib/data.lua")
        val bytes = source.readBytes()
        ops.delete(ops.prepare(source, closed), closed)
        assertTrue(source.parentFile!!.delete())
        val item = ops.undoList().single()
        val occupied = file("existing.lua")
        val draft = file("draft.lua")
        docs.draft(docs.open(draft), "draft", 0)
        assertTrue(draft.delete())
        for (name in listOf("main.lua", "nelua.json", "../bad.lua", occupied.name, draft.name)) {
            assertThrows(Exception::class.java) { ops.restoreAs(item, name, closed) }
        }
        assertNotNull(ops.undo(listOf(item), closed).single().error)
        assertArrayEquals(bytes, ops.restoreAs(item, "found.lua", closed).readBytes())
        assertTrue(ops.undoList().isEmpty())
    }

    @Test fun fullQueueEvictsOnlyOldMetadataAndSkipsDamagedRecords() {
        val source = file("source.lua")
        val removed = file("removed.lua")
        ops.delete(ops.prepare(removed, closed), closed)
        val dir = state.walkTopDown().single { it.name == "tree-undo" }
        val broken = dir.resolve("${java.util.UUID.randomUUID()}.json").apply { writeText("broken") }
        val history = FileTreeHistory(dir.parentFile!!.resolve("file-operations").path)
        val prepared = ops.prepare(source, closed)
        repeat(99) { index ->
            val item = history.prepare(TreeAction.COPY, prepared, "to/$index.lua")()
            history.confirm(item)
            assertTrue(dir.resolve(item.id).setLastModified(1000000000000L + index * 2000L))
        }
        val records = ops.undoList()
        assertEquals(99, records.size)
        assertFalse(records.any { it.target == "to/0.lua" })
        assertTrue(records.any { it.target == "to/98.lua" })
        assertEquals("broken", broken.readText())
        assertNull(ops.undo(records.filter { it.action == TreeAction.REMOVE }, closed).single().error)
        assertTrue(removed.exists())
    }

    @Test fun undoCopyRefusesExternalEditsOpenTabsAndDrafts() {
        val files = listOf("a.lua", "b.lua", "c.lua", "d.lua").map(::file)
        val folder = root.resolve("to").apply { mkdir() }
        assertTrue(ops.batch(ops.prepareBatch(files, closed), TreeAction.COPY, "to", closed).all { it.error == null })
        val targets = files.map { folder.resolve(it.name) }
        targets[0].writeText("external")
        docs.draft(docs.open(targets[1]), "draft", 0)
        val results = ops.undo(ops.undoList(), listOf(targets[2]))
        assertEquals(3, results.count { it.error != null })
        assertEquals("external", targets[0].readText())
        assertTrue(targets.take(3).all { it.exists() })
        assertFalse(targets.last().exists())
        assertTrue(files.all { it.exists() })
    }
}
