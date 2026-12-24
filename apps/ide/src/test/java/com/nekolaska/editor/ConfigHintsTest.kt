package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ConfigHintsTest {
    private val path = File("root", "nelua.json").path
    private val engine = NativeCompletion()
    private fun query(input: String, file: String = path) =
        engine.query("root", file, input.replace("|", ""), input.indexOf('|'), true, 4)

    @Test fun onlyRootSlotsAndMissingKeys() {
        assertNull(query("""{"pages":{"ru|"}}"""))
        assertNull(query("""{"appName":"ru|"}"""))
        assertNull(query("""{"run|"}""", File("root/sub", "nelua.json").path))
        assertNull(query("""{"\u0072untime":"lite","run|"}"""))
        assertTrue(query("{|}")!!.rows.any { it.label == "permissions" })
    }

    @Test fun replacesOnlyKeyIfValueAlreadyExistsAndRejectsStaleEdits() {
        val input = """{"runt|im" : "material"}"""
        val source = input.replace("|", "")
        val result = query(input)!!
        val row = result.rows.single()
        assertNull(result.replacementPlan(row, path, source, input.indexOf('|'), 5))
        val edit = result.replacementPlan(row, path, source, input.indexOf('|'), 4)!!
        assertEquals("""{"runtime" : "material"}""", source.replaceRange(edit.start, edit.end, edit.text))
    }

    @Test fun insertsPairWithoutTouchingExistingText() {
        val input = """{"appName":"😸", "jvm|}"""
        val source = input.replace("|", "")
        val result = query(input)!!
        val edit = result.replacementPlan(result.rows.single(), path, source, input.indexOf('|'), 4)!!
        val updated = source.replaceRange(edit.start, edit.end, edit.text)
        assertEquals("""{"appName":"😸", "jvmModules": [|]}""", updated.replaceRange(edit.caret, edit.caret, "|"))
    }
}
