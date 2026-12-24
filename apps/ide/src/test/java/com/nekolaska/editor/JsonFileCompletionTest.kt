package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Test

class JsonFileCompletionTest {
    private val engine = NativeCompletion()

    private fun rows(text: String) =
        engine.query("", "main.lua", text, text.length)?.rows.orEmpty()

    private fun inserted(text: String, label: String): String {
        val result = requireNotNull(engine.query("", "main.lua", text, text.length))
        val row = result.rows.single { it.label == label }
        val edit = requireNotNull(result.replacementPlan(row, "main.lua", text, text.length))
        return text.replaceRange(edit.start, edit.end, edit.text).replaceRange(edit.caret, edit.caret, "|")
    }

    @Test fun jsonMethodsAndNullHaveDifferentInsertionRules() {
        assertTrue(rows("return js").any { it.label == "json" })
        assertEquals("return json.decode(|)", inserted("return json.de", "decode(text)"))
        assertEquals("return json.array()|", inserted("return json.ar", "array()"))
        assertEquals("return json.null|", inserted("return json.nu", "null"))
        val signature = rows("return json.encode(").single()
        assertEquals("value", signature.active)
        assertTrue("nil" in signature.detail)
        assertFalse(signature.selectable)
    }

    @Test fun fileSaveUsesSharedRequestMetadataAndTracksTheSecondArgument() {
        assertEquals("return file.save(|)", inserted("return file.sa", "save(name, text)"))
        val signature = rows("return file.save('notes.txt', ").single()
        assertEquals(2, signature.index)
        assertEquals("text", signature.active)
    }

    @Test fun localReceiversCommentsAndLiteralsDoNotOfferGlobalMethods() {
        assertFalse(rows("local json={}\nreturn json.de").any { it.label == "decode(text)" })
        assertFalse(rows("local file={}\nreturn file.sa").any { it.label == "save(name, text)" })
        assertFalse(rows("-- json.en").any { it.label == "encode(value)" })
        assertFalse(rows("return 'json.de").any { it.label == "decode(text)" })
    }
}
