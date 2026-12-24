package com.nekolaska.editor

import com.nekolaska.language.NeLuaSource
import com.nekolaska.layout.LayoutSpec
import org.junit.Assert.*
import org.junit.Test

class LayoutAssistanceTest {
    private val header = "--!nelua\r\n-- 😀\r\nreturn "
    @Test fun tapsReplaceWholeTokensAndPreserveQuotesAndRevision() {
        val engine = NativeCompletion()
        val path = "/p/res/layout/screen.lua"
        fun apply(body: String, label: String, tap: Boolean = true): String {
            val input = header + body
            val caret = input.indexOf('|')
            val text = input.replace("|", "")
            val result = checkNotNull(engine.query("", path, text, caret, tap, 4))
            assertEquals(tap, result.tapReplacement)
            val row = result.rows.single { it.label == label }
            assertNull(result.replacementPlan(row, path, text, caret, 5))
            val edit = checkNotNull(result.replacementPlan(row, path, text, caret, 4))
            return text.replaceRange(edit.start, edit.end, edit.text).removePrefix(header)
        }
        assertEquals("{'Image',scale='crop'}", apply("{'Image',scale='f|it'}", "crop"))
        assertEquals("{'Button',enabled=false}", apply("{'Button',enabled=tr|ue}", "false"))
        assertEquals("{'Text',textColor='#112233'}", apply("{'Text',textCol|our='#112233'}", "textColor"))
        assertEquals("{'Text',textSize = 22}", apply("{'Text',tex|tS = 22}", "textSize"))
        assertEquals("{'PhotoView'}", apply("{'Pho|}", "PhotoView", false))
        assertEquals("{'Column',{'Text',width='wrap'}}",
            apply("{'Column',{'Text',width='wr|'}}", "wrap", false))
    }

    @Test fun widgetChoicesRespectChildrenAndRejectDynamicValues() {
        fun rows(body: String): List<String> {
            val input = header + body
            return LayoutAssistance.choices(input.replace("|", ""), input.indexOf('|'), true).map { it.label }
        }
        assertEquals(listOf("Column"), rows("{'R|ow',{'Text',weight=1}}"))
        assertTrue(rows("{'But|ton',text=get()}").isEmpty())
        assertTrue(rows("{'Image',scale=compute('f|it')}").isEmpty())
        assertTrue(rows("{'Text',text='tr|ue'}").isEmpty())
        assertTrue(rows("{'Text',id='fo|o'}").isEmpty())
    }

    private fun keys(body: String): List<String> {
        val code = header + body
        val result = EditorCompletion.complete(code.replace("|", ""), code.indexOf('|'))
        return result?.rows.orEmpty().map { it.insert!! }
    }

    @Test fun suggestionsUseParentAndSkipWrittenAttributes() {
        assertEquals(listOf("gap = "), keys("{'Row',ga|}"))
        assertTrue(keys("{'Box',ga|}").isEmpty())
        assertTrue(keys("{'Column',gap=4,ga|}").isEmpty())
        assertEquals(listOf("weight = "), keys("{'Row',{'Text',we|}}"))
        assertTrue(keys("{'Box',{'Text',we|}}").isEmpty())
        assertEquals(listOf("textSize"), keys("{'Button',textS|=18}"))
        assertTrue(keys("{'Button',ba|}").isEmpty())
        assertTrue(keys("{'Column',padding=get(),ga|}").isEmpty())
        assertTrue(keys("{'Text',{'Text',te|}}").isEmpty())
        assertTrue(keys("{'Button',wi|}").isEmpty())
        assertEquals(listOf("padding = "), keys("{'Column',pad|"))
    }

    @Test fun diagnosticsStayInLayoutFilesAndFixOnlyTheKey() {
        val source = header + "{'Box',{'Text',id='x',textColour='#123456',weight=1},{'Text',id='x',textSize=0}}"
        val ast = NeLuaSource.analyze(source).parsed
        assertTrue(LayoutAssistance.inspect("/p/src/data.lua", ast).isEmpty())
        val issues = LayoutAssistance.inspect("/p/res/layout/main.lua", ast)
        assertEquals(4, issues.size)
        val fix = issues.single { it.replacement != null }
        assertEquals("textColour", source.substring(fix.start, fix.end))
        assertEquals("textColor", fix.replacement)
        assertTrue(issues.any { it.message.contains("重复") })
        val conflict = header + "{'Text',textColor='#123456',textColour='#123456'}"
        assertNull(LayoutAssistance.inspect("res/layout/main.lua", NeLuaSource.analyze(conflict).parsed).single().replacement)
    }

    @Test fun resourceHintsUseTheFieldTypeAndUtf16Prefix() {
        val names = setOf("@string/title", "@color/primary", "@color/other", "@drawable/logo", "@dimen/space",
            "?color/primary", "@style/Heading")
        fun rows(body: String): List<String> {
            val text = header + body
            val caret = text.indexOf('|')
            val hint = LayoutAssistance.resources(text.replace("|", ""), caret) { names } ?: return emptyList()
            assertEquals(text.indexOfAny(charArrayOf('@', '?')), hint.start)
            return hint.rows.map { it.insert!! }
        }
        assertEquals(listOf("@color/primary"), rows("{'Text',textColor='@color/pr|'}"))
        assertEquals(listOf("?color/primary"), rows("{'Text',textColor='?co|'}"))
        assertEquals(listOf("@style/Heading"), rows("{'Text',style='@st|'}"))
        assertEquals(listOf("@string/title"), rows("{'Column',{'Text',text='@|'}}"))
        assertEquals(listOf("@drawable/logo'"), rows("{'Image',src='@drawable/|}"))
        assertEquals(listOf("@dimen/space"), rows("{'Row',gap='@d|'}"))
        assertTrue(rows("{'Text',text='@@|'}").isEmpty())
        assertTrue(rows("{'Text',text='@|title'}").isEmpty())
        assertTrue(rows("{'Text',text=get('@|')}").isEmpty())
        assertTrue(rows("{'Image',text='@|'}").isEmpty())
        assertTrue(rows("{'Text',text='@color/|'}").isEmpty())
    }

    @Test fun diagnosticsAcceptResourceReferencesAndRejectTypeConfusion() {
        val text = header + "{'Text',text='@color/title',textColor='@color/primary',textSize='@dimen/title'}"
        val issue = LayoutAssistance.inspect("res/layout/main.lua", NeLuaSource.analyze(text).parsed).single()
        assertEquals("'@color/title'", text.substring(issue.start, issue.end))
        assertTrue(issue.message.contains("@string/"))
    }

    @Test fun everyCandidateIsAcceptedByTheRuntimeSchema() {
        val examples = mapOf("gap" to 0, "padding" to 512, "id" to "sample", "width" to "match",
            "height" to 4096, "weight" to 100, "bold" to true, "textSize" to 128, "text" to "Hi",
            "textColor" to "#abcdef", "background" to "#ff123456", "hint" to "Name",
            "singleLine" to false, "enabled" to true, "checked" to true, "description" to "Icon",
            "src" to "assets/icon.png", "scale" to "crop", "style" to "@style/Default")
        val catalog = com.nekolaska.layout.ResourceCatalog.parse(mapOf("res/values/styles.json" to
            """{"Default.padding":"4"}""".toByteArray()))
        val resources = LayoutSpec.Resources(catalog, "", false)
        assertEquals(LayoutSpec.Property.values().map { it.name }.toSet(), examples.keys)
        for (kind in LayoutSpec.Kind.values()) {
            for (parent in listOf(null, "Row", "Column", "Box")) {
                val node = "{'$kind',|}"
                val names = keys(if (parent == null) node else "{'$parent',$node}").map { it.substringBefore(' ') }
                for ((key, value) in examples) {
                    val item = mapOf<Any, Any>(1 to kind.name, key to value)
                    val root = if (parent == null) item else mapOf<Any, Any>(1 to parent, 2 to item)
                    assertEquals("$parent > $kind.$key", runCatching { LayoutSpec.parse(root, resources) }.isSuccess, key in names)
                }
            }
        }
    }
}
