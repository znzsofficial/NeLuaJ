package com.nekolaska.editor

import com.androlua.layout.LayoutSource
import org.junit.Assert.*
import org.junit.Test
import org.luaj.LuaValue

class LuaJavaCompletionTest {
    private val file = "-- 中文😀\r\nlocal File = luajava.bindClass 'java.io.File'\nlocal f=File('a')\n"
    private val math = "local M=luajava.bindClass('java.lang.Math')\n"
    private fun query(code: String) = LuaJavaCompletion.complete(code.replace("|", ""), code.indexOf('|'))
    private fun rows(list: LuaValue) = (1..list.length()).map { list.get(it) }
    private fun LuaValue.s(key: String) = get(key).checkjstring()

    @Test fun aliasesAndSingleReturnFunctionsPreserveJavaTypes() {
        val code = file + "local F=File; local copy=f; local function make(path) return F(path) end; "
        assertEquals("pathSeparator", rows(query(code + "F.pathSep|")).first().s("insert"))
        for (suffix in listOf("copy.getNa|", "make('a').getNa|", "local a=make('a'); local b=a; b.getNa|",
                "local get=function() return copy; end; get().getNa|")) {
            assertEquals(suffix, "getName()", rows(query(code + suffix)).single().s("insert"))
        }
        val tokens = LayoutSource.sourceTokens("import 'android.widget.TextView'; " +
            "local function createView() return TextView(activity) end; local view=createView(); view")
        assertEquals(LuaJavaReceiver.Target("android.widget.TextView", false),
            LuaJavaReceiver(tokens, LuaScopes(tokens)).resolve(tokens.lastIndex))
    }

    @Test fun ambiguousOrUnboundedFlowsDoNotInferJavaTypes() {
        for (suffix in listOf("local a=f; f=nil; a.getNa|", "local a=f; a=nil; a.getNa|",
                "local a=f or {}; a.getNa|", "local a=f; local b=a; local c=b; local d=c; local e=d; e.getNa|",
                "local function g(File) return File('a') end; g(other).getNa|",
                "local function g() return Missing('a') end; g().getNa|",
                "local function g() return f, nil end; g().getNa|",
                "local function g() if ok then return f end end; g().getNa|",
                "local function g() return File('a') or other end; g().getNa|",
                "local function g() return f end; g=other; g().getNa|",
                "local function g() return g() end; g().getNa|")) {
            assertTrue(suffix, query(file + suffix).isnil())
        }
    }

    @Test fun staticFieldAndInstanceMethodHaveDifferentEdits() {
        val code = file + "local x=File.pathSep|"
        val fields = query(code)
        assertTrue(fields.get("java").toboolean())
        assertEquals(code.indexOf("pathSep"), fields.get("start").checkint())
        val field = rows(fields).first()
        assertEquals("pathSeparator", field.s("insert"))
        assertEquals("String", field.s("detail"))
        val method = rows(query(file + "local x=f.getNa|")).single()
        assertEquals("getName()", method.s("insert"))
        assertEquals(9, method.get("caret").checkint())
        assertEquals("String", method.s("detail"))
        assertTrue(query(file + "File.getNa|").isnil())
        assertTrue(query(file + "f.pathSep|").isnil())
    }

    @Test fun argumentsPlaceCaretInsideUnlessThereIsAlreadyACall() {
        val method = rows(query(file + "local x=f:compareT|")).first()
        assertEquals("compareTo(File)", method.s("label"))
        assertEquals("compareTo()", method.s("insert"))
        assertEquals(10, method.get("caret").checkint())
        assertEquals("compareTo", rows(query(file + "f.compareT|(f)")).first().s("insert"))
        assertTrue(query(file + "f.compareTo|(f)").isnil())
        assertTrue(rows(query(file + "f.|")).size in 1..12)
    }

    @Test fun signatureAtSecondArgumentDoesNotInsertAndSkipsNestedCommas() {
        for (args in listOf("3, |5)", "g(1,2), |", """{"a,b", 2}, |)""", "function(a,b) return a,b end, |)")) {
            val methods = rows(query(math + "local m=M.max(" + args))
            val row = methods.single { it.s("label") == "max(int, int)" }
            assertEquals("int", row.s("active"))
            assertEquals(2, row.get("index").checkint())
            assertTrue(row.get("insert").isnil())
            assertTrue(methods.size >= 2)
        }
        assertTrue(query(math + "M.max(3,4, |)").isnil())
        assertTrue(query(math + "M.max(g(1, |), 2)").isnil())
    }

    @Test fun overloadedConstructorAndNoArgMethod() {
        val choices = rows(query(file + "File('dir', |)"))
        assertTrue(choices.any { it.s("label") == "File(String, String)" && it.s("active") == "String" })
        assertTrue(choices.all { it.get("index").checkint() == 2 })
        assertEquals("getName()", rows(query(file + "f.getName(|)")).single().s("label"))
        assertTrue(query(file + "f.getName(1|)").isnil())
    }

    @Test fun arrayAndVarargTypesUseReadableSignatures() {
        val result = query("import 'java.lang.String'\nString.format('%s %s', 1, |)")
        val row = rows(result).single { it.s("label") == "format(String, Object...)" }
        assertEquals("Object...", row.s("active"))
        assertEquals(2, row.get("index").checkint())
        assertTrue(rows(query("import 'java.util.Arrays'\nArrays.sort(|)")).any { "int[]" in it.s("label") })
    }

    @Test fun newInstanceSkipsTheClassNameWhenNumberingArguments() {
        val call = "luajava.newInstance('java.io.File', 'dir', |)"
        val choices = rows(query(call))
        assertTrue(choices.any { it.s("label") == "File(String, String)" && it.get("index").checkint() == 2 })
        assertTrue(query("local luajava = {}\n" + call).isnil())
        assertTrue(query("local _ENV=env\n" + call).isnil())
        assertTrue(query("luajava.newInstance(name, |)").isnil())
    }

    @Test fun followKnownFieldAndReferenceReturnsWithinTwoSteps() {
        val system = "import 'java.lang.System'\n"
        assertTrue(rows(query(system + "System.out.printl|")).any { it.s("label") == "println(int)" })
        assertTrue(rows(query(system + "local stream=System.out\nstream.printl|")).isNotEmpty())
        val name = "getName()"
        for (suffix in listOf("f.getParentFile().getNa|", "File('x').getParentFile().getNa|",
            "local p=f.getParentFile().getAbsoluteFile()\np.getNa|", "f.getParentFile():getNa|")) {
            assertEquals(suffix, name, rows(query(file + suffix)).single().s("insert"))
        }
        val signature = rows(query(file + "f.getParentFile().compareTo(|)")).single()
        assertEquals("File", signature.s("active"))
    }

    @Test fun doNotGuessDynamicOrConvertedReturns() {
        for (suffix in listOf("f.getName().toStr|", "f.getClass().getNa|", "f.getParentFile(123).getNa|",
            "f.getParentFile().getParentFile().getParentFile().getNa|",
            "local p=f.getParentFile() or fake\np.getNa|", "local p=f.getParentFile()\np=other\np.getNa|",
            "local f={}\nf.getParentFile().getNa|", "f[key]().getNa|")) {
            assertTrue(suffix, query(file + suffix).isnil())
        }
        // java.lang.reflect.Array.get and List.get expose Object, not a specific instance.
        assertTrue(query("import 'java.util.ArrayList'\nlocal a=ArrayList()\na.get(1).toStr|").isnil())
    }

    @Test fun declineAmbiguousOrUnsafeContexts() {
        for (suffix in listOf("-- f.getNa|", "local s='f.getNa|'", "f.getNa|me", "f..ge|",
            "local f={}\nf.getNa|", "f=other\nf.getNa|", "f.getNa|\nf=other", "t.f.getNa|",
            "File('f|oo')", "File( -- note|", "File( {|})", "File(1, |]", "f(|)", "File.pathSeparator(|)")) {
            assertTrue(suffix, query(file + suffix).isnil())
        }
        assertTrue(query(" ".repeat(128 * 1024) + file + "f.ge|").isnil())
    }
}
