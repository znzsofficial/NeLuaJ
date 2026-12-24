package com.nekolaska.ide

import com.nekolaska.editor.NeLuaRun
import com.nekolaska.home.HomeProjectHistory
import com.nekolaska.io.EditorDocuments
import com.nekolaska.io.FileMutationEngine
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.util.UUID

class ProjectMovesTest {
    @get:Rule val temp = TemporaryFolder(System.getenv("NELUAJ_TEST_TEMP")?.let(::File))
    private val folder by lazy { temp.newFolder("Projects").canonicalFile }
    private val state by lazy { temp.newFolder("state").canonicalFile }
    private val recent get() = HomeProjectHistory(temp.root.resolve("history.json").path)
    private val repo get() = ProjectWorkspace(folder, recent, state = state)
    private val config = """{"appName":"日记","packageName":"org.example.diary"}"""
    private fun create(name: String): File = folder.resolve(name).apply {
        check(mkdir())
        resolve("nelua.json").writeText(config)
        resolve("main.lua").writeText("return 42\r\n")
        resolve("other.lua").writeText("return 7")
    }
    private fun source(index: ProjectWorkspace.Index, root: File) = requireNotNull(index.rows.single { it.root == root }.source)

    private fun archive(root: File): ProjectWorkspace.Index {
        val before = repo.scan()
        repo.moves.archive(before.directory, source(before, root), null)
        return repo.scan()
    }

    @Test fun deletionRequiresExactConfirmationAndLeavesReusedNameAndPrivateStateAlone() {
        val root = create("日记")
        root.resolve("assets/empty").mkdirs()
        root.resolve("assets/a.txt").writeText("hello")
        val docs = EditorDocuments(state, root)
        docs.open(root.resolve("main.lua"))
        recent.record(root.path, 77L)
        val index = archive(root)
        val item = index.archived.single()
        val other = create("日记")
        val plan = repo.moves.previewDeletion(index.directory, item)
        val versions = LocalHistory(state, item.source.root, plan.id)
        val archivedMain = item.source.root.resolve("main.lua")
        versions.record(archivedMain, "return 13")
        assertEquals(4, plan.versions.size)
        assertThrows(Exception::class.java) { repo.moves.deleteArchived(index.directory, plan, "日") }
        assertEquals(1, versions.list(archivedMain).size)
        assertTrue(item.source.root.resolve("assets/a.txt").isFile)
        repo.moves.deleteArchived(index.directory, plan, "日记")
        assertTrue(versions.list(archivedMain).isEmpty())
        assertFalse(item.source.root.exists())
        assertTrue(repo.scan().archived.isEmpty())
        assertTrue(state.isDirectory)
        assertEquals(config, other.resolve("nelua.json").readText())
        assertTrue(recent.list().records.isEmpty())
    }

    @Test fun staleOrRevokedDeletionDoesNotRemoveAnythingAndArchiveCanBeRestored() {
        val index = archive(create("sample"))
        val item = index.archived.single()
        val plan = repo.moves.previewDeletion(index.directory, item)
        item.source.root.resolve("other.lua").writeText("return 8")
        assertThrows(Exception::class.java) { repo.moves.deleteArchived(index.directory, plan, item.name) }
        val newer = repo.moves.previewDeletion(index.directory, item)
        index.directory.revoke()
        assertThrows(Exception::class.java) { repo.moves.deleteArchived(index.directory, newer, item.name) }
        val restored = repo.moves.rename(repo.scan().directory, item.source, item.name, null)
        assertEquals(3, restored.list()!!.size)
        assertEquals("return 8", restored.resolve("other.lua").readText())
    }

    @Test fun archivedNameAloneDoesNotAuthorizeDeletionAndActiveProjectIsRejected() {
        val root = create("sample")
        val fake = create(".nelua-archive-1700000000000-${UUID.randomUUID()}-copy")
        val index = repo.scan()
        val item = index.archived.single()
        assertThrows(Exception::class.java) { repo.moves.previewDeletion(index.directory, item) }
        repo.moves.enter(root).use {
            assertThrows(Exception::class.java) {
                repo.moves.previewDeletion(index.directory, item.copy(source = source(index, root)))
            }
        }
        assertTrue(fake.isDirectory)
    }

    @Test fun deletionRejectsKeysDraftsAndLinks() {
        val dirty = create("dirty")
        val docs = EditorDocuments(state, dirty)
        docs.draft(docs.open(dirty.resolve("other.lua")), "return 9", 0)
        archive(dirty)
        val key = create("secret")
        key.resolve("private.p12").writeText("protected")
        val index = archive(key)
        assertEquals(2, index.archived.size)
        for (item in index.archived) {
            assertThrows(Exception::class.java) { repo.moves.previewDeletion(index.directory, item) }
            assertTrue(item.source.root.isDirectory)
        }
        val external = temp.newFile("outside.txt")
        val linked = create("linked")
        try { Files.createSymbolicLink(linked.resolve("alias.txt").toPath(), external.toPath()) }
        catch (_: UnsupportedOperationException) { return }
        catch (_: java.io.IOException) { return }
        val after = archive(linked)
        assertThrows(Exception::class.java) {
            repo.moves.previewDeletion(after.directory, after.archived.single { it.name == "linked" })
        }
        assertTrue(external.exists())
    }

    @Test fun renameAdoptsExistingTabsDraftsRescuesAndRuntimeWithoutProjectMetadata() {
        val root = create("A")
        val original = EditorDocuments(state, root)
        val deck = DocumentDeck(original)
        val main = root.resolve("main.lua")
        deck.open(main)
        val dirty = deck.update(deck.open(root.resolve("other.lua")), "-- 😀草稿\r\nreturn 8", 3, 5)
        deck.checkpoint(dirty)
        DeckHistory(state, root).save(deck)
        DraftCopies(state, root).retain(dirty)
        assertNull(recent.record(root.path, 1234L))
        val scope = UUID.nameUUIDFromBytes(root.canonicalPath.toByteArray())
        val index = repo.scan()
        val moved = repo.moves.rename(index.directory, source(index, root), "日记 2", 1234L)
        assertFalse(root.exists())
        assertEquals(setOf("main.lua", "other.lua", "nelua.json"), moved.list()!!.toSet())
        assertEquals(config, moved.resolve("nelua.json").readText())
        assertEquals("return 7", moved.resolve("other.lua").readText())
        assertEquals(mapOf(moved to 1234L), repo.scan().openedAt)
        repo.moves.enter(moved).use { lease ->
            assertEquals(scope, lease.identity.runtime)
            val plan = NeLuaRun.prepareDirect(temp.root.path, moved.path, moved.resolve("main.lua").path,
                "return 42", storageScope = lease.identity.runtime)
            try {
                assertNull(plan.error)
                assertEquals(scope.toString(), plan.storageScope)
            } finally { plan.discard() }
            val docs = EditorDocuments(state, moved, lease.identity.key)
            val history = DeckHistory(state, moved, lease.identity)
            val restored = DocumentDeck(docs)
            val current = requireNotNull(restored.restore(history.load()))
            assertEquals(listOf("main.lua", "other.lua"), restored.entries.map { it.file.name })
            assertEquals(dirty.text, current.text)
            assertEquals(3, current.anchor)
            assertEquals(5, current.caret)
            val copies = DraftCopies(state, moved, lease.identity)
            val rescue = copies.inspect().readable.single()
            assertEquals(dirty.text, copies.export(rescue, docs, "rescued.lua").readText())
        }
        create("A")
        repo.moves.enter(root).use { lease ->
            assertNotEquals(scope, lease.identity.runtime)
            assertTrue(DeckHistory(state, root, lease.identity).load().isEmpty())
            assertFalse(EditorDocuments(state, root, lease.identity.key).open(root.resolve("other.lua")).dirty)
        }
    }

    @Test fun archiveIsReversibleAfterRestartEvenWhenTheOldNameIsReused() {
        val root = create("工程")
        root.resolve(".extra").writeText("include me")
        root.resolve("empty").mkdir()
        val identity = repo.moves.enter(root).use { it.identity }
        recent.record(root.path, 77L)
        val index = repo.scan()
        val archived = repo.moves.archive(index.directory, source(index, root), 77L)
        assertTrue(repo.scan().rows.isEmpty())
        assertTrue(repo.scan().recent.isEmpty())
        assertThrows(Exception::class.java) { repo.moves.enter(archived) }
        val other = create("工程")
        val next = repo.scan()
        val saved = next.archived.single()
        assertEquals("工程", saved.name)
        assertThrows(Exception::class.java) { repo.moves.rename(next.directory, saved.source, saved.name, null) }
        assertTrue(archived.isDirectory)
        val back = repo.moves.rename(next.directory, saved.source, "归来", null)
        assertTrue(back.resolve("empty").isDirectory)
        assertEquals("include me", back.resolve(".extra").readText())
        assertEquals(identity, repo.moves.enter(back).use { it.identity })
        assertNotEquals(identity, repo.moves.enter(other).use { it.identity })
        assertEquals(mapOf(back to 77L), repo.scan().openedAt)
        assertTrue(repo.scan().archived.isEmpty())
    }

    @Test fun movingIsBlockedUntilAllEditorsLeaveAndStaleConfirmationsCannotMoveReplacements() {
        val root = create("A")
        val data = repo.scan()
        val old = source(data, root)
        fun attempt(name: String = "B") = repo.moves.rename(data.directory, old, name, null)
        val a = repo.moves.enter(root)
        val b = repo.moves.enter(root)
        a.close()
        a.close()
        assertThrows(Exception::class.java) { attempt() }
        b.close()
        val busy = FileMutationEngine.tryAcquire("test")
        try { assertThrows(Exception::class.java) { attempt() } } finally { FileMutationEngine.release(busy) }
        for (bad in listOf("A", "a", "../escape", "C/test", ".hide", " ", "a".repeat(181))) {
            assertThrows(Exception::class.java) { attempt(bad) }
        }
        folder.resolve("B").mkdir()
        assertThrows(Exception::class.java) { attempt() }
        assertTrue(folder.resolve("B").list()!!.isEmpty())
        root.resolve("nelua.json").appendText(" ")
        assertThrows(Exception::class.java) { attempt("C") }
        Files.move(root.toPath(), folder.resolve("elsewhere").toPath())
        create("A")
        assertThrows(Exception::class.java) { attempt("C") }
        assertThrows(Exception::class.java) { repo.moves.enter(root, old.stamp) }
        assertFalse(folder.resolve("C").exists())
        assertTrue(root.isDirectory)
    }

    @Test fun ambiguousInterruptionDoesNotAdoptAnExternalReplacementOrBlockAnUnrelatedEditor() {
        val from = create("Original")
        val unaffected = create("Other")
        val old = repo.moves.enter(from).use { it.identity }
        val index = repo.scan()
        assertThrows(InterruptedException::class.java) {
            repo.moves.rename(index.directory, source(index, from), "After", null) {
                if (it == "moved") throw InterruptedException()
            }
        }
        val to = folder.resolve("After")
        val held = folder.resolve("Held")
        Files.move(to.toPath(), held.toPath())
        create(to.name).resolve("main.lua").writeText("external")
        val next = repo.scan()
        assertNotNull(next.moveIssue)
        assertTrue(next.rows.any { it.root == unaffected })
        assertNotEquals(old, repo.moves.enter(unaffected).use { it.identity })
        assertThrows(Exception::class.java) { repo.moves.enter(to) }
        assertThrows(Exception::class.java) { repo.moves.rename(next.directory, source(next, unaffected), "X", null) }
        assertEquals("external", to.resolve("main.lua").readText())
        Files.move(to.toPath(), folder.resolve("External").toPath())
        Files.move(held.toPath(), to.toPath())
        assertNull(repo.scan().moveIssue)
        assertEquals(old, repo.moves.enter(to).use { it.identity })
    }

    @Test fun interruptedRenameReplaysOnlyPrivateStateAndNeverMovesASecondDirectory() {
        for (point in listOf("prepared", "moved", "bound", "recorded")) {
            val root = create(point)
            val id = repo.moves.enter(root).use { it.identity }
            recent.record(root.path, 990L)
            val data = repo.scan()
            val target = folder.resolve("${point}2")
            assertThrows(InterruptedException::class.java) {
                repo.moves.rename(data.directory, source(data, root), target.name, 990L) {
                    if (it == point) throw InterruptedException()
                }
            }
            val expected = if (point == "prepared") root else target
            val other = if (point == "prepared") target else root
            create(other.name).resolve("main.lua").writeText("foreign")
            repeat(2) {
                val next = repo.scan()
                assertEquals(990L, next.openedAt[expected])
                assertFalse(next.openedAt.containsKey(other))
                assertEquals("foreign", other.resolve("main.lua").readText())
                assertEquals(id, repo.moves.enter(expected).use { it.identity })
                assertNotEquals(id, repo.moves.enter(other).use { it.identity })
            }
        }
    }
}
