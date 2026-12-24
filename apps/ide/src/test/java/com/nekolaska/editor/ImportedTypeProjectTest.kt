package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImportedTypeProjectTest {
    @get:Rule val temp = TemporaryFolder()

    private val caller = """
        --!nelua
        import type "cards.Row" as Item
        local card: Item = {title=42}
        return card.title
    """.trimIndent()

    @Test fun absentTypeModuleDoesNotBecomeARuntimeDependency() {
        val main = temp.newFile("main.lua")
        val cache = ProjectAnalysis()
        for (direct in listOf(true, false)) {
            val facts = cache.read(temp.root, "main.lua", caller, advice = true, direct = direct)
            assertEquals(LuaLocalLowering.Status.OK, facts.checked.status)
            assertTrue(facts.issues.toString(), facts.issues.isEmpty())
            assertTrue(facts.imports?.isEmpty() == true)
            val run = NeLuaProject.snapshot(temp.root, main, caller, includeAdvice = false, direct = direct)
            assertNull(run.report, run.sourceIssue)
            assertEquals(run.report, setOf("main.lua"), run.sources.keys)
            assertFalse(run.report, "cards.Row" in run.report)
        }
    }

    @Test fun unchangedCallerRelinksAgainstCorrectedRenamedAndPrivateDrafts() {
        val main = temp.newFile("main.lua")
        val cards = temp.newFile("cards.lua")
        val original = "--!nelua\nexport type Row = { title: String }\nreturn {}"
        val fixed = original.replace("String", "Int")
        cards.writeText(original)
        fun snapshot(draft: String? = null, advice: Boolean = true, source: String = caller): NeLuaProject.Snapshot {
            val result = NeLuaProject.snapshot(temp.root, main, source, includeAdvice = advice, direct = true,
                overlays = if (draft == null) emptyMap() else mapOf(cards to draft))
            assertNull(result.report, result.sourceIssue)
            assertEquals(result.report, source, result.sources["main.lua"])
            assertEquals(result.report, draft ?: original, result.sources["cards.lua"])
            if (draft != null) assertFalse(cards in result.versions)
            return result
        }
        fun mismatch(report: String) = report.lineSequence().any {
            "main.lua:3" in it && it.contains("string", ignoreCase = true) &&
                ("Int" in it || "integer" in it)
        }

        val initial = snapshot().report
        assertTrue(initial, mismatch(initial))
        assertFalse(mismatch(snapshot(advice = false).report))
        val corrected = snapshot(fixed).report
        assertFalse(corrected, "main.lua:3" in corrected || "cards.Row" in corrected)
        for (draft in listOf(original.replace("Row", "Entry"), original.replace("export type", "type"))) {
            val missing = snapshot(draft).report
            assertTrue(missing, missing.lineSequence().any { "main.lua:2" in it && "Row" in it })
            assertFalse(missing, mismatch(missing))
            assertEquals(corrected, snapshot(fixed).report)
            assertEquals(initial, snapshot().report)
        }
        val defaultName = caller.replace(" as Item", "").replace(": Item", ": Row")
        val implicit = snapshot(source = defaultName).report
        assertTrue(implicit, mismatch(implicit))
        assertEquals(original, cards.readText())
    }
}
