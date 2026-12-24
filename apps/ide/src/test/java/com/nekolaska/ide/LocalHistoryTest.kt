package com.nekolaska.ide

import com.nekolaska.io.EditorDocumentConflict
import com.nekolaska.io.EditorDocuments
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalHistoryTest {
    @get:Rule val temp = TemporaryFolder(System.getenv("NELUAJ_TEST_TEMP")?.let(::File))
    private val state by lazy { temp.newFolder("state").canonicalFile }
    private val root by lazy { temp.newFolder("app").canonicalFile }
    private val identity = ProjectIdentity.fresh()
    private val versions get() = LocalHistory(state, root, identity)
    private val main get() = root.resolve("main.lua")

    @Test fun saveAllRecordsOriginalDiskTextOnlyForCommittedFiles() {
        val deck = DocumentDeck(EditorDocuments(state, root, identity.key), localHistory = versions)
        val other = root.resolve("other.lua").apply { writeText("other") }
        main.writeText("旧值😀\r\n")
        deck.update(deck.open(main), "new", 0, 0)
        val active = deck.update(deck.open(other), "next", 0, 0)
        other.writeText("external")
        assertThrows(EditorDocumentConflict::class.java) { deck.saveAll(active) }
        assertTrue(versions.list(other).isEmpty())
        val text = versions.load(main, versions.list(main).single())
        assertEquals("旧值😀\r\n", text)
        assertEquals("new", main.readText())
        assertEquals("external", other.readText())
    }

    @Test fun retentionDeletionAndIsolationSurviveReopen() {
        val other = root.resolve("lib/main.lua")
        repeat(10) { versions.record(main, "line $it") }
        val list = versions.list(main)
        assertEquals(LocalHistory.PER_FILE, list.size)
        assertEquals("line 9", versions.load(main, list.first()))
        assertEquals("line 4", versions.load(main, list.last()))
        assertTrue(LocalHistory(state, root, ProjectIdentity.fresh()).list(main).isEmpty())
        assertThrows(IllegalStateException::class.java) { versions.load(other, list.first()) }
        versions.record(other, "separate")
        versions.record(main, "newer")
        assertThrows(IllegalStateException::class.java) { versions.clear(main, list) }
        versions.clear(main, versions.list(main))
        assertTrue(versions.list(main).isEmpty())
        assertEquals("separate", versions.load(other, versions.list(other).single()))
        versions.forget(other)
        assertTrue(versions.list(other).isEmpty())
    }

    @Test fun globalLimitAndPrivacyChecks() {
        versions.record(root.resolve("secret.key"), "secret")
        versions.record(root.resolve("../escaped.lua"), "outside")
        versions.record(main, "-----BEGIN PRIVATE KEY-----")
        versions.record(main, "文".repeat(LocalHistory.MAX_BYTES / 2))
        assertTrue(versions.list(main).isEmpty())
        repeat(LocalHistory.PER_PROJECT + 2) { versions.record(root.resolve("f$it.lua"), "return $it") }
        assertTrue(versions.list(root.resolve("f1.lua")).isEmpty())
        val file = root.resolve("f2.lua")
        val entry = versions.list(file).single()
        val dir = state.resolve("local-history").resolve(identity.key)
        assertEquals(LocalHistory.PER_PROJECT, dir.list()!!.size)
        dir.resolve(entry.name).writeText("corrupt")
        assertThrows(IllegalStateException::class.java) { versions.load(file, entry) }
        versions.clearProject()
        assertFalse(dir.exists())
    }

    @Test fun diffShowsAddedDeletedAndLineEndingChangesWithoutSplittingEmoji() {
        assertEquals("与当前缓冲相同", HistoryDiff.preview("a", "a"))
        val diff = HistoryDiff.preview("a\nb\r\nc", "a\nb\nc")
        assertTrue(diff.contains("第 2 行"))
        assertTrue(diff.contains("− b␍↵\n+ b↵"))
        assertFalse(diff.contains("− c"))
        assertTrue(HistoryDiff.preview("a\nc", "a\nb\nc").endsWith("+ b↵\n"))
        assertTrue(HistoryDiff.preview("a\nb\nc", "a\nc").endsWith("− b↵\n"))
        val long = HistoryDiff.preview("x".repeat(159) + "😀", "line\n".repeat(10000))
        assertTrue(long.length < 1000 && long.contains("省略"))
        assertTrue(Charsets.UTF_8.newEncoder().canEncode(long))
    }
}
