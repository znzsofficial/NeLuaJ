package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class ModuleReturnFieldsTest {
    private fun ModuleContracts.add(path: String, source: String) {
        val result = analyze(path, "--!nelua\n" + source.trimIndent())
        assertTrue(result.issues.toString(), result.issues.isEmpty())
    }

    @Test fun typedFreshLocalsAndNestedStructuresReachIdeAndDiagnostics() {
        val project = ModuleContracts()
        project.add("main.lua", """
            local api=require("user")
            local row=api.load()
            local bad: Boolean = row.id
            local wrong: Int = row.profile.name
        """)
        project.add("user/init.lua", """
            type Profile = { name: String }
            type User = { id: Int, profile: Profile }
            local function load(): User
                local row = {id=1, profile={name="Neko"}}
                return row
            end
            return {load=load}
        """)
        assertEquals(mapOf("id" to "integer", "profile" to "table"), project.returnFields("user", "load"))
        assertEquals(mapOf("name" to "string"), project.returnFields("user", "load", listOf("profile")))
        assertEquals(project.warnings().toString(), 2, project.warnings().size)
    }

    @Test fun mergingPathsAndForwardedProjectionsPreserveOnlyCommonFields() {
        val project = ModuleContracts()
        project.add("main.lua", "local f=require('facade') local n: Int=f.profile().name")
        project.add("facade.lua", """
            local u=require("user")
            return {
                profile=function() return u.load(true).profile end,
                escaped=function() local p=u.load(true).profile p.name=1 return p end
            }
        """)
        project.add("user.lua", """
            local function load(flag)
                if flag then return {profile={name="a", role="author"}, ["profile.name"]=true} end
                return {profile={name="b", role=1}, ["profile.name"]=false}
            end
            return {load=load}
        """)
        assertEquals(mapOf("name" to "string"), project.returnFields("facade", "profile"))
        assertEquals("boolean", project.returnFields("user", "load")["profile.name"])
        assertTrue(project.returnFields("facade", "escaped").isEmpty())
        assertTrue("string" in project.warnings().single())
        project.exclude("user")
        assertTrue(project.returnFields("facade", "profile").isEmpty())
        assertTrue(project.warnings().isEmpty())
    }

    @Test fun asyncAndSecondSlotRequireCorrectCallConvention() {
        val project = ModuleContracts()
        project.add("lib.lua", "local async function f() return 1, {ok=true} end return {fetch=f}")
        assertTrue(project.returnFields("lib", "fetch", slot = 1).isEmpty())
        assertTrue(project.returnFields("lib", "fetch", awaited = true).isEmpty())
        assertEquals(mapOf("ok" to "boolean"), project.returnFields("lib", "fetch", slot = 1, awaited = true))
        assertTrue(project.returnFields("lib", "fetch", slot = -1).isEmpty())
    }

    @Test fun storedTablesEscapesAndUnresolvedImportAliasesCannotContribute() {
        for (extra in listOf("t.id=false", "t[k]=1", "local alias=t", "unknown(t)",
                "local function mutate() t.id=false end", "t={id=2}")) {
            val project = ModuleContracts()
            project.add("lib.lua", "return {read=function() local t={id=1} $extra return t end}")
            assertTrue(extra, project.returnFields("lib", "read").isEmpty())
        }
        val project = ModuleContracts()
        project.add("lib.lua", "local t={id=1} return {read=function() return t end}")
        assertTrue(project.returnFields("lib", "read").isEmpty())
        project.add("fresh.lua", "return {read=function() return {id=1} end}")
        project.add("main.lua", "local api=require('fresh') do local api={} api.read=1 end")
        assertEquals("integer", project.returnFields("fresh", "read")["id"])
        project.add("other.lua", "local api=require('fresh') api[k]=other")
        assertTrue(project.returnFields("fresh", "read").isEmpty())
    }
}
