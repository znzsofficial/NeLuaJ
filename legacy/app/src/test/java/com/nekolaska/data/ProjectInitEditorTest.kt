package com.nekolaska.data

import com.androlua.ProjectInitRuntime
import com.androlua.activity.LuaBytecodeCompiler
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.luaj.LuaTable
import org.luaj.LuaValue
import org.luaj.lib.jse.JsePlatform
import java.io.File

class ProjectInitEditorTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun comparisonOmitsDefaultsAndComputedFieldsButKeepsExplicitAliases() {
        val project = temporary.newFolder("dual-config")
        val init = project.resolve("init.lua")
        init.writeText("return { package_name='org.example.app' }")
        val partial = ProjectInitEditor.explicitMetadata(project.path).configValues()
        assertEquals("org.example.app", partial.get("package_name").tojstring())
        for (key in listOf("app_name", "ver_name", "ver_code")) assertTrue(partial.get(key).isnil())

        val source = "return { appname='Demo', package_name=dynamic(), version_name=1.20, version_code=7.0 }"
        init.writeText(source)
        val explicit = ProjectInitEditor.explicitMetadata(project.path).configValues()
        assertEquals("Demo", explicit.get("app_name").tojstring())
        assertTrue(explicit.get("package_name").isnil())
        assertEquals("1.20", explicit.get("ver_name").tojstring())
        assertEquals("7", explicit.get("ver_code").tojstring())
        assertEquals(source, init.readText())
    }

    @Test
    fun onlyTheChangedVersionIsWrittenAndTheResultRuns() {
        val project = temporary.newFolder("existing-project")
        val init = project.resolve("init.lua")
        val before = "\uFEFF" + """
            return {
              appname = 'Config Round Trip',
              package_name = 'dev.neluaj.config',
              version_name = 1.20, -- release note
              version_code = 7.0,
              target_sdk = 2.9e1,
              user_permission = {'internet', 'android.permission.INTERNET', 'android.permission.CAMERA'},
              custom_note = [[preserve me]],
            }
        """.trimIndent().replace("\n", "\r\n") + "\r\n"
        init.writeText(before)

        val globals = JsePlatform.standardGlobals()
        globals.set("projectPath", LuaValue.valueOf(project.path))
        val open = globals.load("""
            local config = luajava.kotlinObject('com.nekolaska.data.ProjectInitEditor')
            return config.open(projectPath)
        """.trimIndent()).call().checktable()
        val values = open.configValues()
        assertEquals("1.20", values.get("ver_name").tojstring())
        assertEquals(7, values.get("ver_code").toint())
        assertEquals(21, values.get("min_sdk").toint())
        assertEquals(29, values.get("target_sdk").toint())
        assertFalse(values.get("debug_mode").toboolean())
        val permissions = values.get("user_permission").checktable()
        assertEquals(listOf("INTERNET", "CAMERA"), (1..permissions.length()).map { permissions.get(it).tojstring() })

        globals.set("snapshot", open)
        val saved = globals.load("""
            local config = luajava.kotlinObject('com.nekolaska.data.ProjectInitEditor')
            snapshot.values.ver_name = '2.0-beta'
            return config.save(projectPath, snapshot.version, snapshot.values)
        """.trimIndent()).call().checktable()
        assertTrue(saved.get("issue").getSafeDetail(), saved.get("ok").toboolean())
        assertTrue(saved.get("changed").toboolean())
        // Keep the alias, inline comment, CRLF, BOM and the spelling of unchanged literals.
        val after = before.replace("version_name = 1.20", "version_name = \"2.0-beta\"")
        assertArrayEquals(after.toByteArray(), init.readBytes())
        assertEquals("2.0-beta", ProjectInitEditor.summary(project.path).configValues().get("ver_name").tojstring())

        val unchanged = ProjectInitEditor.save(project.path, saved.get("version").checkjstring(), values)
        assertTrue(unchanged.get("ok").toboolean())
        assertFalse(unchanged.get("changed").toboolean())
        assertEquals(saved.get("version"), unchanged.get("version"))

        assertEquals("Config Round Trip", ProjectInitRuntime.load(globals, init.path).appName)
        val compiled = project.resolve("init.luac")
        val compile = LuaBytecodeCompiler.compile(init.path, compiled.path)
        assertTrue(compile.error, compile.ok)
        assertEquals("Config Round Trip", ProjectInitRuntime.load(globals, compiled.path).appName)

        // Optional closed-loop fixture: Builder receives the exact bytes this settings save produced.
        System.getenv("NELUAJ_BUILDER_TEST_INIT_LUA")?.takeIf(String::isNotBlank)?.let { path ->
            File(path).writeBytes(init.readBytes())
        }
    }

    @Test
    fun readsUnicodeEscapesAndLongStringsLikeTheRuntime() {
        val project = temporary.newFolder()
        val init = project.resolve("init.lua")
        val before = "\uFEFF" + """
            return {
              app_name = "\u65E5\u672C",
              package_name = 'dev.neluaj.unicode',
              ver_name = [==[
            \u{65E5} ]=]
            ]==], -- keep these delimiters
            }
        """.trimIndent().replace("\n", "\r\n") + "\r\n"
        init.writeText(before)

        val values = ProjectInitEditor.open(project.path).configValues()
        val runtime = ProjectInitRuntime.loadChunk(JsePlatform.standardGlobals(), init.path, LuaTable()).call().checktable()
        assertEquals("日本", values.get("app_name").tojstring())
        assertEquals("\\u{65E5} ]=]\n", values.get("ver_name").tojstring())
        assertEquals(runtime.get("app_name").tojstring(), values.get("app_name").tojstring())
        assertEquals(runtime.get("ver_name").tojstring(), values.get("ver_name").tojstring())

        init.writeText(before.replace("\\u65E5\\u672C", "\\u{65E5}"))
        val invalid = ProjectInitEditor.open(project.path)
        assertFalse(invalid.get("ok").toboolean())
        val issue = invalid.get("issue")
        assertEquals(2, issue.get("line").toint())
        assertTrue(issue.getSafeDetail(), issue.getSafeDetail().contains("braces"))
    }

    @Test
    fun aSameLengthExternalCommentEditStillRejectsAStaleForm() {
        val project = temporary.newFolder()
        val init = project.resolve("init.lua")
        val before = "appname = 'Demo' -- note A\npackage_name = 'dev.neluaj.demo'\n"
        init.writeText(before)
        val timestamp = init.lastModified()
        val open = ProjectInitEditor.open(project.path)
        val fields = open.configValues().apply { set("ver_name", LuaValue.valueOf("draft")) }

        val external = before.replace("note A", "note B")
        init.writeText(external)
        init.setLastModified(timestamp)
        val result = ProjectInitEditor.save(project.path, open.get("version").checkjstring(), fields)
        assertFalse(result.get("ok").toboolean())
        assertEquals("conflict", result.get("code").tojstring())
        assertEquals("draft", fields.get("ver_name").tojstring())
        assertArrayEquals(external.toByteArray(), init.readBytes())
    }

    @Test
    fun passiveSearchKeepsIdentityAlongsideAnUnrelatedLocal() {
        val project = temporary.newFolder()
        project.resolve("init.lua").writeText("""
            app_name = 'Searchable'
            package_name = 'dev.neluaj.searchable'
            local note = 'app_name = "not metadata"'
        """.trimIndent())

        val values = ProjectInitEditor.summary(project.path).configValues()
        assertEquals("Searchable", values.get("app_name").tojstring())
        assertEquals("dev.neluaj.searchable", values.get("package_name").tojstring())
    }

    @Test
    fun passiveReadersNeverEvaluateConfigAndComputedFieldsHaveALine() {
        val project = temporary.newFolder()
        val init = project.resolve("init.lua")
        init.writeText("""
            return {
              app_name = 'literal', package_name = 'dev.neluaj.literal',
              custom = do_not_call_this(),
            }
        """.trimIndent())
        assertEquals("literal", ProjectInitEditor.open(project.path).configValues().get("app_name").tojstring())

        init.writeText("""
            return {
              app_name = 'Demo',
              package_name = 'dev.neluaj.demo',
              ver_name = make_version(),
            }
        """.trimIndent())
        val invalid = ProjectInitEditor.open(project.path)
        assertFalse(invalid.get("ok").toboolean())
        assertEquals("ver_name", invalid.get("issue").get("field").tojstring())
        assertEquals(4, invalid.get("issue").get("line").toint())
        val summary = ProjectInitEditor.summary(project.path)
        assertFalse(summary.get("ok").toboolean())
        assertEquals("Demo", summary.get("values").get("app_name").tojstring())
        assertEquals("dev.neluaj.demo", summary.get("values").get("package_name").tojstring())
        assertTrue(summary.get("values").get("ver_name").isnil())

        init.writeText("local suffix = ' mode'\nappname = 'Legacy' .. suffix\ndebugmode = true\n")
        assertFalse(ProjectInitEditor.summary(project.path).get("ok").toboolean())
        val runtime = ProjectInitRuntime.load(JsePlatform.standardGlobals(), init.path)
        assertEquals("Legacy mode", runtime.appName)
        assertEquals(true, runtime.debuggable)
    }

    private fun LuaTable.configValues(): LuaTable {
        assertTrue(get("issue").getSafeDetail(), get("ok").toboolean())
        return get("values").checktable()
    }

    private fun LuaValue.getSafeDetail() = if (istable()) get("detail").tojstring() else tojstring()
}
