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

class LuaLambdaScopeTest {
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
        // Check the test fixture against the app grammar without running the chunk.
        Globals().also { LuaC.install(it) }.load(code, "@lambda-scope.lua")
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

    @Test fun parametersHideImportsOnlyInsideTheLambda() {
        for (expression in listOf(
            "lambda Tasks -> Tasks.load()",
            "lambda _, Tasks => Tasks.load()",
            "lambda Tasks: Tasks:load()",
            "\\(Tasks) -> Tasks.load()"
        )) {
            assertReads(header + "Tasks.load()\nlocal preview = $expression\nTasks.load()", 0, 2)
        }
    }

    @Test fun lambdaColonAndMethodColonHaveDifferentRoles() {
        val code = header + "local visit = lambda row: Tasks:load(row)\nTasks.load()"
        assertReads(code, 0, 1)
        assertEquals(0, definition(code, code.indexOf("Tasks:load"))?.offset)
    }

    @Test fun nestedCallbackDoesNotLeakParametersIntoSiblingArguments() {
        assertReads(header + """
            consume((lambda Tasks -> Tasks.load()), Tasks.load())
            consume((lambda Tasks -> map((lambda row -> Tasks.load(row)))), Tasks.load())
        """.trimIndent(), 1, 3)
    }

    @Test fun multilineBodyShadowsUntilTheExpressionEnds() {
        assertReads(header + """
            local preview = lambda Tasks -> enabled and
                Tasks.load() or Tasks.load()
            Tasks.load()
        """.trimIndent(), 2)
    }

    @Test fun expressionListBelongsToTheLambdaUntilParenthesized() {
        for (separator in listOf("->", ":")) {
            assertReads(header + "pass(lambda Tasks $separator Tasks.load(), Tasks.load()) Tasks.load()", 2)
            assertReads(header + "pass((lambda Tasks $separator Tasks.load()), Tasks.load()) Tasks.load()", 1, 2)
        }
    }

    @Test fun onlyTheCallStatementBelongsToTheFatArrow() {
        val code = header + "local f=lambda Tasks => Tasks.load() or Tasks.load()\nTasks.load()"
        assertReads(code, 1, 2)
        assertReads(code.replace("=>", "->"), 2)
        assertReads(code.replace("=>", "=> return"), 2)
        assertReads(code.replace("=>", "=> Tasks.value ="), 2)
    }

    @Test fun innerFunctionsRestoreBothOuterScopes() {
        assertReads(header + "local f=lambda x -> lambda Tasks -> Tasks.load()\nTasks.load()", 1)
        assertReads(header + "local f=\\Tasks => do local run() Tasks.load() end end Tasks.load()", 1)
        assertReads(header + "local f=lambda (Tasks, ...) -> Tasks.load(...) Tasks.load()", 1)
        assertReads(header + "local f=lambda x -> function() return Tasks.load() end Tasks.load()", 0, 1)
    }

    @Test fun nestedReturnAndWriteAreNotModuleStatements() {
        val code = header + "Tasks.load()"
        val valid = "local f=lambda x => return x\n$body"
        compileOnly(valid)
        module.writeText(valid)
        assertEquals(valid.indexOf("load"), definition(code, code.indexOf("load"))?.offset)
        val dynamic = "local M={} local f=lambda x => M.load=function() end return M"
        compileOnly(dynamic)
        module.writeText(dynamic)
        assertNull(definition(code, code.indexOf("load")))
    }

    @Test fun malformedOrOverdeepLambdasNeverInventBindings() {
        for (expr in listOf("lambda Tasks, -> Tasks.load()", "lambda Tasks Tasks.load()",
            "lambda (Tasks -> Tasks.load()", "lambda if -> Tasks.load()", "lambda -> Tasks.load()",
            "lambda Tasks -> Tasks[k]=fake", "lambda x -> ".repeat(130) + "x")) {
            val code = header + "local f=$expr\nTasks.load()"
            assertNull(expr, definition(code, code.lastIndexOf("load")))
        }
    }

    @Test fun localInitializerCapturesOuterBindingBeforeTheNewLocalIsVisible() {
        assertReads(header + """
            do
                local Tasks = lambda key -> Tasks.load(key)
                Tasks.load()
            end
            Tasks.load()
        """.trimIndent(), 0, 2)
    }

    @Test fun shadowedRequireIsRestoredAfterTheLambda() {
        val code = "local preview = lambda require -> require 'app.tasks'\n" + header + "Tasks.load()"
        assertReads(code, 0)
        assertNull(definition(code, code.indexOf("app.tasks")))
        assertEquals(module.path, definition(code, code.lastIndexOf("app.tasks"))?.path)
    }

    @Test fun capturedTableWritesInvalidateReadsButParameterWritesDoNot() {
        val code = header + "Tasks.load()\nlocal update = lambda key => Tasks[key] = fake\nTasks.load()"
        compileOnly(code)
        assertNull(definition(code, code.indexOf("load")))
        assertNull(references(code, code.lastIndexOf("load")))
        assertEquals(0, LuaMembers.diagnose(root.path, main.path, code).get("checked").checkint())
        assertReads(code.replace("lambda key", "lambda Tasks, key"), 0, 1)
    }

    @Test fun completionAndDiagnosticsUseOnlyTheVisibleReceiver() {
        val code = header + "local preview = \\(Tasks) -> Tasks.lo()\nTasks.lo()"
        compileOnly(code)
        val inside = code.indexOf("lo()")
        val outside = code.lastIndexOf("lo()")
        assertTrue(LuaMembers.complete(root.path, main.path, code, inside + 2).isnil())
        val options = LuaMembers.complete(root.path, main.path, code, outside + 2)
        assertEquals("load", options.get(1).checkjstring())
        assertEquals(outside, options.get("start").checkint())
        val issues = LuaMembers.diagnose(root.path, main.path, code)
        assertEquals(1, issues.get("checked").checkint())
        assertEquals(1, issues.length())
        assertEquals(outside, issues.get(1).get("offset").checkint())
    }

    @Test fun exportSearchIncludesCapturedReadsInSavedCallbacks() {
        val code = header + "local read = \\() -> Tasks.load()\nlocal skip = lambda Tasks -> Tasks.load()"
        compileOnly(code)
        main.writeText(code)
        val result = LuaReferences.find(root, module, body, body.indexOf("load"))!!
        assertEquals(listOf(code.indexOf("load")), result.hits.map { it.offset })
        assertTrue(result.hits.all { it.file == main && it.version != null })
    }

    @Test fun directLambdaBindingsNavigateButConditionalValuesDoNot() {
        val direct = header + "local visit = lambda x -> Tasks.load(x)\nvisit(1)"
        compileOnly(direct)
        assertEquals(direct.indexOf("visit"), definition(direct, direct.lastIndexOf("visit"))?.offset)
        val uncertain = header + "local visit = lambda x => Tasks.load(x) or fallback\nvisit(1)"
        compileOnly(uncertain)
        assertNull(definition(uncertain, uncertain.lastIndexOf("visit")))
        val code = header + "Tasks.load()"
        for ((source, target) in listOf(
            "local read = \\() -> {} return {load=read}" to "read",
            "local read = lambda item: item local M={} M.load=read return M" to "read",
            "local M={} M.load=lambda x => print(x) return M" to "load"
        )) {
            compileOnly(source)
            module.writeText(source)
            assertEquals(source, source.indexOf(target), definition(code, code.indexOf("load"))?.offset)
            val partial = header + "Tasks.lo"
            assertEquals("load", LuaMembers.complete(root.path, main.path, partial, partial.length).get(1).checkjstring())
        }
        module.writeText("local M={} M.load=lambda x => print(x) or fallback return M")
        assertNull(definition(code, code.indexOf("load")))
    }

    @Test fun incompleteStatementCompletionDoesNotNeedRealParentheses() {
        for (suffix in listOf("Tasks.", "Tasks.lo", "Tasks:lo")) {
            val partial = header + "local visit = lambda x => $suffix"
            val hidden = partial.replace("lambda x", "lambda Tasks")
            assertEquals("load", LuaMembers.complete(root.path, main.path, partial, partial.length).get(1).checkjstring())
            assertTrue(LuaMembers.complete(root.path, main.path, hidden, hidden.length).isnil())
        }
    }

    @Test fun tableCallbackAssignmentsAreNotFieldKeys() {
        val code = header + "local callbacks = { update = lambda row => Tasks=other } Tasks.load()"
        compileOnly(code)
        assertNull(definition(code, code.indexOf("load")))
        assertNull(references(code, code.indexOf("load")))
        assertReads(code.replace("lambda row", "lambda Tasks"), 0)
    }
}
