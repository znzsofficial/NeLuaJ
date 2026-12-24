package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
import org.junit.Assert.*
import org.junit.Test

class LuaAstBindingsTest {
    private fun compare(source: String) {
        val tokens = LayoutSource.sourceTokens(source)
        val tree = checkNotNull(LuaAstParser.parse(tokens)) { source }
        val expected = mutableMapOf<Int, Pair<Int, Boolean>>()
        val actual = mutableMapOf<Int, Pair<Int, Boolean>>()
        LuaScopes(tokens) { index, id, captured -> expected[index] = id to captured }
        LuaAstBindings.visit(tokens, tree) { index, id, captured ->
            assertNull(source, actual.put(index, id to captured))
        }
        assertEquals(source, expected, actual)
    }

    @Test fun simultaneousBindingsRecursiveNamesAndClosures() {
        compare("local x,y=1,2; do local x,y=y,x; local f=function() return x,y end end; return x,y")
        compare("local x=1; local function f(a) local x=x; return function() return f(a),x end end")
        compare("local f=1; local f=function() return f end; return f")
        compare("local show(n) local g=lambda x -> n+x; return g(n) end")
        compare("local n=1; for n=1,n do print(n) end; repeat local n=n until n>1; print(n)")
    }

    @Test fun branchLocalsAreIsolated() {
        compare("local n=1; if n then local n=2 elseif n then print(n) else print(n) end")
        compare("local n=1; try local n=2 catch(n) print(n) finally print(n) end; print(n)")
        compare("local n=1; switch n case n local n=2 case n print(n) default print(n) end")
        compare("local n=1; local k=when n case n local n=2 return n default return n end")
        compare("local n=1; local k=?ready n else 0; print(k,n)")
    }

    @Test fun receiverAndImplicitImportUseSyntheticIdentity() {
        compare("local T={}; function T:f(k) self[k]=T; return function() return self end end")
        compare("import 'java.io.File'; local function f(x) return File(x) end")
        compare("import Alias 'java.io.File'; local:print,type; print(type(Alias))")
        compare("local _ENV={}; local x=1; return x,hidden")
    }

    @Test fun labelsTableKeysAndMemberNamesAreNotBindings() {
        compare("local key=1; local t={key=key,[key]=obj.key}; t:key(key); ::key:: goto key")
        val source = "-- 😀\r\nlocal x=1; function M:f() return {x=x,[x]=self.x} end"
        val spans = LuaHighlight.scanWithScopes(source) { false }
            .filter { source.substring(it.start, it.end) == "x" }
        val id = source.indexOf("x")
        assertEquals(listOf(id, -1, id, id, -1), spans.map { it.binding })
    }
}
