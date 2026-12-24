package com.nekolaska.ide

import com.nekolaska.ide.EditorBar.Action
import com.nekolaska.ide.EditorActions.Scene
import org.junit.Assert.*
import org.junit.Test

class EditorActionsTest {
    @Test fun everyCommandIsReachableAndOnlyPackingHasBothShortcutAndMenuEntry() {
        val flags = listOf(false, true)
        for (slots in 0..14) for (lua in flags) for (layout in flags) for (pinned in flags) {
            val policy = EditorActions(slots, lua, layout, pinned)
            val menu = policy.quick + policy.groups.values.flatten() + Action.BACK
            assertEquals(menu.size, menu.toSet().size)
            assertEquals(policy.visible.filter { it == Action.PACK }, menu.filter { it in policy.visible })
            val commands = (policy.visible - Action.PACK) + menu + (if (pinned) listOf(Action.UNDO) else emptyList())
            val expected = Action.values().toMutableSet()
            expected.removeAll(listOf(Action.FILES, Action.SAVE, Action.RUN, Action.JSON_TREE))
            if (!lua) expected.removeAll(listOf(Action.FORMAT, Action.OUTLINE, Action.DEFINITION, Action.REFERENCES,
                Action.SYMBOL_HELP, Action.IMPORT, Action.RENAME_EXPORT, Action.REDIRECT, Action.COMMENT))
            if (!lua || layout) expected.remove(Action.DEBUG)
            if (!lua || !layout) expected.removeAll(listOf(Action.LAYOUT, Action.PREVIEW))
            assertEquals(expected, commands.toSet())
            assertEquals(expected.size, commands.size)
            assertTrue(policy.visible.size <= slots)
            assertTrue(policy.groups.values.none { it.isEmpty() })
        }
    }

    @Test fun jsonEditorHasTreeAndFormatEvenWithNoToolbarSpace() {
        for (slots in 0..7) {
            val policy = EditorActions(slots, false, false, json = true)
            val commands = policy.quick + policy.visible + policy.groups.values.flatten()
            assertEquals(1, commands.count { it == Action.JSON_TREE })
            assertEquals(1, commands.count { it == Action.FORMAT })
            assertFalse(Action.COMMENT in commands)
        }
    }

    @Test fun layoutToolsStayTogetherWithOrWithoutKeyboard() {
        for (slots in listOf(0, 7)) {
            val layout = EditorActions(slots, lua = true, layout = true)
            assertEquals(listOf(Action.PACK, Action.LAYOUT, Action.PREVIEW, Action.SYMBOL_HELP, Action.API), layout.quick)
            assertEquals(listOf(Action.PACK, Action.SYMBOL_HELP, Action.API), EditorActions(slots, true, false).quick)
            assertEquals(listOf(Action.PACK, Action.API), EditorActions(slots, false, true).quick)
        }
    }

    @Test fun searchRemainsOneTapAndScenesKeepTheirCommandsWhenKeyboardHidesShortcuts() {
        val phone = EditorActions(4, lua = true, layout = false)
        assertTrue(Action.FIND in phone.visible)
        assertEquals(Action.FIND, EditorActions(1, true, false, topUndo = true).visible.single())
        assertEquals(Action.PACK, phone.quick.first())
        val keyboard = EditorActions(0, true, false, topUndo = true)
        assertEquals(listOf(Action.REDO, Action.FIND, Action.COMMENT, Action.FORMAT), keyboard.groups[Scene.EDIT])
        assertEquals(listOf(Action.DEBUG, Action.CHECK, Action.ISSUES, Action.OUTPUT, Action.RESOURCES,
            Action.CONFIG, Action.DEPENDENCIES), keyboard.groups[Scene.PROJECT])
        assertEquals(listOf(Action.SAVE_ALL, Action.HISTORY, Action.COPY, Action.RELOAD), keyboard.groups[Scene.FILE])
        assertEquals(listOf(Action.PREFERENCES, Action.HELP), keyboard.groups[Scene.SETTINGS])
        assertEquals(listOf(Action.OUTLINE, Action.DEFINITION, Action.REFERENCES, Action.RETURN,
            Action.IMPORT, Action.RENAME_EXPORT, Action.REDIRECT), keyboard.groups[Scene.CODE])
        assertEquals(phone.groups[Scene.CODE], keyboard.groups[Scene.CODE])
        assertTrue(Action.PACK in EditorActions(4, lua = true, layout = false, topUndo = true).visible)
        assertTrue(Action.PACK in EditorActions(8, lua = true, layout = false).visible)
    }

    @Test fun symbolsAndCommandsShareOneRowAndYieldToPanels() {
        assertTrue(EditorRoom(350, 480, true, true).breadcrumb)
        assertFalse(EditorRoom(350, 390, true, true).breadcrumb)
        assertTrue(EditorRoom(350, 390, true, true).status)
        assertFalse(EditorRoom(350, 480, false, true, panel = true).status)
        assertFalse(EditorRoom(265, 480, false, true).status)
        val roomy = EditorRoom(350, 480, ime = false, symbols = true)
        assertEquals(6, roomy.slots)
        assertTrue(roomy.undo)
        val typing = EditorRoom(350, 480, ime = true, symbols = true)
        assertEquals(0, typing.slots)
        assertTrue(typing.tabs && typing.keys)
        assertFalse(EditorRoom(350, 480, ime = true, symbols = false).attachment)
        assertEquals(6, EditorRoom(350, 480, ime = true, symbols = true, showSymbols = false).slots)
        assertFalse(EditorRoom(350, 480, ime = false, symbols = true, panel = true).attachment)
        assertFalse(EditorRoom(320, 480, ime = false, symbols = true).undo)
        val tiny = EditorRoom(500, 146, ime = true, symbols = true)
        assertFalse(tiny.keys || tiny.tabs)
        assertEquals(0, tiny.slots)
    }
}
