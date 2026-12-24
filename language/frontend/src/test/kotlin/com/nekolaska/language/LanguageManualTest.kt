package com.nekolaska.language

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class LanguageManualTest {
    @Test fun previewLeavesStringLiteralsIntact() {
        val source = "return '--!nelua'"
        assertEquals(source, NeLuaSource.preview(source).code)
    }

    @Test fun previewEveryLuaExample() {
        val docs = listOf(File("../../docs"), File("docs")).first { it.resolve("manual/language.md").isFile }
        for (file in listOf("manual/language.md", "manual/layout-reference.md", "ai/NELUA.md")) {
            val source = docs.resolve(file).readText().replace("\r\n", "\n")
            val examples = Regex("(?ms)^```lua\\n(.*?)^```$").findAll(source).toList()
            assertTrue(file, examples.isNotEmpty())
            assertEquals(file, source.lines().count { it == "```lua" }, examples.size)
            for (match in examples) {
                val location = "$file:${NeLuaSource.line(source, match.range.first) + 1}"
                val code = match.groupValues[1]
                assertFalse(location, code.startsWith("--!nelua"))
                val result = NeLuaSource.preview(code)
                assertNotNull("$location ${result.error}", result.code)
            }
        }
    }
}
