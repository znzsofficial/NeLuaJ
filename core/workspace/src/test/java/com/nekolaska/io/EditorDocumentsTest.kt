package com.nekolaska.io

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files

class EditorDocumentsTest {
    @get:Rule val temp = TemporaryFolder()
    private val root by lazy { temp.newFolder("project").canonicalFile }
    private val state by lazy { temp.newFolder("private").canonicalFile }
    private val main by lazy { root.resolve("main.lua").apply { writeText("disk") } }
    private fun session() = EditorDocuments(state, root)
    private fun version(file: File) = JSONObject(FileMutationEngine.observe(file.path)).getString("version")

    @After fun clearHooks() { FileMutationEngine.checkpoint = null }

    @Test fun utf16CursorAndBomUseTheSameBytesAsDefinitionNavigation() {
        val body = "\ufeff-- 😀\r\nreturn 1\r\n"
        main.writeText(body)
        val docs = session()
        val initial = docs.open(main, version(main))
        assertEquals(body, initial.text)
        assertFalse(initial.dirty)
        docs.draft(initial, body, body.indexOf("😀") + 1)
        assertEquals(body.indexOf("😀"), session().open(main).cursor)
        val replacement = body.replace("1", "2")
        val saved = docs.save(initial, replacement, Int.MAX_VALUE)
        assertArrayEquals(replacement.toByteArray(), main.readBytes())
        assertEquals(version(main), saved.version)
        assertEquals(replacement.length, saved.cursor)
        assertFalse(saved.dirty)
        assertThrows(EditorDocumentConflict::class.java) { docs.draft(initial, "late", 0) }
        assertThrows(EditorDocumentConflict::class.java) { docs.open(main, initial.version) }
        assertEquals(replacement, docs.open(main, saved.version).text)
    }

    @Test fun draftRestoresWithoutDiskWriteAndInvalidatesVersionedJumpUntilReverted() {
        val docs = session()
        val original = docs.open(main)
        val body = "local x = '中文'\nreturn x"
        docs.draft(original, body, 5)
        assertEquals("disk", main.readText())
        assertEquals(listOf(main), root.listFiles()!!.toList())
        val restarted = session()
        assertEquals(main, restarted.resumeFile())
        assertThrows(EditorDocumentConflict::class.java) { restarted.open(main, original.version) }
        val recovered = restarted.open(main)
        assertEquals(body, recovered.text)
        assertEquals(5, recovered.cursor)
        assertTrue(recovered.dirty)
        assertFalse(recovered.conflict)
        assertFalse(recovered.isDirty("disk"))
        restarted.draft(recovered, "disk", -2)
        val clean = session().open(main, original.version)
        assertFalse(clean.dirty)
        assertEquals(0, clean.cursor)
        assertTrue(main.delete())
        assertNull(session().resumeFile())
    }

    @Test fun staleDiskBlocksSaveAndOffersLosslessSaveAs() {
        val docs = session()
        val initial = docs.open(main)
        main.writeText("external")
        assertThrows(EditorDocumentConflict::class.java) { docs.save(initial, "mine", 3) }
        val recovery = session()
        val conflict = recovery.open(main)
        assertTrue(conflict.dirty)
        assertTrue(conflict.conflict)
        assertEquals(initial.version, conflict.version)
        assertEquals("mine", conflict.text)
        assertThrows(EditorDocumentConflict::class.java) { recovery.save(conflict, "mine", 3) }
        assertThrows(EditorDocumentConflict::class.java) { recovery.create(main, "mine") }
        val copy = recovery.saveAs(conflict, root.resolve("copy.lua"), conflict.text, conflict.cursor)
        assertEquals(copy.file, session().resumeFile())
        assertEquals("mine", copy.file.readText())
        assertEquals(3, copy.cursor)
        assertEquals("external", main.readText())
        assertFalse(session().open(main).dirty)
    }

    @Test fun saveAsCannotRecreateDeletedOriginalOrAdoptAnotherFilesDraft() {
        val docs = session()
        val doc = docs.open(main)
        assertTrue(main.delete())
        for (path in listOf(main, root.resolve("MAIN.lua"), root.resolve("./main.lua")))
            assertThrows(EditorDocumentConflict::class.java) { docs.saveAs(doc, path, "new", 2) }
        assertFalse(main.exists())
        val target = root.resolve("target.lua").apply { writeText("other") }
        assertThrows(EditorDocumentConflict::class.java) { docs.saveAs(doc, target, "new", 2) }
        assertEquals("other", target.readText())
        val other = session()
        other.draft(other.open(target), "pending", 1)
        assertTrue(target.delete())
        assertThrows(EditorDocumentConflict::class.java) { docs.saveAs(doc, target, "new", 2) }
        assertFalse(target.exists())
        assertEquals("pending", other.open(target).text)
        assertEquals("new", docs.saveAs(doc, root.resolve("different.lua"), "new", 2).text)
        assertThrows(EditorDocumentConflict::class.java) { docs.saveAs(doc, root.resolve("stale.lua"), "late", 4) }
    }

    @Test fun saveAsNeverDeletesAnotherSessionsDraftEvenWhenItsTextAndCursorReturnToTheSameValue() {
        val first = session()
        val source = first.open(main)
        first.draft(source, "A", 1)
        val second = session()
        val newer = second.open(main)
        second.draft(newer, "B", 1)
        second.draft(newer, "A", 1)
        assertThrows(EditorDocumentConflict::class.java) { first.save(source, "mine", 4) }
        val copy = first.saveAs(source, root.resolve("copy.lua"), "mine", 4)
        assertEquals("mine", copy.file.readText())
        assertEquals(copy.file, session().resumeFile())
        assertEquals("A", session().open(main).text)
        assertEquals("disk", main.readText())
        assertEquals("theirs", second.save(newer, "theirs", 3).text)
    }

    @Test fun successfulSaveAsSurvivesDamageToTheOriginalPrivateRecord() {
        val docs = session()
        val source = docs.open(main)
        docs.draft(source, "old draft", 1)
        val record = state.walkTopDown().single { it.extension == "json" }
        FileMutationEngine.checkpoint = { if (it == "save-published") record.writeText("{damaged") }
        val copy = docs.saveAs(source, root.resolve("copy.lua"), "new text", 8)
        assertEquals("new text", copy.file.readText())
        assertEquals(version(copy.file), copy.version)
        assertEquals(copy.file, session().resumeFile())
        assertEquals("{damaged", record.readText())
        assertEquals("disk", main.readText())
    }

    @Test fun saveAsRequiresVerifiedPublicationBeforeForgettingItsDraft() {
        val docs = session()
        val source = docs.open(main)
        docs.draft(source, "local", 3)
        val raced = root.resolve("raced.lua")
        FileMutationEngine.checkpoint = { if (it == "save-published") raced.writeText("other writer") }
        assertThrows(EditorDocumentConflict::class.java) { docs.saveAs(source, raced, "local", 3) }
        assertEquals("other writer", raced.readText())
        assertEquals("local", session().open(main).text)
        FileMutationEngine.checkpoint = { if (it == "save-published") throw IOException("late report") }
        val confirmed = docs.saveAs(source, root.resolve("copy.lua"), "local", 3)
        assertEquals(version(confirmed.file), confirmed.version)
        assertEquals("local", confirmed.file.readText())
        assertEquals("disk", session().open(main).text)
    }

    @Test fun deletedFileKeepsDraftAndReloadDiscardsItOnlyOnSuccessfulRead() {
        val docs = session()
        docs.draft(docs.open(main), "unfinished", 2)
        assertTrue(main.delete())
        val other = session()
        assertEquals(main, other.resumeFile())
        val orphan = other.open(main)
        assertTrue(orphan.conflict)
        assertThrows(IOException::class.java) { other.reload(orphan) }
        assertThrows(EditorDocumentConflict::class.java) { other.create(main) }
        assertFalse(main.exists())
        main.writeBytes(byteArrayOf(0xc3.toByte(), 0x28))
        assertThrows(IOException::class.java) { other.reload(orphan) }
        assertEquals("unfinished", session().open(main).text)
        main.writeText("new")
        val clean = other.reload(orphan)
        assertEquals("new", clean.text)
        assertFalse(clean.dirty)
        assertFalse(session().open(main).dirty)
    }

    @Test fun concurrentEditorCannotReplaceOrDiscardNewerDraft() {
        val first = session()
        val second = session()
        val newer = first.open(main)
        val stale = second.open(main)
        first.draft(newer, "latest", 1)
        assertThrows(EditorDocumentConflict::class.java) { second.draft(stale, "lost", 0) }
        assertThrows(EditorDocumentConflict::class.java) { second.save(stale, "lost", 0) }
        assertThrows(EditorDocumentConflict::class.java) { second.discard(stale) }
        assertEquals("latest", session().open(main).text)
        assertEquals("disk", main.readText())
    }

    @Test fun busyWriterStagesDraftAndRetryUsesOriginalVersion() {
        val docs = session()
        val opened = docs.open(main)
        val token = FileMutationEngine.tryAcquire("external")
        assertTrue(token.isNotEmpty())
        try {
            assertThrows(IOException::class.java) { docs.save(opened, "edited", 0) }
            assertEquals("edited", session().open(main).text)
            assertEquals("disk", main.readText())
        } finally { FileMutationEngine.release(token) }
        val saved = docs.save(opened, "edited", 6)
        assertEquals(version(main), saved.version)
    }

    @Test fun competingWriteAtEitherPublicationBoundaryKeepsBothVersions() {
        for (point in listOf("save-staged", "save-published")) {
            val file = root.resolve("$point.lua").apply { writeText("disk") }
            val docs = session()
            val opened = docs.open(file)
            FileMutationEngine.checkpoint = { if (it == point) file.writeText("competing") }
            assertThrows(EditorDocumentConflict::class.java) { docs.save(opened, "mine", 4) }
            assertEquals("competing", file.readText())
            val recovered = session().open(file)
            assertTrue(recovered.conflict)
            assertEquals("mine", recovered.text)
        }
    }

    private class InterruptedPublication : Error()

    @Test fun interruptionAfterPublicationReconcilesMatchingDraftAndReleasesCoordinator() {
        val docs = session()
        val opened = docs.open(main)
        FileMutationEngine.checkpoint = { if (it == "save-published") throw InterruptedPublication() }
        assertThrows(InterruptedPublication::class.java) { docs.save(opened, "published", 2) }
        FileMutationEngine.checkpoint = null
        val resolved = session().open(main)
        assertEquals("published", resolved.text)
        assertFalse(resolved.dirty)
        assertEquals(version(main), resolved.version)
        main.writeText("another")
        val next = docs.open(main)
        assertEquals("another", next.text)
        assertEquals("latest", docs.save(next, "latest", 3).text)
    }

    @Test fun createRejectsLateTargetAndExistingOrMissingParent() {
        val docs = session()
        val file = root.resolve("module.lua")
        FileMutationEngine.checkpoint = { if (it == "save-staged") file.writeText("theirs") }
        assertThrows(EditorDocumentConflict::class.java) { docs.create(file, "mine") }
        FileMutationEngine.checkpoint = null
        assertEquals("theirs", file.readText())
        assertThrows(EditorDocumentConflict::class.java) { docs.create(file) }
        assertThrows(IOException::class.java) { docs.create(root.resolve("absent/new.lua")) }
        assertFalse(root.resolve("absent").exists())
        val folder = root.resolve("modules").apply { mkdir() }
        val created = docs.create(folder.resolve("new.lua"))
        assertEquals("", created.file.readText())
        assertFalse(created.dirty)
    }

    @Test fun rootBindingRejectsTraversalSiblingOtherSessionAndRevokedDirectory() {
        val docs = session()
        val original = docs.open(main)
        val sibling = temp.newFolder("project-sibling").canonicalFile
        val duplicate = sibling.resolve("main.lua").apply { writeText("disk") }
        val other = EditorDocuments(state, sibling)
        docs.draft(original, "private", 1)
        assertFalse(other.open(duplicate).dirty)
        assertThrows(IllegalArgumentException::class.java) { other.save(original, "bad", 0) }
        assertThrows(IllegalArgumentException::class.java) { EditorDocuments(root.resolve("cache"), root) }
        assertThrows(IOException::class.java) { docs.open(duplicate) }
        assertThrows(IOException::class.java) { docs.open(root.resolve("../project/main.lua")) }
        assertThrows(IOException::class.java) { docs.create(sibling.resolve("x.lua")) }
        val moved = sibling.resolve("moved")
        Files.move(root.toPath(), moved.toPath())
        assertThrows(IOException::class.java) { docs.save(original, "bad", 0) }
        Files.move(moved.toPath(), root.toPath())
        assertThrows(IOException::class.java) { docs.save(original, "bad", 0) }
        assertEquals("disk", main.readText())
    }

    @Test fun invalidTextOversizeAndBinaryNeverPublish() {
        val docs = session()
        val opened = docs.open(main)
        val file = root.resolve("other.lua")
        for (text in listOf("\u001bLua", "\ufeff\u001bLua", "a\u0000b", "\ud800", "😀".repeat(400000))) {
            assertThrows(IllegalArgumentException::class.java) { docs.save(opened, text, 0) }
            assertThrows(IllegalArgumentException::class.java) { docs.create(file, text) }
        }
        assertFalse(file.exists())
        assertEquals("disk", main.readText())
        file.writeText("\u001bLua")
        assertThrows(IOException::class.java) { docs.open(file) }
        RandomAccessFile(file, "rw").use { it.setLength(FileMutationEngine.MAX_BYTES + 1L) }
        assertThrows(IOException::class.java) { docs.open(file) }
    }

    @Test fun corruptPrivateRecordDoesNotOverwriteOrRedirectEditor() {
        val docs = session()
        val opened = docs.open(main)
        docs.draft(opened, "now", 0)
        val record = state.walkTopDown().single { it.extension == "json" }
        record.writeText("{broken")
        record.parentFile.resolve("last").writeText("../other.lua")
        assertNull(session().resumeFile())
        assertThrows(IOException::class.java) { docs.save(opened, "more", 3) }
        assertThrows(IOException::class.java) { session().open(main) }
        assertEquals("{broken", record.readText())
        assertEquals("disk", main.readText())
    }

    @Test fun linksCannotEscapeEvenIfAddedAfterOpen() {
        val docs = session()
        val opened = docs.open(main)
        val outside = temp.newFile("outside.lua").apply { writeText("other") }
        assertTrue(main.delete())
        try {
            Files.createSymbolicLink(main.toPath(), outside.toPath())
        } catch (e: Exception) {
            assumeNoException("OS does not allow creating symlinks", e)
        }
        assertThrows(IOException::class.java) { docs.open(main) }
        assertThrows(IOException::class.java) { docs.save(opened, "bad", 0) }
        assertEquals("other", outside.readText())
    }
}
