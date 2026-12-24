package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
import org.junit.Assert.*
import org.junit.Test
import org.luaj.LuaValue

class LuaJavaCompletionTest {
    private val file = "-- 中文😀\r\nlocal File = luajava.bindClass 'java.io.File'\nlocal f=File('a')\n"
    private val math = "local M=luajava.bindClass('java.lang.Math')\n"
    private fun query(code: String) = LuaJavaCompletion.complete(code.replace("|", ""), code.indexOf('|'))
    private fun rows(list: LuaValue) = (1..list.length()).map { list.get(it) }
    private fun LuaValue.s(key: String) = get(key).checkjstring()

    @Test fun nativeCompletionUsesUtf16OffsetsAndSeparatesEditsFromHints() {
        val prefix = file + "local x=f."
        val text = prefix + "getNa"
        val result = requireNotNull(EditorCompletion.complete(text, text.length))
        assertEquals(prefix.length, result.start)
        val method = result.rows.single()
        assertEquals("getName()", method.insert)
        assertEquals(9, method.caret)
        assertNull(method.index)
        assertNull(method.active)
        val signature = math + "M.max(3, |)"
        val at = signature.indexOf('|')
        val hints = requireNotNull(EditorCompletion.complete(signature.replace("|", ""), at))
        assertEquals(at, hints.start)
        assertTrue(hints.rows.isNotEmpty())
        for (hint in hints.rows) {
            assertEquals(2, hint.index)
            assertNotNull(hint.active)
            assertNull(hint.insert)
            assertNull(hint.caret)
        }
        assertNull(EditorCompletion.complete("x", 1))
    }

    @Test fun nativeTableAndTaskRowsKeepLegacyPopupFields() {
        for (text in listOf("local t={name='a'}; local x=t.na", "--!nelua\nTask.req")) {
            val result = requireNotNull(EditorCompletion.complete(text, text.length))
            val legacy = LuaJavaCompletion.complete(text, text.length)
            assertTrue(legacy.get("java").toboolean())
            assertEquals(result.start, legacy.get("start").checkint())
            val item = result.rows.single()
            val row = legacy.get(1)
            assertEquals(item.label, row.s("label"))
            assertEquals(item.detail, row.s("detail"))
            assertEquals(item.insert, row.s("insert"))
            assertEquals(item.caret, row.get("caret").checkint())
            assertTrue(row.get("index").isnil() && row.get("active").isnil())
        }
    }

    @Test fun taskMembersRespectModernScopeAndExistingParentheses() {
        val code = "--!nelua\n-- 😀\nlocal async function fetch()\nreturn await "
        val request = rows(query(code + "Task.req|\nend")).single()
        assertEquals("request()", request.s("insert"))
        assertEquals(8, request.get("caret").checkint())
        val compat = rows(query("--!nelua\nlocal task, xTask = Task.com|")).single()
        assertEquals("compat(\"page\")", compat.s("insert"))
        assertEquals(compat.s("insert").length, compat.get("caret").checkint())
        assertEquals("all", rows(query(code + "Task.al|()\nend")).single().s("insert"))
        for (namespace in com.nekolaska.language.TaskApi.namespaces) {
            assertEquals(namespace, com.nekolaska.language.TaskApi.entries.count { it.namespace == namespace },
                rows(query("--!nelua\n$namespace.|")).size)
        }
        for (input in listOf("Task.re|", "--!nelua\nlocal Task = {}\nTask.re|",
            "--!nelua\nreturn obj.Task.re|", "--!nelua\n-- Task.re|")) {
            val result = query(input)
            assertTrue(input, result.isnil() || rows(result).none { it.s("insert") == "request()" })
        }
    }

    @Test fun modernImportsResolveInIncompleteMemberAndSignatureQueries() {
        val code = "--!nelua\nimport 'java.io.File' as F\n"
        assertEquals("pathSeparator", rows(query(code + "F.pathSep|")).first().s("insert"))
        assertTrue(rows(query(code + "F(|)")).isNotEmpty())
        assertTrue(query(code + "do local F={} F.pathSep| end").isnil())
    }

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
        val all = query(file + "f.|")
        assertTrue(all.get("popupRows").toboolean())
        val methods = rows(all)
        assertTrue(methods.size > 12)
        assertEquals(JavaCatalog().members("java.io.File", false).size, methods.size)
        assertTrue(methods.drop(12).any { it.s("insert") == "toURI()" && it.get("selectable").toboolean() })
        assertTrue(rows(query(file + "f.toU|")).all { it.s("label").startsWith("toU") })
    }

    @Test fun integerBoundariesRankCompletedSlotsButKeepAlternatives() {
        fun labels(arg: String) = rows(query(math + "M.max($arg, |)")).map { it.s("label") }
        for (arg in listOf("2147483647", "-2147483648")) {
            assertEquals(arg, "max(int, int)", labels(arg).first())
        }
        for (arg in listOf("2147483648", "-2147483649", "9223372036854775807")) {
            val signatures = labels(arg)
            assertEquals(arg, "max(long, long)", signatures.first())
            assertTrue("max(int, int)" in signatures)
        }
        assertEquals(labels("unknown"), labels("9223372036854775808"))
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

    @Test fun aliasesOfFactoryResultOfferMembersAndSignatures() {
        val src = file + "local function make() return f.getParentFile() end; local item=make(); local copy=item; "
        assertEquals("getName()", rows(query(src + "copy.getNa|")).single().s("insert"))
        assertEquals("File", rows(query(src + "copy.compareTo(|)")).single().s("active"))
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

    @Test fun directReassignmentCanProduceAJavaReceiver() {
        val src = file + "local item={}; item=File('next'); "
        assertEquals("getName()", query(src + "item.getNa|").get(1).s("insert"))
        val nested = file + "local function open() local item; item=File('path'); print(item.getNa|"
        assertEquals("getName()", query(nested).get(1).s("insert"))
        assertTrue(query(src + "if flag then item=other end; item.getNa|").isnil())
        assertTrue(query(src + "item=other; item.getNa|").isnil())
        assertTrue(query(src + "local function change() item=nil end; item.getNa|").isnil())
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
