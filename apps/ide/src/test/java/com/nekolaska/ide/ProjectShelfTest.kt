package com.nekolaska.ide

import com.nekolaska.io.AuthorizedProjectDirectory
import com.nekolaska.io.EditorDocuments
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CancellationException

class ProjectShelfTest {
    @get:Rule val temp = TemporaryFolder(System.getenv("NELUAJ_TEST_TEMP")?.let(::File))

    private val a = ProjectWorkspace.Row(File("alpha"), "工程", "org.demo", ProjectWorkspace.Kind.NELUA)
    private val b = a.copy(root = File("beta"), detail = "org.beta")
    private val c = a.copy(root = File("other"), title = "示例")

    @Test fun onlyCurrentProjectsAppearOnceRegardlessOfHistory() {
        val rows = listOf(a, b, c)
        val recent = listOf(b.copy(title = "过期"), b, a.copy(root = File("gone")))
        fun displayed(query: String, promote: Boolean) =
            ProjectShelf.items(rows, recent, query, promote).map { it.project }
        assertEquals(listOf(b, a, c), displayed(" ", true))
        assertEquals(b, ProjectShelf.items(rows, recent, "", true).single { it.resume }.project)
        assertFalse(ProjectShelf.items(rows, recent, "工程", true).any { it.resume })
        assertFalse(ProjectShelf.items(listOf(b.copy(error = "配置错误")), recent, "", true).any { it.resume })
        assertEquals(rows, displayed("", false))
        assertEquals(listOf(a, b), displayed("工程", true))
        assertEquals(listOf(a), displayed("  org.DEMO   Alp 工程 ", true))
        assertTrue(ProjectShelf.items(rows, recent, "过期", true).isEmpty())
        assertEquals(rows.size, ProjectShelf.items(rows, rows, "", true).size)
    }

    @Test fun sameAppAndPackageKeepDirectoryNamesAcrossSearchAndSort() {
        val copy = a.copy(root = File("beta"))
        val rows = listOf(a, copy, c)
        val recent = listOf(copy, copy, a)
        val items = ProjectShelf.items(rows, recent, "", true)
        assertEquals(listOf("beta", "alpha", "示例"), items.map { it.name })
        assertEquals("工程", items.single { it.resume }.alternate)
        assertEquals("org.demo", items.single { it.resume }.project.detail)
        assertEquals("beta", ProjectShelf.items(rows, recent, "beta org.demo", true).single().name)
        val sorted = ProjectShelf.items(rows, recent, "", false)
        assertEquals(listOf("alpha", "beta", "示例"), sorted.map { it.name })
        assertFalse(sorted.any { it.resume })
    }

    @Test fun resumeSkipsRowsRequiringRepairMigrationOrConfirmation() {
        val rows = listOf(a.copy(error = "配置错误"), b.copy(kind = ProjectWorkspace.Kind.BOTH),
            c.copy(kind = ProjectWorkspace.Kind.LEGACY), a.copy(root = File("valid")))
        val items = ProjectShelf.items(rows, rows, "", true)
        assertEquals(rows, items.map { it.project })
        assertSame(rows.last(), items.single { it.resume }.project)
        assertFalse(ProjectShelf.items(rows, rows.dropLast(1), "", true).any { it.resume })
    }

    @Test fun resumeHintFollowsSelectedTabAndDropsStaleLine() {
        val root = temp.newFolder("Notes").canonicalFile
        val state = temp.newFolder("state").canonicalFile
        val main = root.resolve("main.lua").apply { writeText("return 1") }
        val other = root.resolve("other.lua").apply { writeText("-- note\nreturn 2") }
        val deck = DocumentDeck(EditorDocuments(state, root))
        deck.open(main)
        deck.update(deck.open(other), other.readText(), 8, 8)
        val history = DeckHistory(state, root)
        history.save(deck)
        assertEquals("other.lua 第 2 行", ProjectShelf.resumeLocation(state, root))
        val restored = DocumentDeck(EditorDocuments(state, root))
            .resume(history.load(), null, main, root.resolve("nelua.json"))
        assertEquals(other, restored.file)
        assertEquals(8, restored.caret)
        other.writeText("return 3")
        assertNull(ProjectShelf.resumeLocation(state, root))
    }

    @Test fun copyUsesSavedContentAndNeverReplacesAnotherProject() {
        val parent = temp.newFolder("Projects").canonicalFile
        val directory = AuthorizedProjectDirectory(parent.path)
        val source = parent.resolve("Source").apply { mkdir() }
        source.resolve("nelua.json").writeText("""{"appName":"示例","packageName":"org.sample"}""")
        source.resolve("main.lua").writeText("return 42\r\n")
        source.resolve("assets").mkdir()
        source.resolve("assets/data.txt").writeText("中文")
        source.resolve("secret.p12").writeText("private")
        source.resolve(".cache").mkdir()
        source.resolve(".cache/generated.lua").writeText("return true")
        val copy = ProjectShelf.duplicate(directory, source, "副本") { false }
        assertEquals("return 42\r\n", copy.resolve("main.lua").readText())
        assertEquals("中文", copy.resolve("assets/data.txt").readText())
        assertFalse(copy.resolve("secret.p12").exists())
        assertFalse(copy.resolve(".cache").exists())
        copy.resolve("main.lua").writeText("changed")
        for (name in listOf("副本", "Source", "../Other")) {
            assertThrows(Exception::class.java) { ProjectShelf.duplicate(directory, source, name) { false } }
        }
        assertEquals("changed", copy.resolve("main.lua").readText())
        assertEquals("return 42\r\n", source.resolve("main.lua").readText())
        assertThrows(CancellationException::class.java) {
            ProjectShelf.duplicate(directory, source, "Cancelled") { true }
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProjectShelf.duplicate(directory, temp.newFolder("outside"), "Other") { false }
        }
        assertEquals(setOf("Source", "副本"), parent.list()!!.toSet())
    }
}
