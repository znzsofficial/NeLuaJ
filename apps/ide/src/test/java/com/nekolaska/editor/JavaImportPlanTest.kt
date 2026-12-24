package com.nekolaska.editor

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class JavaImportPlanTest {
    @get:Rule val temp = TemporaryFolder()
    private val main by lazy { temp.newFile("main.lua").canonicalFile }
    private val config by lazy { temp.newFile("nelua.json").canonicalFile.apply {
        writeText("""{"appName":"Test","packageName":"org.demo","runtime":"lite"}""")
    } }
    private val api = NativeCompletion(listOf("java.sql.Date", "java.util.Date", "java.util.DateExtra",
        "android.widget.TextView")).api

    private fun plan(source: String, drafts: Map<File, String> = emptyMap()): JavaImportPlan {
        val at = source.indexOf('|')
        return JavaImportPlan.find(api, config.parent!!, main.path, source.replace("|", ""), at, at, drafts)
    }

    @Test fun browserShowsUnsavedSourceWithoutPollutingPlatformIndexAndRequiresExplicitChoice() {
        val file = temp.newFolder("java", "demo").resolve("Date.java").canonicalFile
        file.writeText("package demo; public class Date { public int old; }")
        val drafts = mapOf(file to """package demo; public class Date {
            public int size(String... names) { return 0; }
            public void parse(java.util.Date d) {}
            public void parse(java.sql.Date d) {}
        }""")
        val project = api.forProject(config.parentFile!!, main, drafts)
        assertEquals(listOf("demo.Date"), project.classes("", null).map { it.name })
        assertTrue(api.classes("", null).isEmpty())
        assertNull(project.unique("Date", project.classes("Date", null)))
        val local = project.classes("demo.Date", null).single()
        assertEquals("工程源码", local.origin)
        assertEquals(listOf("实例  size(String...) : int"), project.signatures(local, null, "size"))
        assertEquals(listOf("实例  parse(java.sql.Date) : void"), project.signatures(local, null, "java.sql.Date"))
        assertEquals(2, project.signatures(local, null, "parse").size)
        assertTrue(project.signatures(local, null, "old").isEmpty())
        val text = "-- note\r\nreturn 1"
        val plan = JavaImportPlan.find(project, config.parent!!, main.path, text, 0, 0, drafts, local)
        assertEquals(text.indexOf("return"), plan.offset)
        assertEquals("import \"demo.Date\"\r\n", plan.insertion(local.name, drafts))
        assertNull(plan.insertion(local.name, emptyMap()))
        assertNull(plan.insertion("java.sql.Date", drafts))
        for (source in listOf("local Date = {}", "Date = 42", "import 'demo.Date' as Alias", "import 'java.sql.Date'")) {
            assertThrows(IllegalArgumentException::class.java) {
                JavaImportPlan.find(project, config.parent!!, main.path, source, 0, 0, drafts, local)
            }
        }
        val disk = api.forProject(config.parentFile!!, main, emptyMap())
        assertTrue(disk.signatures(local, null, "old").isNotEmpty())
        file.writeText("package demo; public class Date { }")
        assertFalse(disk.validate(local))
    }

    @Test fun uniqueInsertionIsOneReversibleEditAndSameNameStillRequiresAChoice() {
        val marked = "-- 中文\nlocal v = Text|View(activity)\nreturn v"
        val original = marked.replace("|", "")
        val choice = plan(marked)
        val added = requireNotNull(choice.insertion(choice.candidates.single(), emptyMap()))
        val edited = original.replaceRange(choice.offset, choice.offset, added)
        val caret = marked.indexOf('|')
        assertEquals(original.substring(caret), edited.substring(caret + added.length))
        assertEquals(original, edited.removeRange(choice.offset, choice.offset + added.length))
        assertNull(plan("return Da|te()").candidates.singleOrNull())
    }

    @Test fun importsOnlyExactNamesAtTheModuleHeaderAndPreservesLineEndings() {
        val header = "--[[ 中文😀\r\n header ]]\r\n"
        val tail = "import 'android.widget.TextView' as Label\r\nreturn Da|te()"
        val choice = plan(header + tail)
        assertEquals(header.length, choice.offset)
        assertEquals(listOf("java.sql.Date", "java.util.Date"), choice.candidates)
        assertEquals("import \"java.util.Date\"\r\n", choice.insertion("java.util.Date", emptyMap()))
        assertNull(choice.insertion("java.util.DateExtra", emptyMap()))
        assertEquals(listOf("java.sql.Date"),
            plan("import 'java.util.Date' as JavaDate\nreturn Da|te()").candidates)
    }

    @Test fun rejectsExistingBindingsFieldsWritesAndMalformedSources() {
        for (source in listOf("local Date = {}\nreturn Da|te", "return x.Da|te", "return 'Da|te'",
            "import 'java.util.Date'\nreturn Da|te()", "import 'java.sql.Date' as Date\nreturn Da|te()",
            "function f(Date) return Da|te end", "Date = 4\nreturn Da|te", "return Da|te(",
            "return Da|", "return {Da|te = 1}", "import 'android.widget.TextView' as View\nreturn Text|View")) {
            try {
                plan(source)
                fail(source)
            } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun respectsRuntimeDraftAndInvalidatesOnProjectChanges() {
        val source = "return MaterialBut|ton"
        val draft = mapOf(config to config.readText().replace("lite", "material"))
        val choice = plan(source, draft)
        val name = choice.candidates.single()
        assertEquals("com.google.android.material.button.MaterialButton", name)
        assertNotNull(choice.insertion(name, draft))
        assertNull(choice.insertion(name, emptyMap()))
        assertTrue(runCatching { plan(source) }.isFailure)
        val java = temp.newFolder("java", "demo").resolve("Greeting.java")
        java.writeText("package demo; public class Greeting {}")
        val local = plan("return Gre|eting()")
        assertEquals("demo.Greeting", local.candidates.single())
        assertNotNull(local.insertion("demo.Greeting", emptyMap()))
        assertTrue(java.delete())
        assertNull(local.insertion("demo.Greeting", emptyMap()))
    }
}
