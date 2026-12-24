package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Test

class CompatibilitySnapshotTest {
    @Test fun realAndRecoveredQueriesStaySeparateNearTheInputLimit() {
        val body = "-- 🌙\r\ntype Row = { name: String }\r\nlocal item: Row = get()\r\n" +
            "local x = item?.name ?? 'guest'\r\n--"
        val tail = "\r\nreturn item."
        val source = body + "a".repeat(131040 - (body + tail).toByteArray().size) + tail
        val doc = SourceSnapshot("main.lua", 1, source)
        val failed = doc.analysis
        assertTrue(failed.issues.isNotEmpty())
        val rows = NativeCompletion().query("", doc.path, source, source.length, snapshot = doc)!!.rows
        assertTrue(rows.any { it.label == "name" })
        assertSame(failed, doc.analysis)
        val complete = SourceSnapshot(doc.path, 2, source + "name").analysis
        assertTrue(complete.issues.toString(), complete.issues.isEmpty())
        assertEquals("Row", complete.semanticModel?.symbolAt(source.lastIndexOf("item"))?.displayType)
        assertNull(complete.expand().code)
    }
}
