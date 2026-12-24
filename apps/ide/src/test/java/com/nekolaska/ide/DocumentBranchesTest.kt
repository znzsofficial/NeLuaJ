package com.nekolaska.ide

import com.nekolaska.io.EditorDocumentTree.Entry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class DocumentBranchesTest {
    private val root = File("project")
    private fun dir(path: String) = Entry(root.resolve(path), path, true)
    private fun file(path: String) = Entry(root.resolve(path), path, false)

    @Test fun moveReleasesSourceSlotBeforeRefreshingDestination() {
        val tree = DocumentBranches(root, 3)
        val from = root.resolve("lib")
        val to = root.resolve("ui")
        tree.show(root, listOf(dir("lib"), dir("ui")))
        tree.show(from, listOf(file("lib/entry.lua")))
        tree.show(to, emptyList())
        tree.removed(root.resolve("lib/entry.lua"))
        tree.removed(root.resolve("lib/entry.lua"))
        tree.show(to, listOf(file("ui/entry.lua")))
        assertEquals(listOf("lib", "ui", "ui/entry.lua"), tree.rows().map { it.entry.relative })
        assertTrue(tree.expanded(from))
        assertThrows(IllegalStateException::class.java) { tree.show(from, listOf(file("lib/extra.lua"))) }
    }

    @Test fun fileActionsUseExistingProjectPathRulesBeforeResolvingUserInput() {
        fun path(folder: String, name: String = "entry.lua") =
            DocumentFileMenu.destination("lib/entry.lua", folder, name)
        assertEquals("entry.lua", path(""))
        assertEquals("ui/卡片/entry.lua", path("ui/卡片"))
        assertEquals("lib/item.lua", path("lib", "item.lua"))
        assertEquals("NOTICE_copy.txt", DocumentFileMenu.copyName(File("NOTICE")))
        assertEquals("item.test_copy.lua", DocumentFileMenu.copyName(File("item.test.lua")))
        for (bad in listOf("lib", "/tmp", "..", "lib//ui", "a\\b", "a/../ui", "cache", "x/"))
            assertThrows(IllegalArgumentException::class.java) { path(bad) }
        for (bad in listOf("a/b.lua", ".draft.lua", "credentials.json", "entry.key", ""))
            assertThrows(IllegalArgumentException::class.java) { path("ui", bad) }
    }

    @Test fun orderedExpansionAndCollapseLeaveSiblingBranchesIntact() {
        val tree = DocumentBranches(root)
        val a = dir("a")
        val b = dir("b")
        val c = dir("a/c")
        tree.show(root, listOf(a, b, file("main.lua")))
        tree.show(b.file, listOf(file("b/main.lua")))
        tree.show(a.file, listOf(c))
        tree.show(c.file, listOf(file("a/c/test.lua")))
        tree.select(c.file)
        assertEquals(listOf(root, a.file, c.file), tree.pathTo(c.file))
        assertEquals(listOf(0, 1, 2, 0, 1, 0), tree.rows().map { it.depth })
        tree.collapse(a.file)
        assertEquals(root, tree.folder)
        assertEquals(listOf("a", "b", "b/main.lua", "main.lua"), tree.rows().map { it.entry.relative })
        assertTrue(tree.expanded(b.file))
        assertFalse(tree.visible(c.file))
        assertThrows(IllegalArgumentException::class.java) { tree.show(c.file, emptyList()) }
    }

    @Test fun refreshPrunesReplacedDirectoryAndReclaimsBudget() {
        val tree = DocumentBranches(root, 3)
        tree.show(root, listOf(dir("a"), dir("b")))
        tree.show(root.resolve("a"), listOf(file("a/n.lua")))
        tree.select(root.resolve("a"))
        assertThrows(IllegalStateException::class.java) {
            tree.show(root.resolve("b"), listOf(file("b/n.lua")))
        }
        assertFalse(tree.expanded(root.resolve("b")))
        tree.show(root, listOf(dir("b"), file("a")))
        assertEquals(root, tree.folder)
        tree.show(root.resolve("b"), listOf(file("b/n.lua")))
        assertEquals(listOf("b", "b/n.lua", "a"), tree.rows().map { it.entry.relative })
    }
}
