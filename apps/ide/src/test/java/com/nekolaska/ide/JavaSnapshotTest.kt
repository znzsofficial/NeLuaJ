package com.nekolaska.ide

import com.nekolaska.editor.NeLuaProject
import com.nekolaska.editor.NeLuaRun
import com.nekolaska.language.RunSnapshot
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class JavaSnapshotTest {
    @get:Rule val temp = TemporaryFolder()
    private val config = """{"appName":"Demo","packageName":"org.demo","trustedJava":true}"""
    private val path = "java/demo/Greeting.java"
    private val draft = "package demo;\r\nclass Greeting { int value = 2; }"

    @Test fun javaSnapshotCountAndByteLimitsAreIndependent() {
        val sources = linkedMapOf("main.lua" to "return 1")
        repeat(RunSnapshot.JAVA_FILES) { sources["java/demo/Item$it.java"] = " ".repeat(RunSnapshot.TOTAL_JAVA / RunSnapshot.JAVA_FILES) }
        fun roundTrip() = ByteArrayOutputStream().use { out ->
            RunSnapshot.write(out, sources)
            RunSnapshot.read(out.toByteArray().inputStream()).size
        }
        assertEquals(129, roundTrip())
        sources["java/demo/Item0.java"] = sources.getValue("java/demo/Item0.java") + "x"
        assertThrows(IOException::class.java) { roundTrip() }
        sources["java/demo/Item0.java"] = " "
        sources["java/demo/Extra.java"] = " "
        assertThrows(IOException::class.java) { roundTrip() }
    }

    @Test fun draftsAreFrozenWithConfigButNeverBecomeResources() {
        val main = temp.newFile("main.lua").apply { writeText("return 1") }
        val json = temp.newFile("nelua.json").apply { writeText(config.replace("true", "false")) }
        val file = temp.newFolder("java", "demo").resolve("Greeting.java")
        file.writeText(draft.replace("2", "1"))
        val data = NeLuaProject.snapshot(temp.root, main, main.readText(), direct = true,
            overlays = mapOf(file to draft, json to config))
        assertEquals(data.report, draft, data.sources[path])
        assertFalse(path in data.assets)
        val out = ByteArrayOutputStream()
        RunSnapshot.write(out, data.sources, data.assets)
        val sources = RunSnapshot.read(out.toByteArray().inputStream())
        assertEquals(draft, sources.getValue(path).decodeToString())
        assertNotEquals(draft, file.readText())
        val denied = NeLuaProject.snapshot(temp.root, file, draft, direct = true)
        assertTrue(denied.sources.isEmpty() && "trustedJava" in denied.report)
        val conflict = NeLuaProject.snapshot(temp.root, main, main.readText(), direct = true,
            overlays = mapOf(json to config), beforeVerify = { file.writeText(draft) })
        assertTrue(conflict.sources.isEmpty() && "改变" in conflict.report)
    }

    @Test fun diagnosticRequiresTheExactJavaDraftAndValidUtf16Position() {
        val file = temp.newFolder("java", "demo").resolve("Greeting.java")
        file.writeText(draft)
        temp.newFile("main.lua").writeText("return 1")
        temp.newFile("nelua.json").writeText(config)
        val text = "package demo;\r\n/*😀*/class Greeting {}"
        val plan = NeLuaRun.prepareDirect(temp.newFolder("cache").path, temp.root.path, file.path, text, false)
        val hit = requireNotNull(plan.locate("$path:2:7: syntax"))
        assertEquals(7, hit.column)
        val problem = IllegalStateException("main.lua:1: failed").apply {
            stackTrace = arrayOf(StackTraceElement("demo.Greeting", "run", "Greeting.java", 2))
        }
        val diagnostic = com.nekolaska.language.RunDiagnostic.from(problem)
        assertNull(plan.locateDiagnostic(diagnostic, 3, 4))
        val runtime = requireNotNull(plan.locateDiagnostic(diagnostic, 3, 3))
        assertEquals(file.path, runtime.path)
        assertEquals(2, runtime.line)
        assertTrue(locationMatches(runtime, text, true, ""))
        assertFalse(locationMatches(runtime, draft, true, ""))
        assertTrue(locationMatches(hit, text, true, ""))
        assertFalse(locationMatches(hit, draft, true, ""))
        assertEquals(text.indexOf("class"), diagnosticOffset(text, hit.line, hit.column))
        assertNull(diagnosticOffset(text, 2, 4))
        assertNull(diagnosticOffset(text, 1, 99))
        assertNull(plan.locate("$path:3:1: invalid"))
    }

    @Test fun javaPathsLimitsAndGeneratedClassInventoryAreReserved() {
        assertFalse(RunSnapshot.asset("assets/nelua.classes"))
        assertFalse(RunSnapshot.asset("assets/NeLua.CLASSES"))
        for (name in listOf("java/Main.java", "java/../a/B.java", "java/a/B.class", "java/a/b.java/Bad.java"))
            assertThrows(IOException::class.java) {
                RunSnapshot.write(ByteArrayOutputStream(), mapOf("main.lua" to "", name to ""))
            }
        assertThrows(IOException::class.java) {
            RunSnapshot.write(ByteArrayOutputStream(), mapOf("main.lua" to "", path to "a".repeat(RunSnapshot.JAVA_FILE_BYTES + 1)))
        }
    }
}
