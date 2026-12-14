package com.nekolaska.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.luaj.Globals
import org.luaj.compiler.LuaC

class LuaConditionalScopeTest {
    @get:Rule val temp = TemporaryFolder()
    private val root get() = temp.root.canonicalFile
    private val main get() = root.resolve("main.lua")
    private val module get() = root.resolve("app/tasks.lua")
    private val header = "-- 未保存😀\r\nlocal Tasks = require 'app.tasks'\n"
    private val body = "local M = {} function M.load() return {} end return M"

    @Before fun prepare() {
        main.writeText("-- on disk")
        module.parentFile!!.mkdirs()
        module.writeText(body)
    }

    private fun compileOnly(code: String) {
        Globals().also { LuaC.install(it) }.load(code, "@conditional-scope.lua")
    }

    private fun definition(code: String, at: Int) = LuaDefinitions.resolve(root, main, code, at)
    private fun references(code: String, at: Int) = LuaReferences.find(root, main, code, at)

    private fun assertReads(code: String, vararg visible: Int) {
        compileOnly(code)
        val reads = Regex("load").findAll(code).map { it.range.first }.toList()
        val expected = visible.map { reads[it] }
        for (at in reads) {
            if (at in expected) {
                val target = definition(code, at)
                assertEquals(code, module.path, target?.path)
                assertEquals(code, body.indexOf("load"), target?.offset)
            } else {
                assertNull(code, definition(code, at))
                assertNull(code, references(code, at))
            }
        }
        val hits = references(code, expected.first())!!.hits
        assertEquals(code, expected, hits.map { it.offset })
        assertTrue(hits.all { it.file == main && it.version == null })
        assertEquals("-- on disk", main.readText())
    }

    @Test fun initializerSeesTheImportInTheConditionAndBothValues() {
        for (expr in listOf(
            "if Tasks.load() Tasks.load() else Tasks:load()",
            "?Tasks.load() Tasks.load()`Tasks:load()"
        )) {
            assertReads(header + "do local Tasks = $expr Tasks.load() end Tasks.load()", 0, 1, 2, 4)
        }
    }

    @Test fun comparisonsAndNestedAlternativesIncludeTheWholeInitializer() {
        assertReads(header + """
            do
                local Tasks = if mode == 1 Tasks:load()
                    else if fallback Tasks.load() else other or Tasks.load()
                Tasks.load()
            end
            Tasks.load()
        """.trimIndent(), 0, 1, 2, 4)
    }

    @Test fun bothSeparatorsKeepTheLastValueInsideTheLocalInitializer() {
        for (expr in listOf(
            "if a Tasks.load()`Tasks.load(), Tasks.load()",
            "?a Tasks.load() else Tasks.load(), Tasks.load()"
        )) {
            assertReads(header + "do local Tasks = $expr Tasks.load() end Tasks.load()", 0, 1, 2, 4)
        }
    }

    @Test fun ordinaryStatementWithoutThenStillOwnsItsEnd() {
        assertReads(header + "if a Tasks.load() else Tasks.load() end Tasks:load()", 0, 1, 2)
    }

    @Test fun nestedTrueValueAndTheEnclosingElseAreSeparate() {
        assertReads(header + """
            do
                local Tasks = if a if b Tasks.load() else Tasks.load() else Tasks.load()
                Tasks.load()
            end
            Tasks.load()
        """.trimIndent(), 0, 1, 2, 4)
    }

    @Test fun headersEndBeforeDoEvenWithImplicitValues() {
        assertReads(header + """
            while if ready Tasks.load() else false do
                do local Tasks = other Tasks.load() end
            end
            switch if a 1 else 2 do case 1 Tasks.load() end
            for Tasks in if ok Tasks.load() else rows do Tasks.load() end
            Tasks.load()
        """.trimIndent(), 0, 2, 3, 5)
    }

    @Test fun valueListCommasAreReadsButTheNextAssignmentStillInvalidatesThem() {
        val code = header + "local x = if a Tasks.load, Tasks.load else Tasks.load, Tasks.load"
        assertReads(code, 0, 1, 2, 3)
        val changed = "$code\nTasks.load, other = f, g"
        compileOnly(changed)
        assertNull(definition(changed, changed.indexOf("load")))
        assertNull(references(changed, changed.indexOf("load")))
    }

    @Test fun aConditionalInsideAStatementDoesNotClearOuterLocals() {
        assertReads(header + """
            if ready then
                local Tasks = other
                local selected = if a Tasks.load() else Tasks.load()
                Tasks.load()
            else
                Tasks.load()
            end
        """.trimIndent(), 3)
    }

    @Test fun aLambdaParameterStopsAtTheAlternativeSeparator() {
        assertReads(header + """
            local f = if enabled lambda Tasks -> Tasks.load() else lambda row -> Tasks.load(row)
            Tasks.load()
        """.trimIndent(), 1, 2)
    }

    @Test fun returningAConditionalKeepsBothAlternativesInTheLambda() {
        assertReads(header + """
            local hidden = lambda Tasks -> if enabled Tasks:load() else Tasks.load()
            local visible = lambda row: ?enabled Tasks:load(row)`Tasks.load()
            Tasks.load()
        """.trimIndent(), 2, 3, 4)
    }

    @Test fun capturedTableWritesInOneAlternativeInvalidateTheImport() {
        val code = header + "local f = if enabled lambda item => Tasks[key] = item else fallback\nTasks.load()"
        compileOnly(code)
        assertNull(definition(code, code.indexOf("load")))
        assertNull(references(code, code.indexOf("load")))
        assertReads(code.replace("lambda item", "lambda Tasks"), 0)
    }

    @Test fun aLocalFunctionRemainsVisibleUntilBothValuesEnd() {
        val code = """
            local function pick() return 1 end
            do
                local pick = if ok pick() else pick()
                pick()
            end
            pick()
        """.trimIndent()
        compileOnly(code)
        val ids = Regex("pick").findAll(code).map { it.range.first }.toList()
        for (index in listOf(2, 3, 5)) {
            assertEquals(ids.first(), definition(code, ids[index])?.offset)
        }
        assertNull(definition(code, ids[4]))
    }

    @Test fun statementElseStillEndsTheLocalScope() {
        assertReads(header + """
            if enabled then
                local Tasks = if ready Tasks.load() else Tasks.load()
                if more then Tasks.load() end
            elseif Tasks.load() then
                local Tasks = other
                Tasks.load()
            else
                Tasks.load()
            end
            Tasks.load()
        """.trimIndent(), 0, 1, 3, 5, 6)
    }

    @Test fun callArgumentsAndReturnValuesDoNotConsumeAnEnclosingEnd() {
        assertReads(header + """
            local function read()
                show(if a Tasks.load() else Tasks.load(), ?b Tasks:load()`Tasks.load())
                return if c Tasks.load() else Tasks.load()
            end
            Tasks.load()
        """.trimIndent(), 0, 1, 2, 3, 4, 5, 6)
    }

    @Test fun completionAndDiagnosticsRespectBothSidesOfTheDeclaration() {
        val code = header + """
            do
                local Tasks = if ready Tasks:lo() else Tasks.load()
                Tasks.lo()
            end
            Tasks.load()
        """.trimIndent()
        compileOnly(code)
        val first = code.indexOf("lo()")
        val last = code.lastIndexOf("lo()")
        val options = LuaMembers.complete(root.path, main.path, code, first + 2)
        assertEquals("load", options.get(1).checkjstring())
        assertEquals(first, options.get("start").checkint())
        assertTrue(LuaMembers.complete(root.path, main.path, code, last + 2).isnil())
        val issues = LuaMembers.diagnose(root.path, main.path, code)
        assertEquals(3, issues.get("checked").checkint())
        assertEquals(1, issues.length())
        assertEquals(first, issues.get(1).get("offset").checkint())
    }

    @Test fun selectedModulesAreNotProvenImports() {
        root.resolve("other.lua").writeText(body)
        val code = "local Tasks = if ready require 'app.tasks' else require 'other'\nTasks.load()"
        compileOnly(code)
        assertNull(definition(code, code.lastIndexOf("Tasks")))
        assertNull(definition(code, code.indexOf("load")))
        assertNull(references(code, code.indexOf("load")))
    }

    @Test fun lastAlternativeAllowsCompletionWhileTypingAtEndOfBuffer() {
        for (prefix in listOf("if ready Tasks.load() else ", "?ready Tasks.load()`")) {
            val code = header + "local value = ${prefix}Tasks."
            val items = LuaMembers.complete(root.path, main.path, code, code.length)
            assertEquals("load", items.get(1).checkjstring())
            assertEquals(code.length, items.get("start").checkint())
        }
    }

    @Test fun tableWritesRemainUnsafeEvenAfterACompleteExpression() {
        val code = header + "local x = if ready Tasks.load() else Tasks.load()\nTasks[key] = fake"
        compileOnly(code)
        assertNull(definition(code, code.indexOf("load")))
        assertNull(references(code, code.indexOf("load")))
    }

    @Test fun moduleExportsRemainStaticOnlyWhenUnconditional() {
        val code = header + "Tasks.load()"
        val valid = "local mode = if enabled 1 else 2\n$body"
        compileOnly(valid)
        module.writeText(valid)
        assertEquals(valid.indexOf("load"), definition(code, code.indexOf("load"))?.offset)
        val dynamic = "local M={} ?a M.load=f`M.load=g return M"
        compileOnly(dynamic)
        module.writeText(dynamic)
        assertNull(definition(code, code.indexOf("load")))
        assertNull(references(code, code.indexOf("load")))
    }

    @Test fun malformedOrUnsupportedConditionalsDoNotPublishBindings() {
        for (expr in listOf(
            "if a b", "if a b else", "if a else c", "if a b elseif d e else c",
            "if a then b else c end", "if a b else c end", "if a b else if c d",
            "?a b", "?a b`", "a ? b : c", "a ? b :: c",
            "if a b else ".repeat(130) + "c"
        )) {
            val code = header + "Tasks.load()\nlocal x = $expr"
            assertNull(expr, definition(code, code.indexOf("load")))
            assertNull(expr, references(code, code.indexOf("load")))
        }
    }
}
