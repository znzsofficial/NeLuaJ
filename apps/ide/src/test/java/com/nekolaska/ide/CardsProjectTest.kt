package com.nekolaska.ide

import com.nekolaska.editor.NeLuaProject
import com.nekolaska.editor.NeLuaRun
import com.nekolaska.editor.ProjectSettingsDraft
import com.nekolaska.config.ModuleSelection.Mode
import com.nekolaska.config.ProjectConfig
import com.nekolaska.language.PhoneBundle
import com.nekolaska.language.RunSnapshot
import com.nekolaska.layout.ResourceArchive
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

class CardsProjectTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun moduleSelectionSurvivesSettingsCheckRunAndPackOnTheSameUnsavedProject() {
        val root = temp.newFolder("Draft")
        val main = root.resolve("main.lua").apply { writeText("return require('rules')") }
        root.resolve("rules.lua").writeText("return function() return 1 end")
        val base = """{"appName":"Demo","packageName":"org.demo"}"""
        val config = root.resolve("nelua.json").apply { writeText(base) }
        for ((suffix, mode) in listOf("" to Mode.AUTO, ""","jvmModules":[]""" to Mode.VM,
                ""","jvmModules":[ "rules.lua" ]""" to Mode.EXPLICIT)) {
            val source = base.dropLast(1) + suffix + "}"
            val settings = ProjectSettingsDraft(source)
            val edit = requireNotNull(settings.edit(settings.initial.copy(name = "Changed")))
            val updated = source.replaceRange(edit.start, edit.start + edit.length, edit.replacement)
            assertEquals(source.replace("Demo", "Changed"), updated)
            assertEquals(mode, ProjectConfig.parse(updated).selection.mode)
            val drafts = mapOf(config to updated)
            val checked = NeLuaProject.snapshot(root, main, main.readText(), includeAdvice = true,
                direct = true, overlays = drafts)
            assertArrayEquals(checked.report, updated.toByteArray(), checked.assets["nelua.json"])
            for (pack in listOf(false, true)) {
                val plan = NeLuaRun.prepareDirect(temp.root.path, root.path, main.path, main.readText(), pack, drafts)
                try {
                    assertNull(plan.error)
                    val files = requireNotNull(plan.file).inputStream().use { RunSnapshot.read(it) }
                    assertArrayEquals(updated.toByteArray(), files["nelua.json"])
                } finally { plan.discard() }
            }
            assertEquals(base, config.readText())
        }
    }

    @Test fun synchronousUiRequiresExplicitTrustAndBudgetedModules() {
        fun parse(extra: String) = com.nekolaska.config.ProjectConfig.parse(
            """{"appName":"Demo","packageName":"org.demo"$extra}""")
        assertFalse(parse("").experimentalSyncUi)
        assertTrue(parse("").automaticJvm)
        assertFalse(parse(""","jvmModules":[]""").automaticJvm)
        assertFalse(parse(""","jvmModules":["m.lua"]""").automaticJvm)
        val enabled = ""","experimentalSyncUi":true"""
        val trusted = ""","trustedJava":true"""
        assertTrue(parse(enabled + trusted).experimentalSyncUi)
        assertTrue(parse(enabled + trusted).automaticJvm)
        assertEquals(com.nekolaska.config.ModuleSelection.Mode.OWNER_AUTO, parse(enabled + trusted).selection.mode)
        assertFalse(parse(enabled + trusted + ""","jvmModules":[]""").automaticJvm)
        for (bad in listOf(enabled, ""","experimentalSyncUi":1""",
            enabled + trusted + ""","jvmModules":["m.lua"]""")) {
            try { parse(bad); fail(bad) } catch (_: IllegalArgumentException) {}
        }
    }

    @Test fun packRetryUsesTheEditedConfigurationWithoutSavingOrReusingFailedInput() {
        val root = temp.newFolder("Cards")
        val main = root.resolve("main.lua").apply { writeText("return 1") }
        val config = root.resolve("nelua.json")
        val invalid = """{"appName":"卡片😀","packageName":"org.demo","jvmModules":["missing.lua"]}"""
        config.writeText(invalid)
        fun plan(file: File, text: String, pack: Boolean = true) =
            NeLuaRun.prepareDirect(temp.root.path, root.path, file.path, text, pack)
        val failed = plan(main, main.readText())
        assertNull(failed.file)
        val target = requireNotNull(failed.configLocation)
        assertEquals(config.path, target.path)
        assertNotNull(target.version)
        assertEquals(invalid.indexOf("\"missing.lua\""), target.offset)
        val run = plan(main, main.readText(), pack = false)
        assertNull(run.file)
        assertEquals(target.offset, requireNotNull(run.configLocation).offset)
        val corrected = invalid.replace("missing.lua", "main.lua")
        val retry = plan(config, corrected)
        try {
            val entries = requireNotNull(retry.file).inputStream().use { RunSnapshot.read(it) }
            assertArrayEquals(corrected.toByteArray(), entries["nelua.json"])
            assertEquals(invalid, config.readText())
        } finally { retry.discard() }
    }

    @Test fun phoneProjectSurvivesEditorSnapshotAndDirectCompilation() {
        val root = File("../../samples/lua-cards/phone").canonicalFile
        val main = root.resolve("main.lua")
        val project = NeLuaProject.snapshot(root, main, main.readText(), direct = true)
        assertTrue(project.report, project.sources.isNotEmpty())
        val output = ByteArrayOutputStream()
        RunSnapshot.write(output, project.sources, project.assets)
        val files = PhoneBundle.compileDirect(RunSnapshot.read(output.toByteArray().inputStream()))
        for (path in listOf("main", "catalog", "ui", "study/deck", "res/layout/main")) {
            assertTrue(path, files.containsKey("assets/$path.luac"))
        }
        assertArrayEquals(root.resolve("nelua.json").readBytes(), files["assets/nelua.json"])
        assertArrayEquals(root.resolve("../src/main/data/cards.tsv").readBytes(), files["assets/cards.tsv"])
        val archive = "assets/" + ResourceArchive.NAME
        assertArrayEquals(project.assets.getValue(archive), files[archive])
    }
}
