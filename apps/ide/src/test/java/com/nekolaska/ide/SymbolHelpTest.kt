package com.nekolaska.ide

import com.nekolaska.editor.NativeCompletion
import com.nekolaska.editor.SourceSnapshot
import com.nekolaska.editor.EditorChecks
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.Assert.*
import org.junit.Test

class SymbolHelpTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun javaHelpUsesResolvedOverloadsAndRechecksDrafts() {
        val root = temp.root.canonicalFile
        val main = temp.newFile("main.lua").canonicalFile
        val file = temp.newFolder("java", "demo").canonicalFile.resolve("Api.java")
        file.writeText("package demo; public class Api {}")
        val source = "package demo; public class Api { public static int lookup(int x) {return x;} " +
            "public static boolean lookup(java.lang.String s) {return true;} }"
        val drafts = mapOf(file to source)
        val parses = mutableListOf<Boolean>()
        fun doc(arg: String) = SourceSnapshot(main.path, 1,
            "import 'demo.Api' as A\nreturn function(x) return A.lookup($arg) end") { parses.add(it) }
        fun card(input: SourceSnapshot) = requireNotNull(SymbolHelp.lookup(engine, root.path, main.path,
            input.source, input.source.indexOf("lookup") + 2, drafts, input))
        val input = doc("1")
        val help = card(input)
        assertEquals("demo.Api", help.apiTerm)
        assertEquals("lookup(int)", help.rows.single().label)
        assertFalse(help.rows.single().selectable)
        val hit = requireNotNull(help.definition)
        assertEquals(source.indexOf("lookup(int"), hit.source?.offset)
        assertTrue(hit.validate(drafts + (main to input.source)))
        assertFalse(hit.validate(mapOf(file to "\n$source")))
        assertEquals(help.apiTerm, card(input).apiTerm)
        assertEquals(listOf(false), parses)
        val ambiguous = card(doc("x"))
        assertEquals(2, ambiguous.rows.size)
        assertNull(ambiguous.definition?.source)
        val bad = doc("false")
        val invalid = card(bad)
        val reason = requireNotNull(invalid.definition?.mismatch)
        assertTrue(EditorChecks.project(root, main, bad.source, drafts, bad.analysis).any { reason in it.message })
        assertNull(invalid.definition?.source)
    }
    private val engine = NativeCompletion()
    private fun help(code: String) = SymbolHelp.lookup(engine, "", "main.lua",
        code.replace("|", ""), code.indexOf('|'), emptyMap())

    @Test fun fallbackKeepsTheSearchTermAndDisplaysAnOfflineExcerpt() {
        val book = HelpBook {
            """{"version":1,"chapters":[{"anchor":"","title":"帮助","blocks":[
                {"type":"text","runs":[{"text":"TextView 设置标题"}]}
            ]}]}"""
        }
        val match = SymbolHelp.reference("TextView", book)
        assertEquals("TextView", match.apiTerm)
        assertTrue("设置标题" in match.excerpt.orEmpty())
        assertTrue("Android API" in SymbolHelp.reference("UnknownWidget", book).excerpt.orEmpty())
        assertTrue("光标" in SymbolHelp.reference("", book).excerpt.orEmpty())
        assertEquals("android.widget.TextView", SymbolHelp("label", listOf(
            NativeCompletion.Row("label", "local", "第 1 行声明", valueType = "android.widget.TextView"))).apiTerm)
    }

    @Test fun methodNameIsNotMistakenForFirstLocalArgument() {
        val card = help("local x = {}\nreturn json.en|code(x)")!!
        assertEquals("json.encode", card.term)
        assertEquals("value", card.rows.single().active)
        assertTrue("nil" in card.rows.single().detail)
        assertNull(help("local json = {}\nreturn json.en|code(x)"))
        assertNull(help("-- json.en|code(x)"))
    }

    @Test fun nestedArgumentAndInsertOverloadsArePreserved() {
        val last = help("ui.progress('bar', math.max(1, 2), |)")!!
        assertEquals("max", last.rows.single().active)
        assertEquals(listOf("value", "position"), help("table.insert(items, |)")!!.rows.map { it.active })
        assertEquals("value", help("table.insert(items, 2, |)")!!.rows.single().active)
    }

    @Test fun emptyCallAndTypedSymbol() {
        val empty = help("return json.ar|ray()")!!.rows.single()
        assertNull(empty.active)
        assertEquals("array()", empty.label)
        assertFalse(empty.selectable)
        val local = help("local count: Int = 1\nreturn co|unt")!!.rows.single()
        assertEquals("Int", local.valueType)
        assertEquals(1, local.line)
    }
}
