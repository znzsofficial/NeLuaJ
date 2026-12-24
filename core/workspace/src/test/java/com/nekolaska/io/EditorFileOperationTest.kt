package com.nekolaska.io

import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EditorFileOperationTest {
    @get:Rule val temp = TemporaryFolder(System.getenv("NELUAJ_TEST_TEMP")?.let(::File))
    private val root by lazy { temp.newFolder("project").canonicalFile }
    private val state by lazy { temp.newFolder("private").canonicalFile }
    private val docs by lazy { EditorDocuments(state, root) }
    private val files get() = docs.files
    private val closed = emptyList<File>()
    private val original by lazy { root.resolve("data.lua").apply { writeText("\uFEFF-- 😀\r\nreturn 3") } }
    private fun prepare(file: File = original) = files.prepare(file, closed)
    private fun rejected(block: () -> Unit) = assertThrows(EditorDocumentConflict::class.java) { block() }

    @After fun clear() { FileMutationEngine.checkpoint = null }

    @Test fun copyRenameMoveAndDeletePreserveExactBytes() {
        val bytes = original.readBytes()
        val copy = root.resolve("copy.lua")
        files.copy(prepare(), copy, closed)
        assertArrayEquals(bytes, copy.readBytes())
        val renamed = root.resolve("renamed.lua")
        files.move(prepare(copy), renamed, closed)
        assertFalse(copy.exists())
        val moved = root.resolve("sub").apply { mkdir() }.resolve("renamed.lua")
        files.move(prepare(renamed), moved, closed)
        assertFalse(renamed.exists())
        assertArrayEquals(bytes, moved.readBytes())
        files.delete(prepare(moved), closed)
        assertFalse(moved.exists())
        assertArrayEquals(bytes, original.readBytes())
    }

    @Test fun openDraftAndTargetCollisionsAreCheckedAgainAfterConfirmation() {
        val source = prepare()
        rejected { files.prepare(original, listOf(original)) }
        rejected { files.delete(source, listOf(original)) }
        val target = root.resolve("copy.lua")
        rejected { files.copy(source, target, listOf(target)) }
        target.writeText("target")
        rejected { files.move(source, target, closed) }
        docs.draft(docs.open(target), "unpublished", 0)
        assertTrue(target.delete())
        rejected { files.copy(source, target, closed) }
        docs.draft(docs.open(original), "changed", 1)
        rejected { files.delete(source, closed) }
        assertEquals("changed", docs.open(original).text)
        assertEquals("unpublished", docs.open(target).text)
        assertFalse(target.exists())
    }

    @Test fun protectedNamesAndScopeCannotBeBypassed() {
        for (name in listOf("main.lua", "nelua.json")) {
            val path = root.resolve(name).apply { writeText("required") }
            val source = prepare(path)
            assertFalse(source.canMove)
            assertThrows(IllegalArgumentException::class.java) { files.delete(source, closed) }
            assertThrows(IllegalArgumentException::class.java) { files.move(source, original, closed) }
            assertTrue(path.exists())
        }
        val source = prepare()
        val outside = temp.root.resolve("else.lua")
        assertThrows(FileMutationFailure::class.java) { files.copy(source, outside, closed) }
        assertFalse(outside.exists())
        assertThrows(IllegalArgumentException::class.java) {
            EditorDocuments(state, root).files.delete(source, closed)
        }
        original.writeText("external")
        rejected { files.delete(source, closed) }
        assertEquals("external", original.readText())
    }

    @Test fun sourceChangedDuringCopyStagingAbortsPublication() {
        val target = root.resolve("copy.lua")
        FileMutationEngine.checkpoint = { if (it == "staged:0") original.writeText("external") }
        rejected { files.copy(prepare(), target, closed) }
        assertFalse(target.exists())
        assertEquals("external", original.readText())
    }

    @Test fun matchingExternalDestinationDuringRenameIsNeverRemovedByRollback() {
        val target = root.resolve("copy.lua")
        val bytes = original.readBytes()
        FileMutationEngine.checkpoint = { if (it == "staged:1") target.writeBytes(bytes) }
        rejected { files.move(prepare(), target, closed) }
        assertArrayEquals(bytes, target.readBytes())
        assertArrayEquals(bytes, original.readBytes())
    }

    @Test fun interruptedRenameRecoversFromProjectPrivateJournal() {
        val target = root.resolve("copy.lua")
        val bytes = original.readBytes()
        FileMutationEngine.checkpoint = { if (it == "published:0") throw Interrupted() }
        assertThrows(Interrupted::class.java) { files.move(prepare(), target, closed) }
        FileMutationEngine.checkpoint = null
        EditorDocuments(state, root).files.recover()
        assertArrayEquals(bytes, original.readBytes())
        assertFalse(target.exists())
    }

    private class Interrupted : Error()
}
