package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LuaModuleChainTest {
    @get:Rule val temp = TemporaryFolder()
    private val root get() = temp.root.canonicalFile
    private fun file(path: String, source: String) = root.resolve(path).apply {
        checkNotNull(parentFile).mkdirs()
        writeText(source)
    }
    private val current by lazy { file("main.lua", "-- stored") }
    private val prefix = "local F=require 'app.facade'; local row=F.load(1); "
    private val facade = "local B=require 'bridge'; return {load=function(x) return B.make(x) end}"
    private val leaf = "return {make=function(x) return {id=1,run=function() end} end}"
    private fun query(source: String = prefix + "row.") =
        LuaMembers.complete(root.path, current.path, source, source.length)

    @Test fun resolveEachHopRelativeToItsImporterAndRecheckAllVersions() {
        val a = file("app/facade.lua", facade)
        val b = file("app/bridge.lua", "return require('models.user')")
        val c = file("models/user.lua", leaf)
        val list = query().checktable()
        assertEquals(listOf("id", "run"), (1..list.length()).map { list.get(it).checkjstring() })
        assertEquals("run", query(prefix + "row:").get(1).checkjstring())
        assertTrue(LuaMembers.valid(root.path, current.path, list))
        for (provider in listOf(a, b, c)) {
            val fresh = query().checktable()
            provider.appendText("\n-- changed")
            assertFalse(LuaMembers.valid(root.path, current.path, fresh))
        }
        val fresh = query().checktable()
        file("bridge.lua", leaf)
        assertFalse(LuaMembers.valid(root.path, current.path, fresh))
        assertTrue(query().isnil())
        assertEquals("-- stored", current.readText())
    }

    @Test fun localWrappersResolveFromBothSidesOfTheModuleBoundary() {
        val module = file("models/user.lua", "local function build(id) return {name='demo'} end; " +
            "local function find(id) return build(id) end; return {find=find}")
        val head = "local User=require 'models.user'; " +
            "local function getUser(id) return User.find(id) end; "
        val tail = "local user=getUser(1); user."
        val list = query(head + tail).checktable()
        assertEquals("name", list.get(1).checkjstring())
        for (bad in listOf("getUser=other; ", "User.find=other; ", "local getUser=unknown; ")) {
            assertTrue(bad, query(head + bad + tail).isnil())
        }
        assertTrue(query(head.replace("User.find(id)", "User.find(id) or {}") + tail).isnil())
        module.appendText("-- newer")
        assertFalse(LuaMembers.valid(root.path, current.path, list))
    }

    @Test fun refuseCyclesShadowingDuplicateImportsAndUnsafeForwarding() {
        file("app/bridge.lua", leaf)
        val a = file("app/facade.lua", facade)
        assertFalse(query().isnil())
        for (bad in listOf("local B=require 'bridge'; " + facade, facade.replace("B.make(x)", "B.make(x) or {}"),
                facade.replace("B.make(x)", "B.make(x).other"), facade.replace("function(x)", "function(B)"),
                facade.replace("; return", "; B[k]=fake; return"), "return require('app.facade')",
                "return require('main')", "return require(name)")) {
            a.writeText(bad)
            assertTrue(bad, query().isnil())
        }
        a.writeText(facade)
        file("app/bridge.lua", "return {make=function() return require('app.facade').load() end}")
        assertTrue(query().isnil())
    }

    @Test fun boundTheNumberOfFilesAndPreserveTheCompleteExpression() {
        file("app/facade.lua", "return {load=function() return require('a').make() end}")
        file("a.lua", "return require 'b'")
        file("b.lua", "return require 'c'")
        file("c.lua", leaf)
        assertEquals("id", query(prefix + "row.i").get(1).checkjstring())
        file("c.lua", "return require 'd'")
        file("d.lua", leaf)
        assertTrue(query().isnil())
    }
}
