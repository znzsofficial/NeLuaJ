package com.nekolaska.home

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HomeProjectDirectoryTest {
    @get:Rule val temp = TemporaryFolder()
    private val root get() = temp.root

    @Test fun displayOrderingAndHistoryReferToTheUnsortedScan() {
        val projects = temp.newFolder("Projects")
        val alpha = temp.newFolder("Projects", "Alpha")
        val bravo = temp.newFolder("Projects", "Bravo")
        val charlie = temp.newFolder("Projects", "Charlie")
        val external = temp.newFolder("external")
        val titles = mapOf("Alpha" to "zebra", "Bravo" to "Apple", "Charlie" to "APPLE")
        val store = HomeProjectHistory(root.resolve("home/recent-projects.json").path)
        assertNull(store.record(alpha.path, 10))
        assertNull(store.record(external.path, 20))
        assertNull(store.record(charlie.path, 30))
        val directory = HomeProjectDirectory.scan(projects.path)
        val sorted = directory.sortedEntries { titles[it.name] }
        assertEquals(listOf(bravo.path, charlie.path, alpha.path), sorted.map { it.path })
        val order = directory.displayOrder()
        repeat(directory.count) { order.setLabel(it, titles.getValue(directory.entryAt(it).name)) }
        assertEquals(sorted, order.indices().map { directory.entryAt(it) })
        val recent = directory.recentEntries(store.list())
        assertEquals(listOf(charlie.path, external.path, alpha.path), recent.map { it.path })
        assertSame(sorted[1], recent[0])
        assertSame(sorted[2], recent[2])
    }

    @Test fun missingNonDirectoryAndEmptyAreDistinct() {
        val file = temp.newFile("notes.txt")
        assertEquals("error", HomeProjectDirectory.scan(root.resolve("missing").path).status)
        assertEquals("root_not_directory", HomeProjectDirectory.scan(file.path).status)
        assertEquals("empty", HomeProjectDirectory.scan(root.path).status)
        assertNull(HomeProjectDirectory.chooseDirectory(file.path))
        assertNull(HomeProjectDirectory.chooseDirectory("relative"))
        assertNull(HomeProjectDirectory.chooseDirectory(root.path + "\nx"))
        assertNull(HomeProjectDirectory.chooseDirectory(root.path + "\u0000x"))
        assertEquals(root.canonicalPath, HomeProjectDirectory.chooseDirectory("  ${root.path}/.  "))
    }

    @Test fun recentUsesScanSnapshotForChildrenAndChecksExternalDirectories() {
        val projects = temp.newFolder("Projects")
        val stage = ".neluaj-stage-01234567-89ab-4cde-8fab-0123456789aB"
        val hidden = temp.newFolder("Projects", stage)
        val external = temp.newFolder(stage)
        val empty = HomeProjectDirectory.scan(projects.path)
        assertEquals("empty", empty.status)
        assertNull(empty.recentSelection().include(hidden.path))
        val ordinary = temp.newFolder("Projects", "$stage-demo")
        val scan = HomeProjectDirectory.scan(projects.path)
        assertEquals(1, scan.count)
        val selection = scan.recentSelection()
        assertNull(selection.include(temp.newFolder("Projects", "later").path))
        assertNull(selection.include(temp.newFile("file").path))
        assertNull(selection.include(root.resolve("missing").path))
        assertNull(selection.include("relative"))
        val match = requireNotNull(selection.include(ordinary.path))
        assertEquals(ordinary.path, scan.entryAt(requireNotNull(match.index)).path)
        assertNull(selection.include(ordinary.path))
        val outside = requireNotNull(selection.include(external.path))
        assertNull(outside.index)
        assertEquals(stage, outside.name)
        repeat(3) {
            assertFalse(selection.full)
            assertNotNull(selection.include(temp.newFolder("other$it").path))
        }
        assertTrue(selection.full)
        assertNull(selection.include(temp.newFolder("sixth").path))
        assertNotNull(scan.recentSelection().include(ordinary.path))
    }

    @Test fun modernMarkerOverridesLegacyEvenWhenInvalid() {
        val folder = temp.newFolder("项目😀")
        val init = folder.resolve("init.lua").apply { writeText("return 1") }
        val icon = folder.resolve("icon.png").apply { writeText("icon") }
        fun row() = HomeProjectDirectory.scan(root.path).let {
            assertEquals("ready", it.status)
            assertEquals(1, it.count)
            it.entryAt(0)
        }
        val old = row()
        assertEquals(folder.name, old.name)
        assertEquals(folder.path, old.path)
        assertEquals(icon.path, old.legacyIcon)
        assertFalse(old.modern)
        assertNotNull(old.legacyStamp)
        val modified = init.lastModified()
        init.writeText("error('never run')")
        assertTrue(init.setLastModified(modified))
        assertNotEquals(old.legacyStamp, row().legacyStamp)
        folder.resolve("nelua.json").writeText("{")
        val current = row()
        assertTrue(current.modern)
        assertNull(current.legacyIcon)
        assertNull(current.legacyStamp)
    }
}
