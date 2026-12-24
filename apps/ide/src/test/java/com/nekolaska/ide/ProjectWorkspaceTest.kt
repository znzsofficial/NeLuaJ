package com.nekolaska.ide

import com.nekolaska.editor.LuaSyntax
import com.nekolaska.home.HomeProjectDirectory
import com.nekolaska.home.HomeProjectHistory
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class ProjectWorkspaceTest {
    @get:Rule val temp = TemporaryFolder(System.getenv("NELUAJ_TEST_TEMP")?.let(::File))
    private val folder get() = temp.root.resolve("Projects")
    private val history get() = HomeProjectHistory(temp.root.resolve("recent.json").path)
    private val previous get() = HomeProjectHistory(temp.root.resolve("legacy.json").path)
    private val workspace get() = ProjectWorkspace(folder, history, previous, temp.root.resolve("documents"))
    private val config = """{"appName":"星图","packageName":"org.example.sky","versionCode":7}"""

    private fun child(name: String) = folder.resolve(name).apply { check(mkdirs()) }

    @Test fun onlyDirectChildrenCanBeOpenedIncludingPastSelections() {
        assertTrue(workspace.scan().rows.isEmpty())
        val a = child("A").apply { resolve("nelua.json").writeText(config) }
        val b = child("B")
        val other = temp.newFolder("outside")
        val sub = a.resolve("sub").apply { mkdir() }
        assertNull(previous.record(a.path))
        assertNull(previous.record(other.path))
        assertNull(history.record(a.path))
        assertNull(history.record(b.path))
        assertNull(history.record(sub.path))
        val before = temp.root.resolve("legacy.json").readBytes()
        val index = workspace.scan()
        assertEquals(listOf(b, a), index.recent.map { it.root })
        assertEquals(2, index.rows.size)
        val row = index.rows.single { it.kind == ProjectWorkspace.Kind.NELUA }
        assertTrue(row.matches("星图") && row.matches("SKY") && row.matches("a"))
        for (invalid in listOf(other, sub, b, folder.resolve(".."))) {
            assertTrue(runCatching { workspace.destination(invalid) }.isFailure)
        }
        assertArrayEquals(before, temp.root.resolve("legacy.json").readBytes())
    }

    @Test fun legacyOnlyOffersACopyAndModernConfigTakesPrecedenceEvenWhenInvalid() {
        val old = child("Old")
        val init = old.resolve("init.lua").apply {
            writeText("app_name='Before'\npackage_name='org.example.sky'\nver_code='7'\nerror('never run')")
        }
        old.resolve("main.lua").writeText("return 42")
        // A config with an executable tail cannot prove the final application identity.
        val dynamic = workspace.destination(old) as ProjectWorkspace.Destination.Migrate
        assertEquals(old.name, dynamic.preview.appName)
        assertTrue(init.readText().endsWith("error('never run')"))
        init.writeText(init.readText().substringBeforeLast('\n'))
        val before = init.readBytes()
        val migration = workspace.destination(old) as ProjectWorkspace.Destination.Migrate
        assertEquals("Before", migration.preview.appName)
        assertEquals(1, folder.list()!!.size)
        val marker = old.resolve("nelua.json")
        marker.writeText("{")
        val damaged = workspace.destination(old) as ProjectWorkspace.Destination.Edit
        assertTrue(damaged.repair)
        assertTrue("不会自动接管" in requireNotNull(damaged.notice))
        assertEquals(ProjectWorkspace.Kind.BOTH, workspace.scan().rows.single().kind)
        marker.writeText(config)
        val chosen = workspace.destination(old) as ProjectWorkspace.Destination.Edit
        assertFalse(chosen.repair)
        val notice = requireNotNull(chosen.notice)
        assertTrue("星图" in notice && "Before" in notice)
        assertTrue("应用名：Before → 星图" in notice)
        assertFalse("ver_code" in notice || "package_name" in notice)
        assertArrayEquals(before, init.readBytes())
    }

    @Test fun dualMarkersDistinguishLiteralAgreementFromNonSourceAndDoNotRunInit() {
        val project = child("Pair")
        val marker = project.resolve("nelua.json").apply { writeText(config) }
        val legacy = project.resolve("init.lua")
        fun notice(source: String): String {
            legacy.writeText(source)
            val chosen = workspace.destination(project) as ProjectWorkspace.Destination.Edit
            assertFalse(chosen.repair)
            assertEquals(source, legacy.readText())
            assertEquals(config, marker.readText())
            return requireNotNull(chosen.notice)
        }
        assertTrue("2 项配置一致" in notice("app_name='星图'\nver_code=7"))
        assertTrue("旧字节码" in notice("\uFEFF\u001bLua"))
        assertTrue("nelua.json" in notice("return function() error('never') end"))
    }

    @Test fun brokenHistoryDoesNotBlockFirstOpenOrGetReplaced() {
        child("A").resolve("nelua.json").writeText(config)
        val file = temp.root.resolve("recent.json").apply { writeText("{") }
        val index = workspace.scan()
        assertTrue(index.historyError)
        assertEquals(1, index.rows.size)
        assertEquals("{", file.readText())
    }

    @Test fun directoryBudgetsAreCheckedBeforeHeavyMetadataParsing() {
        child("One")
        assertEquals("ready", HomeProjectDirectory.scan(folder.path, 1, 1).status)
        child("Two")
        assertEquals("overflow", HomeProjectDirectory.scan(folder.path, 2, 1).status)
        assertEquals("overflow", HomeProjectDirectory.scan(folder.path, 1, 2).status)
    }

    @Test fun linksAreNeverWorkspaceEntries() {
        val outside = temp.newFolder("outside")
        val link = child("Inside").parentFile!!.resolve("redirect")
        try { Files.createSymbolicLink(link.toPath(), outside.toPath()) }
        catch (e: Exception) { org.junit.Assume.assumeNoException(e) }
        assertEquals(listOf("Inside"), workspace.scan().rows.map { it.root.name })
        assertTrue(runCatching { workspace.destination(link) }.isFailure)
    }

    @Test fun plainModulesUseApplicationParserAndReportOffsetsInOriginalBuffer() {
        assertEquals("NeLua", LuaSyntax.ENGINE)
        assertEquals(LuaSyntax.Status.OK, LuaSyntax.check("return require('data')").status)
        val plain = "-- 🎵\r\nlocal item = )"
        val issue = LuaSyntax.check(plain)
        assertEquals(LuaSyntax.Status.ERROR, issue.status)
        assertEquals(2, issue.line)
        assertEquals(plain.indexOf(')'), issue.offset)
        assertEquals(issue.offset + 1, LuaSyntax.check("\uFEFF$plain").offset)
    }
}
