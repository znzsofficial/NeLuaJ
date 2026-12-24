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

    @Test fun keyboardHidesTheIdleHeaderWithoutResettingExpandedHeight() {
        val panel = PanelSpace(58, 100)
        assertTrue(panel.visible)
        assertFalse(panel.expanded)
        panel.compact = true
        assertFalse(panel.visible)
        panel.expand(true)
        assertTrue(panel.visible)
        assertEquals(210, panel.height(152, 480))
        panel.drag(336, 480)
        assertEquals(162, panel.height(152, 162))
        assertEquals(336, panel.height(152, 480))
        panel.expand(false)
        assertFalse(panel.visible)
        panel.compact = false
        assertEquals(58, panel.height(152, 480))
        panel.expand(true)
        assertEquals(336, panel.height(52, 480))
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

    @Test fun scrollAnchorSurvivesEvictionButNeverHidesANewError() {
        fun row(label: String, error: Boolean = false) = ProblemRows.Row(label, "text", null, error)
        val anchor = ProblemRows.Anchor("#2", 1, -7, null)
        assertEquals(1, anchor.indexIn(listOf(row("#1"), row("#2"))))
        assertEquals(0, anchor.indexIn(listOf(row("#2"), row("#3"))))
        assertNull(anchor.indexIn(listOf(row("#3"))))
        assertNull(anchor.indexIn(listOf(row("#2"), row("#3", true))))
    }
}
