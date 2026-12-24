package com.nekolaska.editor

import com.nekolaska.language.NeLuaSource
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NativeBridgeInferenceTest {
    @get:Rule val temp = TemporaryFolder()
    private val engine = NativeCompletion()

    @Test fun nativeListFixtureUsesTheSameProjectAndLiveAdvice() {
        val root = java.io.File("../../tests/runtime/pipeline/ProbeL4").canonicalFile
        val file = root.resolve("main.lua")
        val original = file.readText()
        val context = EditorChecks.Project(root, emptyMap())
        for (bad in listOf(false, true)) {
            val code = if (bad) original.replace("detail.text = ok", "detail.text = false") else original
            val live = EditorChecks.inspect(code, NeLuaSource.analyze(code), context, file.path)
                .filter { "Java 重载" in it.message }
            val project = NeLuaProject.snapshot(root, file, code, includeAdvice = true, direct = true)
            assertTrue(project.report, project.sources.isNotEmpty())
            assertEquals(live.toString(), if (bad) 1 else 0, live.size)
            assertEquals(project.report, live.size, project.report.lines().count { "Java 重载" in it })
            if (bad) {
                assertEquals(code.indexOf("false"), live.single().start)
                assertTrue(project.report, live.single().message in project.report)
            }
        }
    }

    @Test fun propertyDefinitionUsesTheSameOverloadAndRejectsStaleDrafts() {
        val root = temp.root.canonicalFile
        val file = temp.newFile("main.lua").canonicalFile
        val widget = temp.newFolder("java", "demo").canonicalFile.resolve("Widget.java")
        val java = """package demo;
            public class Widget {
                public Widget() {}
                public void setText(int id) {}
                public void setText(java.lang.CharSequence text) {}
                public int count;
                public void setCount(String name) {}
            }
        """.trimIndent()
        widget.writeText(java)
        fun target(key: String, value: String): JavaDefinition {
            val code = "import 'demo.Widget' as W\nlocal w=W()\nw.$key = $value"
            val doc = SourceSnapshot(file.path, 1, code)
            return requireNotNull(engine.api.definition(root, doc, code.indexOf("w.$key") + 2, emptyMap()))
        }
        val text = target("text", "'42'")
        assertEquals(java.indexOf("setText(java"), text.source?.offset)
        assertFalse(text.validate(mapOf(widget to "\n$java")))
        assertEquals(java.indexOf("setText(int"), target("text", "42").source?.offset)
        assertNull(target("text", "dynamic()").source)
        assertNotNull(target("text", "false").mismatch)
        assertEquals(java.indexOf("count;"), target("count", "1").source?.offset)
    }

    @Test fun signatureRankingUsesTheLiteralTagAndValue() {
        fun labels(arg: String): List<String> {
            val text = "import 'java.lang.Math' as M\nreturn M.max($arg, )"
            return engine.query("", "main.lua", text, text.lastIndexOf(')'))!!.rows.map { it.label }
        }
        for ((literal, first) in listOf("3" to "int", "-2147483648" to "int", "0x100000000" to "long",
                "0xffffffffffffffff" to "int", "3.0" to "float", "-1.5" to "float", "1e-1" to "double",
                "16777217.0" to "double")) {
            val rows = labels(literal)
            assertEquals(literal, "max($first, $first)", rows.first())
            assertEquals(4, rows.size)
        }
    }

    @Test fun hexRangeAppliesToExplicitCallsAndPropertyWrites() {
        val head = "import 'android.widget.TextView' as Label\nlocal label=Label(activity)\n"
        for (body in listOf("label.text = false", "label:setText(false)", "label.text = 0x100000000",
                "label.setText(0x100000000)")) {
            val code = head + body
            val warning = EditorChecks.inspect(code, NeLuaSource.analyze(code)).single { "Java 重载" in it.message }
            assertEquals(code, code.lastIndexOf(if ("false" in body) "false" else "0x"), warning.start)
        }
        for (body in listOf("label.text='3'", "label.text=0x104000a", "label.text=unknown()", "label.text=nil",
                "label.enabled=1", "label.text=0.1", "local label={} label.text=false", "label.extra=false")) {
            val code = head + body
            assertFalse(body, EditorChecks.inspect(code, NeLuaSource.analyze(code)).any { "Java 重载" in it.message })
        }
    }

    @Test fun shorthandListenersUseTheirInterfaceParameterTypesOnlyOnNativePages() {
        val root = temp.root.canonicalFile
        val file = temp.newFile("main.lua")
        val config = temp.newFile("nelua.json")
        config.writeText("""{"appName":"L4","packageName":"org.example.l4","trustedJava":true,"experimentalSyncUi":true}""")
        fun has(body: String, label: String): Boolean {
            val code = "import 'android.widget.Button' as Button\nlocal b=Button(activity)\n$body"
            return engine.query(root.path, file.path, code.replace("|", ""), code.indexOf('|'))?.rows.orEmpty()
                .any { it.label.startsWith(label) }
        }
        val click = "b.onClick=function(v) return v.setEn| end"
        assertTrue(has(click, "setEnabled("))
        assertTrue(has("b.onTouch={onTouch=function(v,e) return e.getAct| end}", "getAction("))
        assertFalse(has("b.onTouch={other=function(v,e) return e.getAct| end}", "getAction("))
        assertFalse(has("local b={} $click", "setEnabled("))
        assertFalse(has("b.onClick=function(v) local v={} return v.setEn| end", "setEnabled("))
        config.writeText(config.readText().replace("experimentalSyncUi", "off"))
        assertFalse(has(click, "setEnabled("))
    }
}
