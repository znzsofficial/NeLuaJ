package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Test
import org.luaj.LuaValue

class LuaVocabularyTest {
    private val words = LuaVocabulary()
        .addNames(arrayOf("print", "printf", "function", "TextView", "activity", "math"))
        .addPackage("activity", arrayOf("getTitle()", "themeUtil"))
        .addPackage("math", arrayOf("max", "min", "abs"))
        .apply { publish() }

    private fun query(code: String, vocabulary: LuaVocabulary = words) =
        vocabulary.complete(code.replace("|", ""), code.indexOf('|'))

    private fun names(result: LuaValue) = (1..result.length()).map { result.get(it).checkjstring() }

    @Test fun qualifiedMethodsAreNotLimitedByGlobalWordBudget() {
        val methods = Array(400) { "call$it()" }
        val vocabulary = LuaVocabulary().addPackage("demo", methods).apply { publish() }
        assertEquals(methods.sorted(), names(query("demo.|", vocabulary)))
    }

    @Test fun snapshotPublishesOnceAndKeepsOnlyUniqueSafeNames() {
        val local = LuaVocabulary().addNames(arrayOf("print", "print", "pr x", "pr\n", "pr()", "pr中文"))
        assertFalse(local.isReady())
        assertTrue(query("pr|", local).isnil())
        local.publish()
        assertTrue(local.isReady())
        local.addNames(arrayOf("printf")).addPackage("math", arrayOf("min")).publish()
        assertEquals(listOf("print"), names(query("pr|", local)))
        assertTrue(query("math.|", local).isnil())
        assertEquals(listOf("print", "printf"), names(query("pr|")))
    }

    @Test fun barePrefixUsesUtf16AndKeepsOriginalCase() {
        val code = "-- 中文😀\r\nlocal title = textv|"
        val result = query(code)
        assertEquals(listOf("TextView"), names(result))
        assertEquals(code.indexOf("textv"), result.get("start").checkint())
        assertTrue(result.get("vocabulary").toboolean())
        assertEquals(listOf("function"), names(query("FuN|")))
        assertEquals(listOf("printf"), names(query("print|")))
        assertTrue(query("p|").isnil())
        assertTrue(query("function|").isnil())
    }

    @Test fun qualifiedReadsReplaceOnlyTheMemberAndRespectCallParentheses() {
        assertEquals(listOf("abs", "max", "min"), names(query("math.|")))
        assertEquals(listOf("max", "min"), names(query("local n = math.M|")))
        assertEquals(listOf("getTitle()"), names(query("activity:ge|")))
        val call = "activity.ge| (1)"
        val result = query(call)
        assertEquals(listOf("getTitle"), names(result))
        assertEquals(call.indexOf("ge"), result.get("start").checkint())
        assertTrue(query("activity.getTitle|()").isnil())
        assertTrue(query("Math.m|").isnil())
    }

    @Test fun rejectsOpaqueTextMidWordAndUnknownReceivers() {
        for (code in listOf("-- pr|", "--[=[ math.m| ]=]", "print('pr|')", "local s=[=[activity.ge|]=]",
                "local s=\"pr|", "123pr|", "pr|int", "math.|min", "math.m|in", "other.pr|", "other. pr|",
                "other.math.m|", "other:math.m|", "foo().math.m|", "other..pr|", "other[math].pr|")) {
            assertTrue(code, query(code).isnil())
        }
    }

    @Test fun noBuiltinFallbackForShadowedOrMutablePackages() {
        for (code in listOf("local math=require 'app.tasks'; math.m|", "local math={}; math.m|",
                "local function f(math) math.m| end", "local _ENV={}; math.m|", "math={}; math.m|",
                "math.m| = fake", "function math.m|() end", "math[k]=f; math.m|", "math.m|; math.min=f",
                "local alias=math; math.m|", "math.m|; rawset(math,'min',f)", "_G.math=f; math.m|")) {
            assertTrue(code, query(code).isnil())
        }
    }

    @Test fun inputAndResultLimitsAreBounded() {
        val local = LuaVocabulary().addNames(Array(100) { "Prefix$it" }).addNames(arrayOf("print"))
        local.publish()
        val result = names(query("pr|", local))
        assertEquals(101, result.size)
        assertEquals("print", result.first())
        assertTrue(query("pr|" + " ".repeat(512 * 1024)).isnil())
        assertTrue(query("pr|" + " a".repeat(40_001)).isnil())
        assertTrue(words.complete("pr", -1).isnil())
        assertTrue(words.complete("pr", 3).isnil())
    }

    private val classes = LuaVocabulary().addClasses(listOf(
        "android.widget.TextView", "android.widget.TextClock", "java.io.File", "java.io.FileInputStream",
        "java.util.Date", "java.sql.Date", "java.util.Date", "invalid.1key", "invalid.Class/Name",
        "invalid.Outer\$Inner", "invalid..Name", "invalid.name\n"
    )).apply { publish() }

    private fun paths(code: String, index: LuaVocabulary = classes) =
        index.completeClass(code.replace("|", ""), code.indexOf('|'))

    private fun labels(list: LuaValue) = (1..list.length()).map { list[it]["label"].checkjstring() }

    @Test fun explicitClassEditsKeepQuotesAndParenthesesAndUseUtf16Offsets() {
        for (code in listOf(
            "import \"java.io.F|", "import 'java.io.F|'", "import F 'java.io.F'|",
            "import \"java.util.Date\", 'java.io.F|'", "import(\"java.io.F\")|",
            "bindClass 'java.io.F|", "local F = bindClass(\"java.io.F|",
            "local F = luajava.bindClass(\"java.io.F|\")", "luajava.bindClass('java.io.F'|)",
            "luajava.bindClass('java.io.F' )|", "local bindClass=luajava.bindClass; bindClass 'java.io.F|'"
        )) {
            val source = "-- 中文😀\r\n$code"
            val list = paths(source)
            assertEquals(code, listOf("java.io.File", "java.io.FileInputStream"), labels(list))
            assertTrue(list["java"].toboolean())
            val start = source.indexOf("java.io.F")
            assertEquals(start, list["start"].checkint())
            assertEquals(start + "java.io.F".length, list["finish"].checkint())
            val row = list[1]
            assertEquals("class", row["kind"].checkjstring())
            assertEquals("java.io.File", row["insert"].checkjstring())
            assertEquals(source.indexOf('|') + 3, start + row["caret"].checkint())
        }
    }

    @Test fun qualifiedReadsAndExplicitShortNamesKeepDistinctPaths() {
        val android = listOf("android.widget.TextClock", "android.widget.TextView")
        assertEquals(android, labels(paths("import \"android.widget.Te|\"")))
        assertEquals(android, labels(paths("local label = android.widget.te|")))
        assertEquals(android, labels(paths("android.widget.|")))
        val dates = listOf("java.sql.Date", "java.util.Date")
        assertEquals(dates, labels(paths("import 'Date|'")))
        assertEquals(dates, labels(paths("luajava.bindClass('da|')")))
        assertTrue(paths("Date|").isnil())
    }

    @Test fun classPathsRejectOrdinaryTextCommentsDynamicArgumentsAndShadowedNames() {
        for (code in listOf(
            "local s='java.io.F|'", "print('java.io.F|')", "require 'java.io.F|'",
            "-- import 'java.io.F|'", "--[=[ luajava.bindClass('java.io.F|') ]=]",
            "local s=[=[import 'java.io.F|']=]", "local s=\"bindClass 'java.io.F|'\"",
            "other.import 'java.io.F|'", "obj.bindClass('java.io.F|')", "obj.luajava.bindClass('java.io.F|')",
            "luajava:bindClass('java.io.F|')", "bindClass(a, 'java.io.F|')",
            "bindClass('java.io.F|'..suffix)", "import 'java.io.F|' .. suffix", "import 'java.io.F|ile'",
            "local bindClass=print; bindClass('java.io.F|')", "local luajava={}; luajava.bindClass('java.io.F|')",
            "luajava.bindClass=f; luajava.bindClass('java.io.F|')", "java.io.F|ile", "obj:java.io.F|",
            "local java={}; java.io.F|", "java.io.F|.next", "-- java.io.F|", "import 'invalid.|'"
        )) assertTrue(code, paths(code).isnil())
    }

    @Test fun classIndexAndQueryAreBoundedAndPublishedOnce() {
        val index = LuaVocabulary().addClasses(List(100) { "pkg.Name$it" })
        assertTrue(paths("pkg.Na|", index).isnil())
        index.publish()
        index.addClasses(listOf("other.Name"))
        assertTrue(paths("other.Na|", index).isnil())
        assertEquals(100, paths("pkg.Na|", index).length())
        assertEquals(100, paths("import 'Na|'", index).length())
        assertTrue(paths("import 'java.io.F|'" + " ".repeat(128 * 1024)).isnil())
        assertTrue(paths("import 'java.io.F|'" + " a".repeat(12_001)).isnil())
    }
}
