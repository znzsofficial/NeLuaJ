package com.nekolaska.ide

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class TabOverviewTest {
    private val root = File("sample")
    private val tabs = listOf(
        DocumentDeck.Tab(root.resolve("main.lua"), "./main.lua", false, false),
        DocumentDeck.Tab(root.resolve("lib/page/main.lua"), "page/main.lua", true, true),
        DocumentDeck.Tab(root.resolve("src/page/main.lua"), "page/main.lua", true, false, conflict = true)
    )

    @Test fun overviewShowsFoldersAndUnsavedConflictsWithoutShufflingTabOrder() {
        val rows = TabOverview(root, tabs, 1L).rows
        assertEquals(tabs, rows.map { it.tab })
        assertEquals(listOf("main.lua", "lib/page/main.lua", "src/page/main.lua"), rows.map { it.path })
        assertEquals("工程根目录", rows[0].folder)
        assertEquals("", rows[0].status)
        assertEquals("lib/page", rows[1].folder)
        assertEquals("当前，未保存", rows[1].status)
        assertEquals("src/page", rows[2].folder)
        assertEquals("磁盘内容已变化，未保存", rows[2].status)
    }

    @Test fun staleRowsCannotActOnReopenedFilesOrChangedDrafts() {
        val current = tabs.toMutableList()
        val overview = TabOverview(root, current, 1L)
        assertTrue(overview.current(tabs, 1L))
        assertFalse(overview.current(tabs, 2L))
        assertFalse(overview.current(tabs.reversed(), 1L))
        current[0] = current[0].copy(dirty = true)
        assertFalse(overview.current(current, 1L))
        current.removeAt(1)
        assertFalse(overview.current(current, 1L))
    }

    @Test fun switcherOnlyTakesSpaceWhenTabsCannotFit() {
        assertFalse(TabOverview.overflows(1, 90, 112))
        assertFalse(TabOverview.overflows(3, 336, 112))
        assertTrue(TabOverview.overflows(3, 335, 112))
        assertTrue(TabOverview.overflows(3, 336, 152))
        assertFalse(TabOverview.overflows(2, 335, 112))
        assertTrue(TabOverview.overflows(DocumentDeck.LIMIT, 480, 112))
    }
}
