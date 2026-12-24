package com.nekolaska.ide

import com.nekolaska.ide.EditorBar.Action
import com.nekolaska.ide.EditorActions.Scene
import org.junit.Assert.*
import org.junit.Test

class EditorActionsTest {
    @Test fun everyCommandIsReachableOncePerViewEvenWhenTheShortcutRowIsNarrow() {
        val flags = listOf(false, true)
        for (slots in 0..14) for (kind in listOf("lua", "layout", "config", "json", "java"))
            for (pinned in flags) for (bottomFind in flags) {
            val layout = kind == "layout"
            val lua = layout || kind == "lua"
            val json = kind == "config" || kind == "json"
            val policy = EditorActions(slots, lua, layout, pinned, json, config = kind == "config", bottomFind = bottomFind)
            val commands = policy.groups.values.flatten()
            val expected = Action.values().toMutableSet()
            if (!json) expected.remove(Action.JSON_TREE)
            if (!lua && !json) expected.remove(Action.FORMAT)
            if (!lua) expected.removeAll(listOf(Action.OUTLINE, Action.DEFINITION, Action.REFERENCES,
                Action.SYMBOL_HELP, Action.IMPORT, Action.RENAME_EXPORT, Action.REDIRECT, Action.COMMENT))
            if (!lua) expected.removeAll(listOf(Action.DEBUG, Action.DEBUG_PLAIN))
            if (!lua || !layout) expected.removeAll(listOf(Action.LAYOUT, Action.PREVIEW))
            assertEquals(expected, commands.toSet())
            assertEquals(expected.size, commands.size)
            assertEquals(4, policy.quick.size)
            assertEquals(4, policy.quick.map(policy::shortLabel).distinct().size)
            assertEquals(Action.FIND !in policy.toolbar, Action.FIND in policy.quick)
            for (count in 0..policy.quick.size) {
                val shortcuts = policy.quick.take(count)
                val menu = policy.toolbar + shortcuts + policy.menuGroups(shortcuts).values.flatten()
                assertEquals(menu.size, menu.distinct().size)
                assertEquals(expected, menu.toSet())
            }
            assertTrue(policy.visible.size <= slots)
            assertTrue(policy.groups.values.none { it.isEmpty() })
        }
    }

    @Test fun jsonEditorHasTreeAndFormatEvenWithNoToolbarSpace() {
        for (slots in 0..7) {
            val policy = EditorActions(slots, false, false, json = true)
            val commands = policy.quick + policy.toolbar + policy.menuGroups(policy.quick).values.flatten()
            assertEquals(1, commands.count { it == Action.JSON_TREE })
            assertEquals(1, commands.count { it == Action.FORMAT })
            assertFalse(Action.COMMENT in commands)
        }
    }

    @Test fun fourShortcutsFollowTheCurrentFileAndRefillFromAvailableCommands() {
        assertEquals(listOf(Action.SAVE, Action.PACK, Action.DEBUG, Action.FIND), EditorActions(0, true, false).quick)
        assertEquals(listOf(Action.SAVE, Action.LAYOUT, Action.PREVIEW, Action.FIND), EditorActions(0, true, true).quick)
        assertEquals(listOf(Action.SAVE, Action.CONFIG, Action.JSON_TREE, Action.FIND),
            EditorActions(0, false, false, json = true, config = true).quick)
        assertEquals(listOf(Action.SAVE, Action.JSON_TREE, Action.FORMAT, Action.FIND),
            EditorActions(0, false, false, json = true).quick)
        assertEquals(listOf(Action.SAVE, Action.PACK, Action.CHECK, Action.FIND), EditorActions(0, false, false).quick)
        assertEquals(listOf(Action.SAVE, Action.LAYOUT, Action.PREVIEW, Action.PACK),
            EditorActions(0, true, true, bottomFind = true).quick)
        assertEquals(listOf(Action.SAVE, Action.PACK, Action.DEBUG, Action.OUTPUT), EditorActions(3, true, false).quick)
        assertEquals(listOf(Action.SAVE, Action.CONFIG, Action.JSON_TREE, Action.PACK),
            EditorActions(2, false, false, json = true, config = true).quick)
        assertEquals(listOf(Action.SAVE, Action.DEBUG, Action.OUTPUT, Action.OUTLINE), EditorActions(7, true, false).quick)
        assertEquals(listOf(Action.SAVE, Action.HISTORY, Action.OUTPUT, Action.COPY), EditorActions(7, false, false).quick)
    }

    @Test fun searchRemainsOneTapAndScenesKeepTheirCommandsWhenKeyboardHidesShortcuts() {
        val phone = EditorActions(4, lua = true, layout = false)
        assertTrue(Action.FIND in phone.visible)
        assertEquals(Action.FIND, EditorActions(1, true, false, topUndo = true).visible.single())
        assertEquals(Action.SAVE, phone.quick.first())
        val keyboard = EditorActions(0, true, false, topUndo = true)
        val menu = keyboard.menuGroups(keyboard.quick)
        assertEquals(listOf(Action.REDO, Action.COMMENT, Action.FORMAT), menu[Scene.EDIT])
        assertEquals(listOf(Action.DEBUG_PLAIN, Action.CHECK, Action.ISSUES, Action.OUTPUT, Action.RESOURCES,
            Action.CONFIG, Action.DEPENDENCIES), menu[Scene.PROJECT])
        assertEquals(listOf(Action.SAVE, Action.SAVE_ALL), keyboard.groups.getValue(Scene.FILE).take(2))
        assertEquals(listOf(Action.SAVE_ALL, Action.HISTORY, Action.COPY, Action.RELOAD, Action.BACK), menu[Scene.FILE])
        assertEquals(listOf(Action.SYMBOL_HELP, Action.API, Action.PREFERENCES, Action.HELP), menu[Scene.SETTINGS])
        assertEquals(listOf(Action.OUTLINE, Action.DEFINITION, Action.REFERENCES, Action.RETURN,
            Action.IMPORT, Action.RENAME_EXPORT, Action.REDIRECT), keyboard.groups[Scene.CODE])
        assertEquals(phone.groups, keyboard.groups)
        assertTrue(Action.PACK in EditorActions(4, lua = true, layout = false, topUndo = true).visible)
        assertTrue(Action.PACK in EditorActions(8, lua = true, layout = false).visible)
    }

    @Test fun symbolsAndCommandsShareOneRowAndYieldToPanels() {
        assertFalse(EditorRoom(350, 480, true, true, tabCount = 1).tabs)
        val roomy = EditorRoom(592, 480, ime = false, symbols = true, wide = true)
        assertEquals(7, roomy.slots)
        assertTrue(roomy.undo)
        val typing = EditorRoom(350, 480, ime = true, symbols = true)
        assertEquals(0, typing.slots)
        assertTrue(typing.tabs && typing.keys)
        assertTrue(EditorRoom(350, 480, ime = true, symbols = false).attachment)
        assertEquals(3, EditorRoom(350, 480, ime = true, symbols = true, showSymbols = false).slots)
        assertFalse(EditorRoom(350, 480, ime = false, symbols = true, panel = true).attachment)
        assertFalse(EditorRoom(320, 480, ime = false, symbols = true).undo)
        val tiny = EditorRoom(500, 146, ime = true, symbols = true)
        assertFalse(tiny.keys || tiny.tabs)
        assertEquals(0, tiny.slots)
    }

    @Test fun measuredControlsLeaveFullTouchTargets() {
        val narrow = EditorRoom(312, 320, true, true, issueWidth = 68, locationWidth = 132, apiWidth = 64)
        assertTrue(narrow.api && narrow.showingSymbols && !narrow.find)
        assertEquals(84, narrow.location)
        val closed = EditorRoom(312, 480, false, true, issueWidth = 68, locationWidth = 132, apiWidth = 64)
        assertTrue(closed.api && closed.keys && closed.slots == 1)
        val landscape = EditorRoom(592, 200, true, true, apiWidth = 64, wide = true)
        assertTrue(landscape.showingSymbols && landscape.api && landscape.find)
        assertFalse(landscape.tabs)
        for (width in 144..840) {
            val plan = EditorRoom(width, 480, false, true, issueWidth = 85, locationWidth = 148, apiWidth = 72)
            val used = plan.issues + plan.location + (if (plan.keys) 48 else 0) + (if (plan.api) 72 else 0)
            assertTrue(used + plan.slots * 48 <= width)
            assertTrue(plan.location >= 48 && plan.issues >= 48)
        }
    }
}
