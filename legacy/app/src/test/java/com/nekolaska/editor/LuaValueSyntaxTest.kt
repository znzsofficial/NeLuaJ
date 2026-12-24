package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
import org.junit.Assert.*
import org.junit.Test

class LuaValueSyntaxTest {
    private fun items(marked: String): List<String> {
        val result = LuaJavaCompletion.complete(marked.replace("|", ""), marked.indexOf('|'))
        if (result.isnil()) return emptyList()
        return (1..result.length()).map { result.get(it).get("insert").checkjstring() }
    }

    @Test fun nodesAreReusedOnlyWithinOneSnapshot() {
        val tokens = LayoutSource.sourceTokens("local a={x=1}")
        val syntax = LuaScopes(tokens).syntax
        val a = requireNotNull(syntax.table(3))
        assertSame(a, syntax.table(3))
        assertSame(syntax.expression(6), a.fields["x"])
        assertNotSame(a, LuaScopes(tokens).syntax.table(3))
    }

    @Test fun nestedTablesAndStaticWritesRespectCaret() {
        val s = "-- 😀\r\nlocal state={profile={address={city='a',zip=1}}}; "
        assertEquals(listOf("city", "zip"), items(s + "state.profile.address.|"))
        assertEquals(listOf("city"), items(s + "local view=state; print(view.profile.address.c|"))
        val init = "local a={}; a.name='Neko'; a.ui={theme='night'}; a.refresh=function() end; "
        assertEquals(listOf("name", "ui", "refresh()"), items(init + "a.|"))
        assertEquals(listOf("theme"), items(init + "a.ui.|"))
        assertEquals(listOf("refresh()"), items(init + "a:|"))
        assertEquals(listOf("name"), items("local a={name=1}; print(a.|); a.age=18"))
        assertEquals(listOf("save()"), items("local a={}; function a:save() end; a:|"))
    }

    @Test fun rejectUncertainTables() {
        for (code in listOf("a[k]=1", "a.x=1; a.x=2", "a.x=nil", "if flag then a.x=1 end",
                "a.x=1; local b=a; b.y=2", "a.x,a.y=1,2", "local function f() a.x=1 end",
                "a.x=1; mutate(a)", "a.x=1; a.y+=2", "a.x=1; ?ok a.y=2",
                "goto skip; a.x=1; ::skip::", "a.x=1; function a:f() self[k]=1 end")) {
            assertTrue(code, items("local a={}; $code; a.|").isEmpty())
        }
        for (bad in listOf("a.x[k]=2", "a.x.y=nil", "mutate(a.x)", "local b=a.x; b.y=nil")) {
            assertTrue(bad, items("local a={x={y=1}}; $bad; a.x.|").isEmpty())
        }
    }

    @Test fun localFactoriesParametersAndConstructors() {
        assertEquals(listOf("name"), items("local function make() local a={name='x'}; return a end; local b=make(); b.|"))
        assertEquals(listOf("age"), items("local function show(a,t) print(t.|) end; show(1,{age=1})"))
        val file = "import 'java.io.File'; "
        assertEquals(listOf("getName()"), items(file + "local function show(f) print(f.getNa|) end; show(File('p'))"))
        assertEquals(listOf("getName()"), items(file + "local function make(p) local x=File(p); return x end; local f=make('p'); f.getNa|"))
        for (tail in listOf("show({a=1}); show({b=1})", "show({a=1}); unknown(show)",
                "show(nil)", "show({a=1} or other)", "show({a=1}); show=other")) {
            assertTrue(tail, items("local function show(t) print(t.|) end; $tail").isEmpty())
        }
    }
}
