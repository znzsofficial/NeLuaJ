package com.nekolaska.ide

import org.junit.Assert.*
import org.junit.Test

class WorkbenchPanelTest {
    @Test fun replaceFormBorrowsSpaceWithoutChangingListHeight() {
        val panel = PanelSpace(58, 100)
        panel.drag(160, 400)
        assertEquals(222, panel.height(164, 400, fitForm = true))
        assertEquals(144, panel.height(164, 144, fitForm = true))
        assertEquals(160, panel.height(192, 400))
    }

    @Test fun editorCollapsesToZeroWithoutResettingExpandedHeight() {
        val panel = PanelSpace(58, 100)
        assertFalse(panel.visible)
        assertEquals(0, panel.height(152, 480))
        assertFalse(panel.expanded)
        panel.expand(true)
        assertTrue(panel.visible)
        assertEquals(210, panel.height(152, 480))
        panel.drag(336, 480)
        assertEquals(162, panel.height(152, 162))
        assertEquals(336, panel.height(152, 480))
        panel.expand(false)
        assertFalse(panel.visible)
        assertEquals(0, panel.height(152, 480))
        panel.expand(true)
        assertEquals(336, panel.height(52, 480))
    }

    @Test fun debuggerKeepsTabsEvenWhenDraggedClosed() {
        val panel = PanelSpace(58, 100, alwaysShowHeader = true)
        panel.expand(true)
        panel.drag(72, 480)
        assertFalse(panel.expanded)
        assertTrue(panel.visible)
        assertEquals(58, panel.height(152, 480))
    }

    @Test fun draggingCollapsesWithoutOverwritingTheLastOpenHeight() {
        val panel = PanelSpace(58, 100)
        panel.drag(450, 340)
        assertEquals(340, panel.height(120, 500))
        panel.drag(82, 340)
        assertFalse(panel.expanded)
        panel.expand(true)
        assertEquals(340, panel.height(120, 500))
        panel.drag(109, 340)
        assertTrue(panel.expanded)
        assertEquals(158, panel.height(120, 500))
    }

    @Test fun readingOlderLogsSurvivesEvictionAndErrorsWhileOnlyTheTailFollows() {
        fun row(label: String, error: Boolean = false) = ProblemRows.Row(label, "text", null, error)
        val anchor = ProblemRows.Anchor(row("#2  main.lua:1"), -7, 5L, false)
        val rows = listOf(row("#2  main.lua:1（位置已过期）"), row("#3", true), row("#4"))
        assertEquals(0 to -7, anchor.position(rows, 5L))
        assertEquals(2 to 0, anchor.copy(following = true).position(rows, 5L))
        assertEquals(0 to 0, anchor.position(rows.drop(1), 5L))
        assertNull(anchor.position(rows, 6L))
    }
}
