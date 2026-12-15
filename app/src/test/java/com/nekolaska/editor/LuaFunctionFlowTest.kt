package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Test

class LuaFunctionFlowTest {
    private fun items(source: String): List<String> {
        val list = LuaJavaCompletion.complete(source.replace("|",""), source.indexOf('|'))
        if (list.isnil()) return emptyList()
        return (1..list.length()).map { list.get(it).get("insert").checkjstring() }
    }

    private val file = "import 'java.io.File'; "
    private val show = "local function show(x) print(x.|) end; "

    @Test fun parametersIntersectFieldsAndAgreeOnJavaClasses() {
        val a = "{name='a',size=1,run=function() end}"
        val b = "{run=function() end,name='b',extra=true}"
        assertEquals(listOf("name","run()"), items(show + "show($a); show($b)"))
        assertEquals(listOf("name"), items(show + "show($a); show({run=nil,name='z'})"))
        val use = "local show=function(x) print(x.getNa|) end; "
        assertEquals(listOf("getName()"), items(file + use + "show(File('a')); show(File('b'))"))
        for (end in listOf("show()", "show(missing)", "show(nil)", "local copy=show", "show(other())",
                "show(File('b'))".repeat(18))) {
            assertTrue(end, items(file + use + "show(File('a')); $end").isEmpty())
        }
    }

    @Test fun everyReachableReturnContributes() {
        val maker = "local function make(x) "
        val tail = " end; local obj=make(flag); obj.|"
        val branches = "if x then return {a=1,k=2} elseif y then return {k=3} else return {k=4,b=2} end"
        assertEquals(listOf("k"), items(maker + branches + tail))
        val guard = "if x then return {ok=true,first=1} end; return {ok=false,last=2}"
        assertEquals(listOf("ok"), items(maker + guard + tail))
        val nested = "if x then if y then return {k=1} else return {k=2} end else return {k=3} end"
        assertEquals(listOf("k"), items(maker + nested + tail))
        for (bad in listOf("if x then return {a=1} end", "if x then return {a=1} else return nil end",
                "if x then return {a=1}, 2 else return {a=2} end", "if x then return {a=1} else return make(x) end",
                "if x then return {a=1} else return {[key]=1} end",
                "if x then return {a=1} else return {b=1} end", "while x do return {a=1} end")) {
            assertTrue(bad, items(maker + bad + tail).isEmpty())
        }
    }

    @Test fun javaGuardsRequireOneTypeAndNoMissingPath() {
        val src = file + "local function pick(x) if x then return File('a') end; "
        val suffix = " end; local result=pick(flag); result.getNa|"
        assertEquals(listOf("getName()"), items(src + "local other=File('b'); return other" + suffix))
        assertTrue(items(src + "return nil" + suffix).isEmpty())
        assertTrue(items("import 'java.lang.Thread'; " + src + "return Thread()" + suffix).isEmpty())
    }

    @Test fun boundariesAreInclusiveAndNeverTruncateConflictingEvidence() {
        val call = "show({ok=true}); "
        assertEquals(listOf("ok"), items(show + call.repeat(16)))
        assertTrue(items(show + call.repeat(17)).isEmpty())
        fun branches(n: Int) = "local function pick(x) if x then return {ok=true} " +
            "elseif y then return {ok=false} ".repeat(n - 2) +
            "else return {ok=true} end end; local o=pick(flag); o.|"
        assertEquals(listOf("ok"), items(branches(16)))
        assertTrue(items(branches(17)).isEmpty())
    }

    @Test fun argumentPositionsRespectShadowingAndUnknownCalls() {
        val second = show.replace("show(x)", "show(y,x)")
        val first = "show(1,{ok=true}); "
        assertEquals(listOf("ok"), items(second + first +
            "do local show=other; show(1,nil) end; show(2,{ok=false})"))
        assertTrue(items(second + first + "show(1)").isEmpty())
        assertTrue(items(second + first + "show(2,{ok=true}").isEmpty())
        assertTrue(items(second + first + "show(2,{ok=true}); show=other").isEmpty())
    }

    @Test fun commonNestedFieldsAndMethodKinds() {
        val call = "show({ui={theme='a',size=1}}); show({ui={theme='b',font=2}})"
        assertEquals(listOf("theme"), items(show.replace("x.|","x.ui.|") + call))
        val mixed = "show({run=function() end}); show({run='no'})"
        assertTrue(items(show.replace("x.|", "x:|") + mixed).isEmpty())
        assertTrue(items(show + "show({a=1}); show({a=1}); unknown(show)").isEmpty())
    }
}
