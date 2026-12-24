package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NativePropertyReadTest {
    @get:Rule val temp = TemporaryFolder()
    private val engine = NativeCompletion()
    private val root by lazy { temp.root.canonicalFile }
    private val file by lazy { temp.newFile("main.lua").canonicalFile }
    private val config by lazy { temp.newFile("nelua.json").apply {
        writeText("""{"appName":"Read","packageName":"org.test.read","trustedJava":true,"experimentalSyncUi":true}""")
    } }

    private fun rows(text: String) = engine.query(root.path, file.path, text.replace("|", ""), text.indexOf('|'))
        ?.rows.orEmpty().map { it.label }

    @Test fun nativeGetterChainsUseRealMembersAndRespectScope() {
        assertTrue(config.exists())
        assertTrue("intent" in rows("return activity.inte|"))
        assertTrue("getScheme()" in rows("return activity.intent.data.getSch|"))
        assertTrue("getAction()" in rows("local i = activity.intent\nreturn i:getAct|"))
        assertFalse("intent" in rows("return activity:inte|"))
        assertFalse("getAction()" in rows("local activity = {}\nreturn activity.intent.getAct|"))
        assertFalse("getAction()" in rows("local i=activity.intent\ni={}\nreturn i.getAct|"))
        assertFalse("empty" in rows("import 'java.util.HashMap' as H\nreturn H().emp|"))
        config.writeText(config.readText().replace("experimentalSyncUi", "off"))
        assertFalse("intent" in rows("return activity.inte|"))
    }

    @Test fun readAndWriteNavigateSeparatelyAndUncertainReadsStayDynamic() {
        assertTrue(config.exists())
        val bean = temp.newFolder("java", "demo").resolve("Bean.java")
        val java = """package demo;
            public class Bean {
                public java.io.File getPath() { return null; }
                public java.io.File getPath(int i) { return null; }
                public void setPath(java.io.File path) {}
                public boolean isPath() { return false; }
                public int getLocked(int i) { return i; }
                public java.io.File isLocked() { return null; }
                public int field;
                public java.io.File getField() { return null; }
                public void name() {}
                public java.io.File getName() { return null; }
                public static int hidden;
                public java.io.File getHidden() { return null; }
                public java.lang.StringBuilder getLabel() { return null; }
                public java.io.File getOnly() { return null; }
            }""".trimIndent()
        bean.writeText(java)
        val head = "import 'demo.Bean' as Bean\nlocal b=Bean()\n"
        fun target(body: String): JavaDefinition? {
            val text = head + body
            return engine.api.definition(root, SourceSnapshot(file.path, 1, text), text.lastIndexOf("b.") + 2, emptyMap())
        }
        val read = requireNotNull(target("return b.path"))
        assertEquals(java.indexOf("getPath()"), read.source?.offset)
        assertFalse(read.validate(mapOf(bean to "\n$java")))
        assertEquals(java.indexOf("setPath("), target("b.path=nil")?.source?.offset)
        assertEquals(java.indexOf("field;"), target("return b.field")?.source?.offset)
        assertNull(target("b.only=nil"))
        assertNull(target("b.only, b.only = nil, nil"))
        assertTrue("getName()" in rows(head + "return b.path.getNa|"))
        assertTrue("only" in rows(head + "return b.onl|"))
        for (key in listOf("locked", "field", "name", "hidden"))
            assertFalse(key, "getName()" in rows(head + "return b.$key.getNa|"))
        assertFalse(rows(head + "return b.label.app|").any { it.startsWith("append(") })
        assertFalse("getName()" in rows(head + "return Bean.path.getNa|"))
    }
}
