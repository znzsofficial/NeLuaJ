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
import java.io.File

class LuaBranchScopeTest {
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
        Globals().also { LuaC.install(it) }.load(code, "@branch-scope.lua")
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

    @Test fun switchSelectorAndNextCaseValuesSeeTheOuterImport() {
        assertReads(header + """
            switch Tasks.load()
              case 1
                local Tasks = other
                Tasks.load()
              case 2, Tasks.load()
                local Tasks = Tasks.load()
                Tasks.load()
              default
                Tasks.load()
            end
            Tasks.load()
        """.trimIndent(), 0, 2, 3, 5, 6)
    }

    @Test fun whenInitializerDoesNotPublishItsLocalUntilEnd() {
        assertReads(header + """
            do
                local Tasks = when Tasks.load()
                  case 1
                    local Tasks = other
                    return Tasks.load()
                  case 2
                    return Tasks.load()
                  default
                    return Tasks.load()
                end
                Tasks.load()
            end
            Tasks.load()
        """.trimIndent(), 0, 2, 3, 5)
    }

    @Test fun nestedBranchesRestoreTheEnclosingCaseBeforeTheImport() {
        assertReads(header + """
            switch mode
              case 1
                local Tasks = other
                local value = when state
                  case true
                    local Tasks = inner
                    return Tasks.load()
                  default
                    return Tasks.load()
                end
                Tasks.load()
              case 2
                Tasks.load()
            end
            Tasks.load()
        """.trimIndent(), 3, 4)
    }

    @Test fun closureWritesAreAttributedToTheCapturedBinding() {
        val code = header + """
            Tasks.load()
            switch mode
              case 1
                local function update(key) Tasks[key] = replacement end
                register(update)
              default
                Tasks.load()
            end
            Tasks.load()
        """.trimIndent()
        compileOnly(code)
        assertNull(definition(code, code.indexOf("load")))
        assertNull(references(code, code.lastIndexOf("load")))
        assertEquals(0, LuaMembers.diagnose(root.path, main.path, code).get("checked").checkint())
        assertReads(code.replace("case 1", "case 1 local Tasks = {}"), 0, 1, 2)
    }

    @Test fun completionAndDiagnosticsRecoverInDefaultAndAfterEnd() {
        val code = header + """
            local choice = when mode
              case 1
                local Tasks = other
                return Tasks.lo()
              default
                return Tasks.lo()
            end
            Tasks.load()
        """.trimIndent()
        compileOnly(code)
        val first = code.indexOf("lo()")
        val last = code.lastIndexOf("lo()")
        assertTrue(LuaMembers.complete(root.path, main.path, code, first + 2).isnil())
        val options = LuaMembers.complete(root.path, main.path, code, last + 2)
        assertEquals("load", options.get(1).checkjstring())
        assertEquals(last, options.get("start").checkint())
        val issues = LuaMembers.diagnose(root.path, main.path, code)
        assertEquals(2, issues.get("checked").checkint())
        assertEquals(1, issues.length())
        assertEquals(last, issues.get(1).get("offset").checkint())
    }

    @Test fun exportSearchDistinguishesCaseLocalImportsInSavedFiles() {
        val other = root.resolve("other.lua").apply { writeText(body) }
        val code = header + """
            switch mode
              case 1
                local Tasks = require 'other'
                Tasks.load()
              default
                Tasks.load()
            end
            Tasks.load()
        """.trimIndent()
        compileOnly(code)
        main.writeText(code)
        val first = code.indexOf("load")
        assertEquals(other.path, definition(code, first)?.path)
        val result = LuaReferences.find(root, module, body, body.indexOf("load"))!!
        assertEquals(listOf(code.indexOf("load", first + 1), code.lastIndexOf("load")), result.hits.map { it.offset })
        assertTrue(result.hits.all { it.file == main && it.version != null })
    }

    @Test fun requireShadowingStopsAtTheNextBranch() {
        val code = """
            switch mode
              case 1
                local require = mock
                local Tasks = require 'app.tasks'
                Tasks.load()
              case 2
                local Tasks = require 'app.tasks'
                Tasks.load()
            end
        """.trimIndent()
        assertReads(code, 1)
        assertNull(definition(code, code.indexOf("app.tasks")))
        assertEquals(module.path, definition(code, code.lastIndexOf("app.tasks"))?.path)
    }

    @Test fun whenReturnsAreValuesButSwitchMayReturnFromTheModule() {
        val code = header + "Tasks.load()"
        val valid = "local selected = when mode case 1 return true default return false end\n$body"
        val ambiguous = "switch mode case 1 return {} end\n$body"
        compileOnly(code)
        compileOnly(valid)
        compileOnly(ambiguous)
        module.writeText(valid)
        assertEquals(valid.indexOf("load"), definition(code, code.indexOf("load"))?.offset)
        module.writeText(ambiguous)
        assertNull(definition(code, code.indexOf("load")))
        assertNull(references(code, code.indexOf("load")))
    }

    @Test fun unmatchedBranchesCannotSupplyAnOuterBinding() {
        for (branch in listOf(
            "switch mode case 1 do local Tasks = other end",
            "local result = when mode case 1 return true",
            "case 1 local Tasks = other end",
            "default Tasks.load()",
            "switch mode default f() case 1 g() end",
            "switch mode case 1 f() default g() default h() end",
            "switch mode case 1 if ok then case 2 g() end end",
            "switch mode case default f() end",
            "switch mode case 1, then f() end",
            "switch mode case 1: Tasks.load() end",
            "switch mode case true: local Tasks={} end",
            "switch mode case key: Tasks.load() end",
            "switch mode case 'abc':unknown() end",
            "switch mode default: Tasks.load() end",
            "switch mode x() case 1 g() end",
            "local r=when mode do case 1 return 2 end",
            "local r=switch mode case 1 return 2 end",
            "switch mode case 1 ".repeat(129) + "end ".repeat(129)
        )) {
            val code = header + "Tasks.load()\n$branch"
            assertNull(branch, definition(code, code.indexOf("load")))
            assertNull(branch, references(code, code.indexOf("load")))
        }
    }

    @Test fun optionalDoAndThenKeepNestedBlocksSeparate() {
        assertReads(header + """
            switch mode do
              case 1,2 then
                do local Tasks = {} Tasks.load() end
                Tasks.load()
              case 3
              default
                local Tasks = other
                Tasks.load()
            end
            Tasks.load()
        """.trimIndent(), 1, 3)
    }

    @Test fun saveActionInTheActualEditorStillResolvesItsLocalHelper() {
        val code = File("src/main/assets/activities/main/Actions.lua").readText()
        compileOnly(code)
        val start = code.indexOf("switch EditorUtil.save()")
        val declaration = code.indexOf("snack(msg)")
        assertTrue(start > declaration && declaration >= 0)
        for (key in listOf("save_same", "save_success", "save_fail")) {
            val at = code.indexOf("snack(res.string.$key)", start)
            assertTrue(key, at > start)
            assertEquals(key, declaration, definition(code, at)?.offset)
        }
    }

    @Test fun methodLabelsAndEmptyBranchesDoNotHideOuterValues() {
        assertReads(header + """
            switch mode do
                case 0
                case Tasks:load(), obj:kind "v" then Tasks.load()
            end
            local result=when mode default return Tasks.load() end
            Tasks.load()
        """.trimIndent(), 0, 1, 2, 3)
    }

    @Test fun switchInsideWhenReturnsFromTheExpressionOnly() {
        val source = "local x=when mode case 1 switch state case true return {} end end\n$body"
        compileOnly(source)
        module.writeText(source)
        val code = header + "Tasks.load()"
        assertEquals(source.indexOf("load"), definition(code, code.indexOf("load"))?.offset)
    }

    @Test fun caseListCommasAreReadsButAssignmentCommasRemainWrites() {
        assertReads(header + "switch mode case Tasks.load, Tasks.save then run() end Tasks.load()", 0, 1)
        val unsafe = header + "switch mode case 1 Tasks.load, x = fake, y end Tasks.load()"
        compileOnly(unsafe)
        assertNull(definition(unsafe, unsafe.lastIndexOf("load")))
        assertNull(references(unsafe, unsafe.lastIndexOf("load")))
    }

    @Test fun keywordsInMemberNamesStringsAndCommentsDoNotOpenScopes() {
        assertReads(header + """
            obj.switch() obj:when()
            switch obj.case()
              case "default" then obj:default() Tasks.load()
              -- case 2 local Tasks = other
              default Tasks.load()
            end
        """.trimIndent(), 0, 1)
    }

    @Test fun lambdasAndNestedSelectorsRestoreTheirOwnParameters() {
        assertReads(header + """
            local f = lambda Tasks -> when mode case 1 return Tasks.load() end
            local g = lambda Tasks => switch mode case 1 Tasks.load() end
            switch when mode case 1 return Tasks.load() end
              case 1 Tasks.load()
            end
            Tasks.load()
        """.trimIndent(), 2, 3, 4)
    }

    @Test fun conditionalExportsAndCapturedTableWritesAreNeverStatic() {
        val code = header + "Tasks.load()"
        for (part in listOf(
            "switch mode case 1 function M.load() end end",
            "local x=when mode case 1 M.load=function() end return 1 end",
            "function M.load() end switch mode default M[k]=fake end",
            "function M.load() end local a=when mode case 1 return M end"
        )) {
            val text = "local M={} $part return M"
            compileOnly(text)
            module.writeText(text)
            assertNull(part, definition(code, code.indexOf("load")))
        }
    }
}
