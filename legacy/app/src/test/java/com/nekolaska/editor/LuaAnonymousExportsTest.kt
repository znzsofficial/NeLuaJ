package com.nekolaska.editor

import com.nekolaska.io.FileMutationEngine
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LuaAnonymousExportsTest {
    @get:Rule val temp = TemporaryFolder()
    private val root get() = temp.root.canonicalFile
    private val current get() = root.resolve("main.lua")
    private val module get() = root.resolve("app/tasks.lua")
    private val header = "-- 未保存😀\r\nlocal Tasks = require 'app.tasks'\r\n"
    private val call = header + "Tasks.load()"
    private val mixed = "-- 模块😀\r\n" + """
        local function read() return true end
        return {
          save = read;
          load = function(first, ...)
            local function nested() return { load = 'end, }' } end
            if first then return nested() end
            return function() return first end
          end, -- end, missing = function() end
          reset = function() return 1, 2 end;
        };
    """.trimIndent()

    private fun setup(body: String) {
        module.parentFile!!.mkdirs()
        module.writeText(body)
        current.writeText("-- disk")
    }

    private fun target(symbol: String) =
        LuaDefinitions.resolve(root, current, header + "Tasks.$symbol()", header.length + 6)

    private fun complete(prefix: String = "") = (header + "Tasks.$prefix").let {
        LuaMembers.complete(root.path, current.path, it, it.length)
    }

    private fun diagnose() = LuaMembers.diagnose(root.path, current.path, "$call\nTasks.loda()")

    @Test fun nestedFunctionsAndReturnsKeepPublicKeysAndNamedTargetsDistinct() {
        setup(mixed)
        val version = FileMutationEngine.inspect(module.path, null, allowDirectory = false).version
        for ((key, declaration) in listOf("load" to "load =", "reset" to "reset =", "save" to "read()")) {
            assertEquals(key, LuaDefinitions.Target(module.path, mixed.indexOf(declaration), version), target(key))
        }
        assertNull(target("nested"))
        assertNull(target("missing"))
        val choices = complete()
        assertEquals(listOf("load", "reset", "save"), (1..choices.length()).map { choices.get(it).checkjstring() })
        assertEquals(header.length + 6, choices.get("start").checkint())
        val report = diagnose()
        assertEquals(2, report.get("checked").checkint())
        assertTrue(report.get("partial").isnil())
        assertEquals(1, report.length())
        assertEquals("loda", report.get(1).get("symbol").checkjstring())
        assertEquals(call.length + "\nTasks.".length, report.get(1).get("offset").checkint())
        assertEquals("-- disk", current.readText())
    }

    @Test fun unsavedExportSearchRequiresTheOuterFieldAndMatchesTheResolvedModule() {
        setup("return {}")
        current.writeText(call)
        root.resolve("shadow.lua").writeText(header + "local function f(Tasks) Tasks.load() end")
        root.resolve("other").mkdir()
        root.resolve("other/tasks.lua").writeText(mixed)
        root.resolve("other/main.lua").writeText("local T=require 'tasks' T.load()")
        val result = LuaReferences.find(root, module, mixed, mixed.indexOf("load =") + 1)!!
        assertEquals("load", result.symbol)
        assertEquals(module, result.module)
        assertNull(result.version)
        val hit = result.hits.single()
        assertEquals(current, hit.file)
        assertEquals(call.indexOf("load"), hit.offset)
        assertNotNull(hit.version)
        assertNull(LuaReferences.find(root, module, mixed, mixed.lastIndexOf("load =")))
        assertEquals("return {}", module.readText())
    }

    @Test fun liveCallerAndCompletionRejectEqualLengthModuleRewrites() {
        val body = "return {load=function() end}"
        setup(body)
        val refs = LegacyNavigation.search(root.path, current.path, call, call.indexOf("load")).checktable()
        assertEquals(1, refs.length())
        val hit = refs.get(1).checktable()
        assertEquals(call.indexOf("load"), hit.get("offset").checkint())
        assertTrue(hit.get("version").isnil())
        val choices = complete("lo").checktable()
        assertEquals("load", choices.get(1).checkjstring())
        assertTrue(LegacyNavigation.confirm(root.path, current.path, refs, hit))
        assertTrue(LuaMembers.valid(root.path, current.path, choices))
        module.writeText(body.replace("load", "read"))
        assertFalse(LegacyNavigation.confirm(root.path, current.path, refs, hit))
        assertFalse(LuaMembers.valid(root.path, current.path, choices))
        assertNull(target("load"))
        assertTrue(complete("lo").isnil())
    }

    @Test fun duplicateAndNonFunctionFieldsDoNotMakeMissingCallsProvable() {
        for (fields in listOf("load=function() end, load=function() end", "load=0, load=function() end", "load=1")) {
            setup("return { $fields, save=function() end }")
            assertNull(fields, target("load"))
            assertNotNull(fields, target("save"))
            assertTrue(fields, complete("lo").isnil())
            assertEquals(fields, "save", complete().get(1).checkjstring())
            val report = diagnose()
            assertTrue(fields, report.get("partial").toboolean())
            assertEquals(fields, 0, report.length())
        }
    }

    @Test fun dynamicKeysConditionalValuesAndIncompleteFunctionsAreNotExports() {
        for (body in listOf(
            "return { load=function() end, [key]=other }",
            "return { ['load']=other, load=function() end }",
            "return { load=flag and function() end or other }",
            "return { load=function() end or other }",
            "return { load=function() return other end() }",
            "return { load=function() end.save }",
            "return { load=function() return 1 }",
            "return { load=function() end } or {}",
            "return { load=function() end }, {}",
            "if flag then return {} end return { load=function() end }"
        )) {
            setup(body)
            assertNull(body, target("load"))
            assertNull(body, LuaReferences.find(root, current, call, call.indexOf("load")))
            assertNull(body, LuaReferences.find(root, module, body, body.indexOf("load=")))
            assertTrue(body, complete("lo").isnil())
            val report = diagnose()
            assertTrue(body, report.get("partial").toboolean())
            assertEquals(body, 0, report.get("checked").checkint())
            assertEquals(body, 0, report.length())
        }
    }
}
