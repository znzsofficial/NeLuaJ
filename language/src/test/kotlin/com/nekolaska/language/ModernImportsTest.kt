package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class ModernImportsTest {
    private fun analyze(body: String) = NeLuaSource.analyze("--!nelua\n$body")

    @Test fun bindsAliasesAndShortNamesAtModuleEntry() {
        val source = "--!nelua\nimport 'java.util.Date' as JDate\nimport 'java.sql.Date'\n" +
            "local a: String? = nil\nreturn JDate, Date, a ?? require('fallback')"
        val result = NeLuaSource.analyze(source)
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        assertTrue(result.text.contains("local JDate = java.bind("))
        assertTrue(result.text.contains("local Date = java.bind("))
        assertEquals(source.length, result.editorText.length)
        assertEquals(source.indexOf("JDate"), result.editorText.indexOf("JDate"))
        assertEquals(source.indexOf("require"), result.originalOffset(result.text.indexOf("require")))
        val parsed = requireNotNull(result.parsed)
        val tokens = parsed.tokens
        assertEquals(tokens.indexOfFirst { it.text == "JDate" },
            parsed.facts.owners[tokens.indexOfLast { it.text == "JDate" }])
        assertEquals(tokens.indexOfFirst { it.literal == "java.sql.Date" },
            parsed.facts.owners[tokens.indexOfLast { it.text == "Date" }])
        assertEquals("fallback", ApplicationModules.imports(result.editorText)!!.single().module)
    }

    @Test fun rejectsInvalidClassesCollisionsAndShadowedBridge() {
        for (code in listOf(
            "import 'java.util.*'", "import 'java.123'", "import 'java.lang.String' as java",
            "import 'java.util.Date' import 'java.sql.Date'",
            "import 'java.util.Date' local Date = 1", "import 'java.util.Date' as require",
            "local java = {} import 'java.util.Date'", "do import 'java.util.Date' end",
            "import 'java.lang.String' as", "import Date 'java.util.Date'"
        )) assertTrue(code, analyze(code).issues.isNotEmpty())
        assertTrue(analyze("import 'example.Missing' as T return T").issues.isEmpty())
    }

    @Test fun multilineImportKeepsAllOriginalLinesAndNoExecutableLiteralSplice() {
        val code = "import -- note\n 'java.util.Map\$Entry' as Entry\nreturn Entry"
        val result = analyze(code)
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        assertEquals(4, result.text.lines().size)
        assertTrue(result.text.contains("java.bind("))
        assertTrue(result.text.contains("'java.util.Map\$Entry');"))
    }
}
