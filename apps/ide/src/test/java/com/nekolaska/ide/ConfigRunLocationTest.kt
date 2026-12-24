package com.nekolaska.ide

import com.nekolaska.editor.NeLuaProject
import com.nekolaska.editor.NeLuaRun
import com.nekolaska.layout.RuntimeProfile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConfigRunLocationTest {
    @get:Rule val temp = TemporaryFolder()

    private val identity = """"appName":"🌙","packageName":"org.demo""""

    @Test fun embeddedRunnerUsesTheCapturedProfileAndLeavesCompanionsAlone() {
        val root = temp.newFolder("profile")
        val cache = temp.newFolder("cache")
        val main = root.resolve("main.lua").apply { writeText("return 1") }
        val config = root.resolve("nelua.json").apply { writeText("{$identity}") }
        val platform = "com.nekolaska.runner.RunActivity"
        for ((profile, expected) in listOf(
            RuntimeProfile.LITE to platform,
            RuntimeProfile.ANDROIDX to "com.nekolaska.embedded.SupportRunActivity\$AndroidX",
            RuntimeProfile.MATERIAL to "com.nekolaska.embedded.SupportRunActivity\$Material"
        )) {
            val draft = """{$identity,"runtime":"${profile.id}"}"""
            val plan = NeLuaRun.prepareDirect(cache.path, root.path, main.path, main.readText(),
                overlays = mapOf(config to draft))
            try {
                assertNull(plan.error)
                assertEquals(profile, plan.runtime)
                assertEquals(expected, NeLuaRun.component(false, true, plan.runtime))
                assertEquals(platform, NeLuaRun.component(false, false, plan.runtime))
                assertEquals("com.nekolaska.apk.NeLuaPackActivity", NeLuaRun.component(true, true, plan.runtime))
            } finally { plan.discard() }
        }
        assertEquals("{$identity}", config.readText())
    }

    @Test fun disabledJavaTargetsTheExactDraftAcrossCheckRunAndPack() {
        val root = temp.newFolder("project")
        val cache = temp.newFolder("cache")
        val main = root.resolve("main.lua").apply { writeText("return 1") }
        root.resolve("java/demo").mkdirs()
        root.resolve("java/demo/Test.java").writeText("package demo; class Test {}")
        val saved = "{$identity,\"trustedJava\":true}"
        val config = root.resolve("nelua.json").apply { writeText(saved) }
        val draft = "\uFEFF{$identity,\r\n\"extra\":{\"trustedJava\":true},\r\n \"trusted\\u004aava\":false}"
        val offset = draft.indexOf("\"trusted\\u004aava\"")
        val overlays = mapOf(config to draft)
        val snapshot = NeLuaProject.snapshot(root, main, main.readText(), includeAdvice = true,
            direct = true, overlays = overlays)
        assertEquals(offset, requireNotNull(snapshot.configIssue).offset)
        for (pack in listOf(false, true)) {
            val plan = NeLuaRun.prepareDirect(cache.path, root.path, main.path, main.readText(), pack, overlays)
            assertNull(plan.file)
            assertTrue("trustedJava" in requireNotNull(plan.error))
            val location = requireNotNull(plan.configLocation)
            assertEquals(config.path, location.path)
            assertEquals(3, location.line)
            assertEquals(offset, location.offset)
            assertTrue(locationMatches(location, draft, true, ""))
            assertFalse(locationMatches(location, saved, true, ""))
        }
        assertEquals(saved, config.readText())
    }

    @Test fun missingTrustKeyTargetsRootAndCorrectedDraftCanRetryWithoutSaving() {
        val root = temp.newFolder("project")
        val cache = temp.newFolder("cache")
        val main = root.resolve("main.lua").apply { writeText("return 1") }
        root.resolve("java/demo").mkdirs()
        root.resolve("java/demo/Test.java").writeText("package demo; class Test {}")
        val saved = "\r\n  {$identity}"
        val config = root.resolve("nelua.json").apply { writeText(saved) }
        val plan = NeLuaRun.prepareDirect(cache.path, root.path, main.path, main.readText())
        val location = requireNotNull(plan.configLocation)
        assertEquals(2, location.line)
        assertEquals(saved.indexOf('{'), location.offset)
        assertNotNull(location.version)
        assertNull(location.draft)
        val fixed = "{$identity,\"trustedJava\":true}"
        val retry = NeLuaRun.prepareDirect(cache.path, root.path, config.path, fixed, pack = true)
        try {
            assertNull(retry.error)
            assertTrue(retry.containsJava)
            assertArrayEquals(fixed.toByteArray(), retry.configBytes)
            assertEquals(saved, config.readText())
        } finally { retry.discard() }
    }
}
