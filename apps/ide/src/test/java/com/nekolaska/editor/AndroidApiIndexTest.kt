package com.nekolaska.editor

import com.nekolaska.layout.RuntimeProfile
import org.junit.Assert.*
import org.junit.Test

class AndroidApiIndexTest {
    @Test fun browsingIsIndependentOfCompletionLimitsAndFindsNestedTypes() {
        val names = (1..350).map { "android.demo.Named$it" } + "android.view.View\$OnClickListener"
        val index = NativeCompletion(names).api
        assertEquals(350, index.classes("android.demo.", null).size)
        assertEquals("android.view.View\$OnClickListener", index.classes("clicklistener", null).single().name)
        assertEquals("android.view.View\$OnClickListener", index.classes("View.OnClickListener", null).single().name)
    }

    private val api = NativeCompletion(listOf("java.util.Date", "java.sql.Date", "java.lang.String",
        "com.nekolaska.ide.EditorActivity")).api

    @Test fun sameNameRetainsBothPackagesAndMissingDependencyIsExplicit() {
        assertEquals(setOf("java.util.Date", "java.sql.Date"), api.classes("Date", RuntimeProfile.LITE).map { it.name }.toSet())
        assertTrue(api.classes("EditorActivity", null).isEmpty())
        val button = api.classes("MaterialButton", RuntimeProfile.LITE).first()
        assertEquals(RuntimeProfile.MATERIAL, button.minimum)
        assertTrue(button.label(RuntimeProfile.LITE).contains("需要 material"))
        assertTrue(api.signatures(button, RuntimeProfile.LITE, "").isEmpty())
        assertEquals(button.name, button.label(RuntimeProfile.MATERIAL))
    }

    @Test fun overloadsAreBrowsableAndFilteredWithoutInvokingMethods() {
        val string = api.classes("java.lang.String", null).single()
        val rows = api.signatures(string, null, "SUBSTRING")
        assertTrue(rows.contains("实例  substring(int) : String"))
        assertTrue(rows.contains("实例  substring(int, int) : String"))
        assertTrue(rows.none { "valueOf" in it })
    }

    @Test fun onlyAnUnambiguousExactClassOpensDirectly() {
        fun direct(query: String) = api.unique(query, api.classes(query, RuntimeProfile.LITE))?.name
        assertNull(direct("Date"))
        assertNull(direct("Strin"))
        assertEquals("java.sql.Date", direct("java.sql.Date"))
        assertEquals("java.lang.String", direct("String"))
        assertTrue(direct("MaterialButton")!!.endsWith(".MaterialButton"))
    }

    @Test fun lookupIsBoundedAndRespectsUtf16Selection() {
        val text = "-- 😀\nlocal t = android.widget.TextView(activity)"
        val start = text.indexOf("android")
        val end = text.indexOf('(')
        assertEquals("android.widget.TextView", AndroidApiIndex.term(text, start, end))
        assertEquals("TextView", AndroidApiIndex.term(text, end - 3, end - 3))
        assertEquals("TextView", AndroidApiIndex.term(text, end, end))
        assertEquals("", AndroidApiIndex.term(text, start, text.length))
        assertEquals("", AndroidApiIndex.term("x".repeat(300), 5, 5))
        assertEquals("", AndroidApiIndex.term(text, -1, end))
    }
}
