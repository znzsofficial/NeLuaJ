package com.nekolaska.editor

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class JavaImportHintsTest {
    @get:Rule val temp = TemporaryFolder()
    private val main by lazy { temp.newFile("main.lua").canonicalFile }
    private val engine = NativeCompletion(listOf("android.widget.TextView", "java.io.File",
        "java.sql.Date", "java.util.Date"))
    private val header = "--!nelua\r\n-- 中文😀\r\n"

    private fun query(marked: String, drafts: Map<File, String> = emptyMap()) =
        engine.query(temp.root.canonicalPath, main.path, marked.replace("|", ""), marked.indexOf('|'),
            overlays = drafts)

    private fun edited(marked: String, label: String): String {
        val result = requireNotNull(query(marked)) { marked }
        val row = result.rows.single { it.label == label }
        assertEquals("class", row.kind)
        assertTrue(result.validate())
        val text = marked.replace("|", "")
        val edit = result.replacementPlan(row, main.path, text, marked.indexOf('|'))!!
        return text.replaceRange(edit.start, edit.end, edit.text).replaceRange(edit.caret, edit.caret, "|")
    }

    @Test fun projectClassNamesUseSourcePathsAndInvalidateWhenRemoved() {
        val folder = temp.newFolder("java", "demo")
        val file = folder.resolve("Greeting.java").apply { writeText("package demo; public class Greeting {}") }
        assertEquals("import \"demo.Greeting\"|", edited("import Gree|", "demo.Greeting"))
        val result = requireNotNull(query("import 'demo.Gre|'"))
        assertTrue(result.validate())
        assertTrue(file.delete())
        assertFalse(result.validate())
        assertFalse(query("import Gree|")?.rows.orEmpty().any { it.label == "demo.Greeting" })
    }

    @Test fun unquotedPrefixesInsertACompleteImportWithoutChangingAliasesOrExistingQuotes() {
        val imports = header + "import 'java.io.File' as F;\r\nimport "
        for (prefix in listOf("Tex", "android.widget.Te", "android.widget.TextView")) {
            val tail = " as Label\r\nreturn Label"
            assertEquals(imports + "\"android.widget.TextView\"|" + tail,
                edited(imports + prefix + "|" + tail, "android.widget.TextView"))
        }
        assertEquals(listOf("java.sql.Date", "java.util.Date"), query(header + "import Da|")!!.rows.map { it.label })
        assertEquals(header + "import 'java.io.File|'", edited(header + "import 'Fi|'", "java.io.File"))
        assertEquals(header + "local F = java.bind('java.io.File'|)",
            edited(header + "local F = java.bind('Fi'|)", "java.io.File"))
    }

    @Test fun bareImportRequiresAnUnambiguousHeaderAndRevalidatesTheRuntimeDraft() {
        for (bad in listOf("-- import Tex|", "local s = [[import Tex|]]", "local x = 1\nimport Tex|",
            "obj.import Tex|", "import Tex|tView", "import Tex| .. suffix", "import Tex| 'legacy'"))
            assertFalse(bad, query(header + bad)?.rows.orEmpty().any { it.kind == "class" })
        val config = temp.newFile("nelua.json").canonicalFile
        config.writeText("""{"appName":"Test","packageName":"org.demo","runtime":"lite"}""")
        val draft = mapOf(config to config.readText().replace("lite", "material"))
        val source = header + "import MaterialBut|"
        assertNull(query(source))
        val result = query(source, draft)!!
        assertTrue(result.rows.any { it.label == "com.google.android.material.button.MaterialButton" })
        assertTrue(result.validate(draft))
        assertFalse(result.validate())
        assertFalse(result.validate(mapOf(config to "{")))
    }
}
