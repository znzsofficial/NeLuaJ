package com.nekolaska.ide

import org.junit.Assert.*
import org.junit.Test

class EditorBreakpointsTest {
    private val store = EditorBreakpoints()
    private val path = "lib/a.lua"
    private val source = "local x=1\r\nreturn x"
    private val files = mapOf(path to source)

    @Test fun editSuspendsMarksAndUndoRestoresOnlyTheOriginalVersion() {
        store.toggle(path, source, 2)
        assertTrue(store.lines(path, source.replace('1', '2')).isEmpty())
        assertTrue(store.lines("other/a.lua", source).isEmpty())
        assertEquals(setOf(2), store.lines(path, source))
        val changed = store.prepare(mapOf(path to "-- new\n$source"))
        assertEquals(setOf(path), changed.stale)
        assertTrue(changed.points.isEmpty())
        store.finish(changed.id, mapOf(path to setOf(3)))
        assertEquals(setOf(3), store.lines(path, "-- new\n$source"))
        assertTrue(store.lines(path, source).isEmpty())
    }

    @Test fun returningOnlyReplacesSnapshotFilesAndRejectsLateResults() {
        store.toggle(path, source, 1)
        store.toggle("other/a.lua", source, 2)
        val first = store.prepare(files)
        val second = store.prepare(files)
        assertEquals(255, second.capacity)
        assertEquals(mapOf(path to setOf(1)), second.points)
        store.finish(first.id, emptyMap())
        assertEquals(setOf(1), store.lines(path, source))
        store.finish(second.id, emptyMap())
        store.finish(second.id, first.points)
        assertFalse(store.contains(path))
        assertEquals(setOf(2), store.lines("other/a.lua", source))
    }

    @Test fun invalidResultsCannotPartiallyClearOrInjectMarks() {
        store.toggle(path, source, 1)
        for (bad in listOf(mapOf(path to setOf(3)), mapOf("fake.lua" to setOf(1)))) {
            store.finish(store.prepare(files).id, bad)
            assertEquals(setOf(1), store.lines(path, source))
        }
        store.forget("li")
        assertTrue(store.contains(path))
        store.forget("lib")
        assertFalse(store.contains(path))
    }

    @Test fun limitAppliesAcrossFilesAndRemovalAlwaysWorks() {
        val text = "x\n".repeat(256)
        store.finish(store.prepare(mapOf(path to text)).id, mapOf(path to (1..256).toSet()))
        assertFalse(store.toggle("b.lua", source, 1))
        assertTrue(store.toggle(path, text, 256))
        assertTrue(store.toggle("b.lua", source, 1))
    }
}
