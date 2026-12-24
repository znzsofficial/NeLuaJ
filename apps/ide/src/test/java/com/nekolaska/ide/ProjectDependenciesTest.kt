package com.nekolaska.ide

import com.nekolaska.config.ProjectConfig
import com.nekolaska.editor.NeLuaProject
import com.nekolaska.layout.RuntimeProfile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectDependenciesTest {
    @get:Rule val temp = TemporaryFolder()
    private val base = """{"appName":"Example", "packageName":"org.example", "versionCode":5}"""

    @Test fun activeSourceAndSiblingDraftDetermineTheSmallestProfileWithoutAuthorizingJava() {
        val main = temp.newFile("main.lua")
        val other = temp.newFile("other.lua").apply { writeText("return 1") }
        val config = temp.newFile("nelua.json").apply { writeText(base) }
        val draft = base.dropLast(1) + """, "runtime":"androidx", "trustedJava":false}"""
        val source = """import "androidx.core.view.ViewCompat"
            return function() end"""
        val button = "com.google.android.material.button.MaterialButton"
        val snapshot = NeLuaProject.snapshot(temp.root, main, source, includeAdvice = true, direct = true,
            overlays = mapOf(config to draft, other to "import '$button'\nreturn 1"))
        val model = ProjectDependencies(requireNotNull(snapshot.dependencies))
        assertEquals(RuntimeProfile.ANDROIDX, model.current)
        assertEquals(RuntimeProfile.MATERIAL, model.minimum)
        assertTrue("other.lua:1：$button" in model.describe(model.current))
        assertFalse("缺少" in model.describe(model.minimum))
        assertTrue("Java 访问未启用" in model.describe(model.minimum))
        assertNull(model.edit(draft, model.current))
        assertThrows(IllegalArgumentException::class.java) { model.edit(base, model.minimum) }
        val edit = requireNotNull(model.edit(draft, model.minimum))
        val changed = draft.replaceRange(edit.start, edit.start + edit.length, edit.replacement)
        assertEquals(draft.replace("androidx", "material"), changed)
        assertFalse(ProjectConfig.parse(changed).trustedJava)
        assertEquals(base, config.readText())
        assertEquals("return 1", other.readText())
    }

    @Test fun externalNamesAreNotResolvedBySwitchingAndProjectClassesAreNotExternal() {
        val main = temp.newFile("main.lua")
        temp.newFile("nelua.json").writeText(base)
        temp.newFolder("java", "demo").resolve("Local.java").writeText("package demo; public class Local {}")
        val source = """
            import "demo.Local"
            import "vendor.chart.Line"
            return function()
                local java = {}
                java.bind("com.google.android.material.button.MaterialButton")
            end
        """.trimIndent()
        val snapshot = NeLuaProject.snapshot(temp.root, main, source, includeAdvice = true, direct = true)
        val model = ProjectDependencies(requireNotNull(snapshot.dependencies))
        assertEquals(1, model.javaSources)
        assertEquals(RuntimeProfile.LITE, model.minimum)
        val description = model.describe(RuntimeProfile.MATERIAL)
        assertTrue(description, "vendor.chart.Line" in description)
        assertFalse("demo.Local" in description)
        assertTrue("切换无法解决" in description)
        assertNull(NeLuaProject.snapshot(temp.root, main, source, direct = true).dependencies)
    }

    @Test fun rowsTrackLiteralRequestsAndNavigateWithTheExactDraftFingerprint() {
        val main = temp.newFile("main.lua")
        val config = temp.newFile("nelua.json").apply { writeText(base) }
        val other = temp.newFile("other.lua").apply { writeText("return true") }
        val source = "-- 😀\nhttp.get('missing')\npage.open('details', 1)\npermission.request('android.permission.CAMERA')"
        val disk = "import 'android.widget.Button'\nreturn true"
        other.writeText(disk)
        val draft = base.dropLast(1) + """, "permissions":["android.permission.CAMERA"]}"""
        val snapshot = NeLuaProject.snapshot(temp.root, main, source, includeAdvice = true, direct = true,
            overlays = mapOf(config to draft))
        val model = ProjectDependencies(requireNotNull(snapshot.dependencies))
        val endpoint = model.search(model.current, "endpoints", true).single()
        assertEquals(2, endpoint.line)
        assertEquals(source.indexOf("'missing'"), endpoint.offset)
        assertEquals("details", model.search(model.current, "pages", true).single().name)
        assertTrue(model.search(model.current, "CAMERA", true).isEmpty())
        assertEquals(1, model.search(model.current, "camera", false).size)
        val targets = model.targets(temp.root, snapshot.inputs)
        val active = targets.getValue("main.lua")
        assertTrue(locationMatches(active, source, true, ""))
        assertFalse(locationMatches(active, "-- moved\n$source", true, ""))
        val saved = targets.getValue("other.lua")
        assertNotNull(saved.version)
        assertFalse(locationMatches(saved, disk, true, requireNotNull(saved.version)))
    }

    @Test fun conflictingValueFragmentsStayNavigableButCannotProduceABundle() {
        val main = temp.newFile("main.lua")
        temp.newFile("nelua.json").writeText(base)
        val values = temp.newFolder("res", "values")
        val first = values.resolve("strings.json").apply { writeText("""{"title":"Hello"}""") }
        val second = values.resolve("strings.lib.json").apply { writeText("""{"title":"Hi"}""") }
        val snapshot = NeLuaProject.snapshot(temp.root, main, "return 1", includeAdvice = true, direct = true)
        assertTrue(snapshot.sources.isEmpty())
        assertTrue(snapshot.assets.isEmpty())
        val issue = requireNotNull(snapshot.sourceIssue) { snapshot.report }
        assertTrue(issue.file in setOf(first, second))
        assertNotNull(issue.version)
        val model = ProjectDependencies(requireNotNull(snapshot.dependencies))
        assertEquals(2, model.search(model.current, "res/values", false).size)
    }
}
