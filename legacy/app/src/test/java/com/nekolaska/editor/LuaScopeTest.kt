package com.nekolaska.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LuaScopeTest {
    @get:Rule val temp = TemporaryFolder()
    private val root get() = temp.root.canonicalFile
    private val main get() = root.resolve("main.lua")
    private val module get() = root.resolve("app/tasks.lua")
    private val body = "-- 模块😀\r\nlocal M = {}\nfunction M.load() return {} end\nreturn M"
    private val header = "-- 未保存😀\r\nlocal Tasks = require 'app.tasks'\n"

    @Before fun prepare() {
        main.writeText("-- different on disk")
        module.parentFile!!.mkdirs()
        module.writeText(body)
    }

    private fun definition(code: String, at: Int) = LuaDefinitions.resolve(root, main, code, at)
    private fun references(code: String, at: Int) = LuaReferences.find(root, main, code, at)
    private fun diagnose(code: String) = LuaMembers.diagnose(root.path, main.path, code)

    private fun assertImported(code: String, at: Int) {
        val target = definition(code, at)
        assertEquals(code, module.path, target?.path)
        assertEquals(code, body.indexOf("load"), target?.offset)
    }

    @Test fun nestedParameterAndLocalWritesStayWithTheShadowedObject() {
        val code = header + """
            Tasks.load()
            local function render(Tasks)
                local function update()
                    Tasks[key] = replacement
                    Tasks.load()
                end
                update()
            end
            do
                local Tasks = {}
                Tasks.load = replacement
                Tasks.load()
            end
            Tasks.load()
        """.trimIndent()
        val first = code.indexOf("load")
        val last = code.lastIndexOf("load")
        assertImported(code, first)
        assertImported(code, last)
        assertNull(definition(code, code.indexOf("load", first + 1)))
        assertNull(references(code, code.lastIndexOf("load", last - 1)))
        val hits = references(code, last)!!.hits
        assertEquals(listOf(first, last), hits.map { it.offset })
        assertTrue(hits.all { it.file == main && it.version == null })
        assertEquals("-- different on disk", main.readText())
    }

    @Test fun eachConditionalBranchHasItsOwnLocals() {
        val code = header + """
            if first then
                local Tasks = other
                Tasks.load()
            elseif second then
                Tasks.load()
                local Tasks = other
                Tasks.unrelated()
            else
                Tasks.missing()
            end
            Tasks.load()
        """.trimIndent()
        val hidden = code.indexOf("load")
        val visible = code.indexOf("load", hidden + 1)
        assertNull(definition(code, hidden))
        assertImported(code, visible)
        assertEquals(listOf(visible, code.lastIndexOf("load")), references(code, visible)!!.hits.map { it.offset })
        val issues = diagnose(code)
        assertEquals(3, issues.get("checked").checkint())
        assertEquals(1, issues.length())
        assertEquals(code.indexOf("missing"), issues.get(1).get("offset").checkint())
    }

    @Test fun loopBindingsApplyOnlyInsideTheirBodies() {
        val code = header + """
            for _, Tasks in ipairs(Tasks.load()) do
                Tasks.load()
            end
            for Tasks = 1, 3 do
                print(Tasks)
            end
            Tasks.load()
        """.trimIndent()
        val first = code.indexOf("load")
        val last = code.lastIndexOf("load")
        assertImported(code, first)
        assertNull(definition(code, code.indexOf("load", first + 1)))
        assertImported(code, last)
        main.writeText(code)
        val result = LuaReferences.find(root, module, body, body.indexOf("load"))!!
        assertEquals(listOf(first, last), result.hits.map { it.offset })
        assertTrue(result.hits.all { it.file == main && it.version != null })
    }

    @Test fun localInitializerSeesOuterBindingAndSubsequentCallsSeeLocal() {
        val code = header + """
            do
                local Tasks = Tasks.load()
                Tasks.load()
            end
            Tasks.load()
        """.trimIndent()
        val initializer = code.indexOf("load")
        val inside = code.indexOf("load", initializer + 1)
        val outside = code.lastIndexOf("load")
        assertImported(code, initializer)
        assertNull(definition(code, inside))
        assertNull(references(code, inside))
        assertImported(code, outside)
        assertEquals(listOf(initializer, outside), references(code, outside)!!.hits.map { it.offset })
    }

    @Test fun repeatBodyLocalsRemainVisibleThroughUntilCondition() {
        val code = header + """
            repeat
                local Tasks = nextBatch()
                Tasks.load()
            until Tasks.ready() or Tasks.load()
            Tasks.load()
        """.trimIndent()
        val outside = code.lastIndexOf("load")
        assertNull(definition(code, code.indexOf("load")))
        assertNull(definition(code, code.indexOf("load", code.indexOf("until"))))
        assertImported(code, outside)
        assertEquals(listOf(outside), references(code, outside)!!.hits.map { it.offset })
        val issues = diagnose(code)
        assertEquals(1, issues.get("checked").checkint())
        assertEquals(0, issues.length())
    }

    @Test fun completionAndDiagnosticsRecoverAfterAParameterGoesOutOfScope() {
        val code = header + """
            local function preview(Tasks)
                Tasks.lo()
            end
            local function refresh()
                Tasks.lo()
            end
        """.trimIndent()
        val inside = code.indexOf("lo()")
        val outside = code.lastIndexOf("lo()")
        assertTrue(LuaMembers.complete(root.path, main.path, code, inside + 2).isnil())
        val options = LuaMembers.complete(root.path, main.path, code, outside + 2)
        assertEquals(1, options.length())
        assertEquals("load", options.get(1).checkjstring())
        assertEquals(outside, options.get("start").checkint())
        val issues = diagnose(code)
        assertEquals(1, issues.length())
        assertEquals(outside, issues.get(1).get("offset").checkint())
    }

    @Test fun requireAndTopLevelFunctionSurviveUnrelatedParameters() {
        val code = """
            local function refresh() end
            local function preview(require, refresh)
                require 'app.tasks'
                refresh()
            end
            local Tasks = require 'app.tasks'
            refresh()
            Tasks.load()
        """.trimIndent()
        assertNull(definition(code, code.indexOf("app.tasks")))
        assertNull(definition(code, code.indexOf("refresh()", code.indexOf("preview"))))
        assertEquals(code.indexOf("refresh"), definition(code, code.lastIndexOf("refresh"))?.offset)
        assertImported(code, code.indexOf("load"))
    }

    @Test fun aliasesAndNestedImportsCanMutateTheOriginalTable() {
        for (write in listOf(
            "local Tasks=Tasks Tasks[k]=fake",
            "local Tasks=(function() Tasks[k]=fake end)()",
            "local Tasks=require 'app/tasks' Tasks[k]=fake",
            "local self=require 'app.tasks' self[k]=fake",
            "local X=(require 'app.tasks') X[k]=fake",
            "require('app.tasks')[k]=fake",
            "Tasks.load //= other", "Tasks.load >>= other", "Tasks.load <<= other"
        )) {
            val code = header + "Tasks.load() do $write end Tasks.load()"
            assertNull(write, definition(code, code.indexOf("load")))
            assertNull(write, references(code, code.lastIndexOf("load")))
            assertEquals(write, 0, diagnose(code).get("checked").checkint())
        }
    }

    @Test fun nestedImportCanResolveToAnotherModuleWithoutChangingOuterCalls() {
        val other = root.resolve("other.lua").apply { writeText(body) }
        val code = header + "do local Tasks=require 'other' Tasks.load() end Tasks.load()"
        assertEquals(other.path, definition(code, code.indexOf("load"))?.path)
        assertImported(code, code.lastIndexOf("load"))
        assertEquals(listOf(code.lastIndexOf("load")), references(code, code.lastIndexOf("load"))!!.hits.map { it.offset })
    }

    @Test fun declarationsAtBlockEndAndCatchParametersDoNotLeak() {
        val code = header + """
            do local Tasks, other = nil, nil end
            if a then local Tasks = other elseif Tasks.load() then local Tasks end
            try Tasks.load() catch(Tasks) Tasks.load() finally Tasks.load() end
            Tasks.load()
        """.trimIndent()
        val hidden = code.indexOf("load", code.indexOf("catch"))
        assertNull(definition(code, hidden))
        val expected = Regex("load").findAll(code).map { it.range.first }.filter { it != hidden }.toList()
        assertEquals(expected, references(code, expected.last())!!.hits.map { it.offset })
    }

    @Test fun exportedFunctionsIgnoreShadowLocalsButRejectReceiverWrites() {
        val code = header + "Tasks.load()"
        val valid = "local function read() end local M={} local function helper(M,read) M[k]=read end M.load=read return M"
        module.writeText(valid)
        assertEquals(valid.indexOf("read"), definition(code, code.indexOf("load"))?.offset)
        module.writeText("local M={} function M.load() end function M:reset() self.load=fake end M:reset() return M")
        assertNull(definition(code, code.indexOf("load")))
    }

    @Test fun unsupportedOrExcessiveScopesFailClosed() {
        for (part in listOf("do ", "local f(Tasks) Tasks.load()", "local f = lambda Tasks Tasks.load()",
            "do ".repeat(129) + "end ".repeat(129))) {
            val code = header + part + " Tasks.load()"
            assertNull(part, definition(code, code.lastIndexOf("load")))
            assertNull(part, references(code, code.lastIndexOf("load")))
        }
    }

    @Test fun implicitSelfMayWriteButDoesNotProveTheCaller() {
        val code = header + "function Tasks:refresh() self.load() end Tasks.load()"
        assertNull(definition(code, code.indexOf("load")))
        assertImported(code, code.lastIndexOf("load"))
        val mutated = code.replace("self.load()", "self[k]=fake")
        assertNull(definition(mutated, mutated.lastIndexOf("load")))
    }

    @Test fun environmentAndRecursiveFunctionBindingsAreLocal() {
        val code = """
            do local _ENV = other local Tasks = require 'app.tasks' Tasks.load() end
            while active do
                local function recur() recur() end
                import Tasks "example.Tasks"
                Tasks.load()
            end
            local Tasks = require 'app.tasks'
            Tasks.load()
        """.trimIndent()
        assertNull(definition(code, code.indexOf("app.tasks")))
        assertEquals(code.indexOf("recur"), definition(code, code.lastIndexOf("recur"))?.offset)
        assertNull(definition(code, code.indexOf("load", code.indexOf("import"))))
        assertImported(code, code.lastIndexOf("load"))
        assertEquals(listOf(code.lastIndexOf("load")), references(code, code.lastIndexOf("load"))!!.hits.map { it.offset })
    }

    @Test fun closureWritesToCapturedImportsRemainUnsafe() {
        for (write in listOf("Tasks = other", "Tasks[key] = other", "Tasks.load = other")) {
            val code = header + """
                local function change()
                    $write
                end
                change()
                Tasks.load()
            """.trimIndent()
            val at = code.lastIndexOf("load")
            assertNull(write, definition(code, at))
            assertNull(write, references(code, at))
            val partial = code.replace("Tasks.load()", "Tasks.lo()")
            assertTrue(write, LuaMembers.complete(root.path, main.path, partial, at + 2).isnil())
            assertEquals(write, 0, diagnose(partial).get("checked").checkint())
        }
    }
}
