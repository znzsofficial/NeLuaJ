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

class LuaShorthandScopeTest {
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

    private fun definition(code: String, at: Int) = LuaDefinitions.resolve(root, main, code, at)
    private fun references(code: String, at: Int) = LuaReferences.find(root, main, code, at)

    private fun assertOnlyOuterLoads(code: String) {
        // Compile our fixtures with the app grammar. Never call the resulting chunk.
        Globals().also { LuaC.install(it) }.load(code, "@short-scope.lua")
        val first = code.indexOf("load")
        val hidden = code.indexOf("load", first + 1)
        val last = code.lastIndexOf("load")
        assertTrue(code, first >= 0 && hidden > first && last > hidden)
        assertEquals(code, module.path, definition(code, first)?.path)
        assertNull(code, definition(code, hidden))
        assertNull(code, references(code, hidden))
        assertEquals(code, body.indexOf("load"), definition(code, last)?.offset)
        val hits = references(code, last)!!.hits
        assertEquals(code, listOf(first, last), hits.map { it.offset })
        assertTrue(hits.all { it.file == main && it.version == null })
        assertEquals("-- on disk", main.readText())
    }

    @Test fun shorthandFunctionIsRecursiveAndOrdinaryCallsDoNotOpenBlocks() {
        val code = header + """
            Tasks.load()
            local visit(Tasks)
                local change()
                    Tasks[key] = other
                    Tasks.load()
                end
                change()
                visit(nil)
            end
            visit(items)
            Tasks.load()
        """.trimIndent()
        assertOnlyOuterLoads(code)
        for (call in listOf("visit(nil)", "visit(items)")) {
            val target = definition(code, code.indexOf(call))
            assertEquals(main.path, target?.path)
            assertEquals(code.indexOf("visit"), target?.offset)
        }
    }

    @Test fun shorthandFunctionReturnIsSeparateFromTheModuleReturn() {
        val code = header + "Tasks.load()"
        val prefix = "-- 导出😀\r\nlocal read() return {} end\n"
        for (tail in listOf("return { load = read }", "local M = {} M.load = read return M")) {
            module.writeText(prefix + tail)
            val target = definition(code, code.indexOf("load"))
            assertEquals(tail, module.path, target?.path)
            assertEquals(tail, prefix.indexOf("read"), target?.offset)
        }
    }

    @Test fun sameNameParameterHidesRecursiveNameAndCallKeepsItsOwnScope() {
        val code = header + "local visit\n(visit) visit() end visit() Tasks.load()"
        assertNull(definition(code, code.indexOf("visit()")))
        assertEquals(code.indexOf("visit"), definition(code, code.lastIndexOf("visit"))?.offset)
        assertEquals(module.path, definition(code, code.indexOf("load"))?.path)
        val ordinary = header + "local visit; visit(items) Tasks.load()"
        assertEquals(module.path, definition(ordinary, ordinary.indexOf("load"))?.path)
    }

    @Test fun foreachUsesOuterImportInTheIteratorAndLoopBindingInTheBody() {
        for (loop in listOf(
            "for _, Tasks pairs(Tasks.load())",
            "for _, Tasks pairs(Tasks.load()) do",
            "for _, Tasks in pairs(Tasks.load())",
            "for Tasks Tasks.load()",
            "for _, Tasks in (Tasks.load())",
            "for _, Tasks : Tasks.load()",
            "for _, Tasks : Tasks.load() do"
        )) {
            assertOnlyOuterLoads(header + """
                $loop
                    Tasks.load()
                    Tasks[k] = fake
                end
                Tasks.load()
            """.trimIndent())
        }
    }

    @Test fun numericLoopWithoutDoDoesNotShadowItsLimitOrLeakAfterEnd() {
        assertOnlyOuterLoads(header + """
            for Tasks = 1, #Tasks.load(), 2
                local callback()
                    Tasks.load()
                end
                callback()
            end
            Tasks.load()
        """.trimIndent())
    }

    @Test fun whileWithoutDoSeparatesConditionBodyAndFollowingCalls() {
        val code = header + """
            while active and Tasks.load()
                local Tasks = other
                Tasks.lo()
            end
            Tasks.lo()
        """.trimIndent()
        val inside = code.indexOf("lo()")
        val outside = code.lastIndexOf("lo()")
        assertTrue(LuaMembers.complete(root.path, main.path, code, inside + 2).isnil())
        val options = LuaMembers.complete(root.path, main.path, code, outside + 2)
        assertEquals("load", options.get(1).checkjstring())
        assertEquals(outside, options.get("start").checkint())
        val issues = LuaMembers.diagnose(root.path, main.path, code)
        assertEquals(2, issues.get("checked").checkint())
        assertEquals(1, issues.length())
        assertEquals(outside, issues.get(1).get("offset").checkint())
    }

    @Test fun nestedLoopsAndParametersRestoreTheCorrectRequire() {
        val code = """
            local preview(require)
                while active
                    for _, item : rows
                        local T = require 'app.tasks'
                        T.load()
                    end
                end
            end
            local Tasks = require 'app.tasks'
            Tasks.load()
        """.trimIndent()
        assertNull(definition(code, code.indexOf("app.tasks")))
        assertNull(definition(code, code.indexOf("load")))
        assertEquals(module.path, definition(code, code.lastIndexOf("app.tasks"))?.path)
        val last = code.lastIndexOf("load")
        assertEquals(listOf(last), references(code, last)!!.hits.map { it.offset })
    }

    @Test fun capturedWritesInShorthandFunctionsStillInvalidateEarlierCalls() {
        for (write in listOf("Tasks = other", "Tasks[k] = fake", "Tasks.load = fake")) {
            val code = header + """
                Tasks.load()
                local update()
                    while active
                        $write
                    end
                end
                update()
                Tasks.load()
            """.trimIndent()
            assertNull(write, definition(code, code.indexOf("load")))
            assertNull(write, references(code, code.lastIndexOf("load")))
            assertEquals(write, 0, LuaMembers.diagnose(root.path, main.path, code).get("checked").checkint())
        }
    }

    @Test fun missingEndsCannotBeBorrowedFromNestedBlocks() {
        for (part in listOf(
            "local visit(Tasks) while active break end",
            "for _, Tasks pairs(rows) local visit() return nil end",
            "while active for _, Tasks : rows print(Tasks) end"
        )) {
            val code = header + "Tasks.load()\n$part\nTasks.load()"
            assertNull(part, definition(code, code.indexOf("load")))
            assertNull(part, references(code, code.lastIndexOf("load")))
        }
    }

    @Test fun nestedDoIsNotAnOptionalLoopDelimiter() {
        for (loop in listOf("while active", "for i = 1, 3", "for x in items", "for _, item pairs(rows)")) {
            val code = header + "$loop Tasks.load() do local Tasks={} Tasks.load() end Tasks.load() end"
            assertOnlyOuterLoads(code)
        }
    }

    @Test fun separatorColonIsNotAMethodButFollowingColonsStillAre() {
        val code = header + "for Tasks : Tasks:load() Tasks.load() end Tasks.load()"
        assertOnlyOuterLoads(code)
        assertEquals(0, definition(code, code.indexOf("Tasks:load"))?.offset)
        val direct = "for item : require 'app.tasks' print(item) end"
        assertEquals(module.path, definition(direct, direct.indexOf("app.tasks"))?.path)
        val method = "for item : obj:require 'app.tasks' print(item) end"
        assertNull(definition(method, method.indexOf("app.tasks")))
    }

    @Test fun crossFileSearchIncludesOnlyRealIteratorAndOutsideReads() {
        val other = root.resolve("caller.lua")
        val code = header + "for Tasks : Tasks.load() Tasks.load() end Tasks.load()"
        other.writeText(code)
        val result = LuaReferences.find(root, module, body, body.indexOf("load"))!!
        assertEquals(listOf(code.indexOf("load"), code.lastIndexOf("load")), result.hits.map { it.offset })
        assertTrue(result.hits.all { it.file == other && it.version != null })
        val partial = code.replace("load()", "lo()")
        val names = LuaMembers.complete(root.path, other.path, partial, partial.indexOf("lo()") + 2)
        assertEquals("load", names.get(1).checkjstring())
        val issues = LuaMembers.diagnose(root.path, other.path, partial)
        assertEquals(2, issues.get("checked").checkint())
        assertEquals(2, issues.length())
    }

    @Test fun callbackInIteratorAndMultilineConditionKeepTheOuterBinding() {
        assertOnlyOuterLoads(header + """
            for _, Tasks in each(function()
                return Tasks.load()
            end) do
                Tasks.load()
            end
            Tasks.load()
        """.trimIndent())
        assertOnlyOuterLoads(header + """
            while active and
                  Tasks.load()
                local Tasks = {}
                Tasks.load()
            end
            Tasks.load()
        """.trimIndent())
    }

    @Test fun invalidHeadersAreNotDefinitions() {
        for (part in listOf("local visit(x,) end", "local visit(a+b) end", "for i in do end",
            "for i=1 do end", "for i=1,2,3,4 do end", "while do end")) {
            val code = header + part + " Tasks.load()"
            assertNull(part, definition(code, code.lastIndexOf("load")))
        }
    }
}
