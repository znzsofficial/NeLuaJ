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

class LuaQuestionStatementTest {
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
        Globals().also { LuaC.install(it) }.load(code, "@question-statement.lua")
    }

    private fun definition(code: String, at: Int) = LuaDefinitions.resolve(root, main, code, at)
    private fun references(code: String, at: Int) = LuaReferences.find(root, main, code, at)

    private fun assertReads(snippet: String, vararg visible: Int) {
        val code = header + snippet.trimIndent()
        compileOnly(code)
        val offsets = Regex("load").findAll(code).map { it.range.first }.toList()
        val expected = visible.map { offsets[it] }
        for (at in offsets) {
            if (at in expected) {
                val target = definition(code, at)
                assertEquals(code, module.path, target?.path)
                assertEquals(code, body.indexOf("load"), target?.offset)
            } else {
                assertNull(code, definition(code, at))
                assertNull(code, references(code, at))
            }
        }
        if (expected.isNotEmpty()) {
            val hits = references(code, expected.first())!!.hits
            assertEquals(code, expected, hits.map { it.offset })
            assertTrue(hits.all { it.file == main && it.version == null })
        }
        assertEquals("-- on disk", main.readText())
    }

    @Test fun conditionAndBothStatementsCanReadTheImport() {
        for (sep in listOf("`", " else ")) {
            assertReads("?Tasks.load() Tasks:load()${sep}Tasks.load() Tasks.load()", 0, 1, 2, 3)
        }
    }

    @Test fun firstLocalExpiresBeforeAlternativeOrNextStatement() {
        assertReads("?a local Tasks=Tasks.load()`Tasks.load() Tasks.load()", 0, 1, 2)
        assertReads("?a local Tasks=other Tasks.load()", 0)
    }

    @Test fun alternativeLocalMustNotFallBackToTheOuterImport() {
        // The compiler leaves this declaration in the enclosing block.
        assertReads("?a f() else local Tasks=other Tasks.load()")
    }

    @Test fun nestedBlocksRestoreTheImport() {
        assertReads("""
            ?a do local Tasks=other Tasks.load() end`Tasks.load()
            ?b if enabled then Tasks.load() else local Tasks=other Tasks.load() end`Tasks.load()
            Tasks.load()
        """, 1, 2, 4, 5)
    }

    @Test fun nearestStatementClaimsElseUnlessTerminated() {
        assertReads("""
            if a then local Tasks=other ?b f() else Tasks.load() end
            if a then local Tasks=other ?b f(); else Tasks.load() end
            if a then local Tasks=other ?b f()`Tasks.load() else Tasks.load() end
            Tasks.load()
        """, 1, 3, 4)
    }

    @Test fun nestedQuestionsOwnOneStatementPerBranch() {
        assertReads("?a ?b Tasks.load()`Tasks.load()`Tasks.load()", 0, 1, 2)
        assertReads("?a Tasks.load()`?b Tasks.load()`Tasks.load()", 0, 1, 2)
    }

    @Test fun returnConsumesItsSemicolonBeforeLookingForAnAlternative() {
        assertReads("""
            if a then local Tasks=other ?b return 1; else Tasks.load() else Tasks.load() end
            ?b return;`Tasks.load()
            Tasks.load()
        """, 1, 2, 3)
    }

    @Test fun implicitReturnsAlsoConsumeExactlyOneSemicolon() {
        for (value in listOf("lambda z -> z", "lambda z: z", "lambda z => return z",
            "if c 1 else 2", "?c 1`2", "c or lambda z -> z")) {
            assertReads("""
                if a then local Tasks={} ?b x=$value; else Tasks.load() end
                if a then local Tasks={} ?b local x=$value;; else Tasks.load() end
            """, 1)
        }
    }

    @Test fun groupingOrACallLeavesTheSemicolonOutsideTheValue() {
        for (value in listOf("lambda z => f()", "(lambda z -> z)", "(if c 1 else 2)", "f(if c 1 else 2)")) {
            assertReads("if a then local Tasks={} ?b x=$value; else Tasks.load() end", 0)
        }
    }

    @Test fun anAlternativeDeclarationCannotEscapeTheEnclosingFirstBranch() {
        assertReads("?a ?b local Tasks=X`local Tasks=Y`Tasks.load() Tasks.load()", 0, 1)
        assertReads("?a f() else do local Tasks=other Tasks.load() end Tasks.load()", 1)
    }

    @Test fun lambdaParametersCoverTheStatementButNotTheFollowingOperator() {
        assertReads("""
            local f = lambda Tasks => ?enabled Tasks.load()`Tasks:load() or Tasks.load()
            local selected = ?enabled Tasks.load()`Tasks.load()
            Tasks.load()
        """, 2, 3, 4, 5)
    }

    @Test fun assignmentsToOrdinaryVariablesCanReadTheImport() {
        assertReads("?a x=Tasks.load() else y=Tasks.load() Tasks.load()", 0, 1, 2)
    }

    @Test fun dynamicAndDirectWritesInvalidateEarlierReads() {
        assertReads("Tasks.load() ?a Tasks[key]=f`Tasks.load()")
        assertReads("Tasks.load() ?a f()`Tasks.load=g")
        assertReads("Tasks.load() ?a Tasks.load, other = f, g")
    }

    @Test fun alternativeLocalSeesImportOnlyInItsInitializer() {
        assertReads("?a f()`local Tasks=Tasks.load() Tasks.load()", 0)
    }

    @Test fun alternativeRequireDoesNotEstablishAnUnconditionalImport() {
        val code = "?a f()`local T=require 'app.tasks' T.load()"
        compileOnly(code)
        assertNull(definition(code, code.lastIndexOf("T.")))
        assertNull(definition(code, code.indexOf("load")))
        assertNull(references(code, code.indexOf("load")))
        val partial = code.replace("load()", "lo()")
        assertTrue(LuaMembers.complete(root.path, main.path, partial, partial.indexOf("lo()") + 2).isnil())
    }

    @Test fun localFunctionParametersAndDeclarationsStopBeforeTheAlternative() {
        for (prefix in listOf("local function", "local")) {
            assertReads("?a $prefix f(Tasks) Tasks.load() end`Tasks.load() Tasks.load()", 1, 2)
        }
    }

    @Test fun loopsOwnTheirEndAndRestoreTheImport() {
        assertReads("""
            ?a for Tasks=1,2 do Tasks.load() end`Tasks.load()
            ?b while Tasks.load() do local Tasks=other Tasks.load() end`Tasks.load()
            Tasks.load()
        """, 1, 2, 4, 5)
    }

    @Test fun callbackTableKeysCannotHideAssignmentsInEitherStatement() {
        for (stmt in listOf("?a Tasks=other`f()", "?a f()`Tasks=other")) {
            val captured = "local callbacks = { update = lambda row => $stmt } Tasks.load()"
            assertReads(captured)
            assertReads(captured.replace("lambda row", "lambda Tasks"), 0)
        }
    }

    @Test fun valueConditionalsInsideAssignmentsKeepTheirOwnSeparator() {
        assertReads("?a x=if b Tasks.load() else Tasks.load()`Tasks.load()", 0, 1, 2)
        assertReads("?a local x=?b Tasks.load()`Tasks.load()`Tasks.load()", 0, 1, 2)
    }

    @Test fun returnsInAnExportedFunctionDoNotHideTheModuleReturn() {
        val source = "local M={} ?a f()`g() function M.load() ?b return 1`return 2 end return M"
        compileOnly(source)
        module.writeText(source)
        val code = header + "Tasks.load()"
        assertEquals(source.indexOf("load"), definition(code, code.indexOf("load"))?.offset)
    }

    @Test fun completionAndDiagnosticsRespectBranchShadowing() {
        val code = header + "?a do local Tasks=other Tasks.lo() end`Tasks:lo() Tasks.load()"
        compileOnly(code)
        val hidden = code.indexOf("lo()")
        val visible = code.lastIndexOf("lo()")
        assertTrue(LuaMembers.complete(root.path, main.path, code, hidden + 2).isnil())
        val result = LuaMembers.complete(root.path, main.path, code, visible + 2)
        assertEquals("load", result.get(1).checkjstring())
        assertEquals(visible, result.get("start").checkint())
        val issues = LuaMembers.diagnose(root.path, main.path, code)
        assertEquals(2, issues.get("checked").checkint())
        assertEquals(1, issues.length())
        assertEquals(visible, issues.get(1).get("offset").checkint())
    }

    @Test fun exportSearchSeesOnlyVisibleReadsInASavedFile() {
        val code = header + "?a do local Tasks=other Tasks.load() end else Tasks.load()"
        compileOnly(code)
        main.writeText(code)
        val result = LuaReferences.find(root, module, body, body.indexOf("load"))!!
        assertEquals(listOf(code.lastIndexOf("load")), result.hits.map { it.offset })
        assertTrue(result.hits.all { it.file == main && it.version != null })
    }

    @Test fun malformedOrOverdeepStatementsDoNotPublishSpeculativeReads() {
        for (stmt in listOf(
            "?a", "?a `g()", "?a f()`", "?a f()`g()`h()", "?a f();`g()",
            "?a then f() else g() end", "?a ".repeat(130) + "f()"
        )) {
            val code = header + "Tasks.load()\n$stmt"
            assertNull(stmt, definition(code, code.indexOf("load")))
            assertNull(stmt, references(code, code.indexOf("load")))
        }
    }

    @Test fun conditionalWritesAndEarlyReturnsNeverProveAnExport() {
        val code = header + "Tasks.load()"
        for (branch in listOf(
            "?a M.load=f", "?a f()`M.load=f", "?a function M.load() end",
            "function M.load() end ?a return other", "function M.load() end ?a f()`return other"
        )) {
            val source = "local M={} local function f() end $branch return M"
            compileOnly(source)
            module.writeText(source)
            assertNull(source, definition(code, code.indexOf("load")))
            assertNull(source, references(code, code.indexOf("load")))
        }
    }
}
