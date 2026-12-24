package com.nekolaska.editor

import com.nekolaska.config.ProjectConfig
import com.nekolaska.layout.RuntimeProfile
import org.junit.Assert.*
import org.junit.Test

class ProjectSettingsFeedbackTest {
    private val source = """{"appName":"测试","packageName":"org.demo","private":{"packageName":"keep"}}"""
    private val draft = ProjectSettingsDraft(source)

    private fun apply(raw: String, change: ProjectSettingsDraft.Fields.() -> ProjectSettingsDraft.Fields): String {
        val model = ProjectSettingsDraft(raw)
        val edit = requireNotNull(model.edit(model.initial.change()))
        return raw.replaceRange(edit.start, edit.start + edit.length, edit.replacement)
    }

    @Test fun strategyRoundTripsAcrossSourceAndFormWithoutGrantingTrust() {
        assertNull(draft.initial.jvmModules)
        val vm = apply(source) { copy(jvmModules = emptyList()) }
        assertEquals(ProjectSettingsDraft.Modules.VM_ONLY, ProjectSettingsDraft(vm).modules)
        val selected = listOf("lib/math.lua", "lib/units.lua")
        val explicit = apply(vm) { copy(jvmModules = selected) }
        val reopened = ProjectSettingsDraft(explicit)
        assertEquals(selected, reopened.initial.jvmModules)
        assertEquals(ProjectSettingsDraft.Modules.EXPLICIT, reopened.modules)
        assertFalse(reopened.initial.trustedJava)
        assertNull(reopened.edit(reopened.initial))
        assertEquals(source, apply(explicit) { copy(jvmModules = null) })
        for (bad in listOf(selected + selected, listOf("../bad.lua"), List(17) { "m$it.lua" })) {
            assertEquals("jvmModules", assertThrows(ProjectConfig.Invalid::class.java) {
                apply(explicit) { copy(jvmModules = bad) }
            }.field())
        }
        assertEquals("jvmModules", assertThrows(ProjectConfig.Invalid::class.java) {
            apply(explicit) { copy(trustedJava = true, experimentalSyncUi = true) }
        }.field())
        val owner = apply(explicit) { copy(jvmModules = null, trustedJava = true, experimentalSyncUi = true) }
        assertTrue(ProjectConfig.parse(owner).automaticJvm)
    }

    @Test fun adjacentRemovalsRespectLeadingMiddleAndTrailingSeparators() {
        val unknown = """"future":{"jvmModules":["x"],"icon":"raw","n":1.00e+3}"""
        val fields = """"i\u0063on":"assets/a.png", "jvm\u004dodules":["lib\/a.lua"]"""
        val required = """"appName":"A","packageName":"org.app""""
        for (body in listOf("$fields, $unknown,$required", "$unknown,$fields,$required", "$unknown,$required,$fields")) {
            val raw = "\uFEFF{\r\n  $body\r\n}\r\n"
            val edited = apply(raw) { copy(icon = "", jvmModules = null, code = "2") }
            assertTrue(edited.startsWith("\uFEFF{\r\n  $unknown,$required"))
            assertTrue(edited.endsWith("\r\n}\r\n"))
            val frozen = ProjectConfig.parse(edited)
            assertNull(frozen.icon)
            assertTrue(frozen.automaticJvm)
            assertEquals(2L, frozen.versionCode)
        }
    }

    @Test fun pagesAndEndpointsKeepSpecialCharactersAndValidateBeforePublishing() {
        val routes = mapOf("a=\"b\"" to "pages.detail")
        val urls = mapOf("测试" to "https://example.org/data?a=1&b=2")
        val edited = apply(source) { copy(pages = routes, endpoints = urls) }
        val reopened = ProjectSettingsDraft(edited)
        assertEquals(routes, reopened.initial.pages)
        assertEquals(urls, reopened.initial.endpoints)
        assertNull(reopened.edit(reopened.initial))
        assertEquals("pages", assertThrows(ProjectConfig.Invalid::class.java) {
            apply(edited) { copy(pages = mapOf("name" to "../illegal")) }
        }.field())
        assertEquals("endpoints", assertThrows(ProjectConfig.Invalid::class.java) {
            apply(edited) { copy(endpoints = mapOf("x" to "http://example.org")) }
        }.field())
        val cleared = apply(edited) { copy(pages = emptyMap(), endpoints = emptyMap()) }
        assertEquals(draft.initial, ProjectSettingsDraft(cleared).initial)
    }

    @Test fun validationTargetsTheActualFieldWithoutParsingErrorText() {
        val original = draft.initial
        for ((key, edit) in listOf(
            "appName" to original.copy(name = " "),
            "packageName" to original.copy(packageName = "invalid"),
            "versionName" to original.copy(version = "x".repeat(101)),
            "versionCode" to original.copy(code = "0"),
            "minSdk" to original.copy(minSdk = 25),
            "minSdk" to original.copy(minSdk = 35),
            "targetSdk" to original.copy(targetSdk = 37),
            "orientation" to original.copy(orientation = "rotate"),
            "icon" to original.copy(icon = "assets/../icon.png")
        )) {
            val failure = assertThrows(ProjectConfig.Invalid::class.java) { draft.edit(edit) }
            assertEquals(key, failure.field())
            assertNull(draft.edit(original))
        }
        assertNull(assertThrows(ProjectConfig.Invalid::class.java) { ProjectConfig.parse("{") }.field())
    }

    @Test fun changingRuntimePreservesTheDraftAndDoesNotGrantJavaAccess() {
        val edit = requireNotNull(draft.edit(draft.initial.copy(runtime = RuntimeProfile.MATERIAL)))
        val next = source.replaceRange(edit.start, edit.start + edit.length, edit.replacement)
        assertTrue(next.contains(""""private":{"packageName":"keep"}"""))
        val parsed = ProjectConfig.parse(next)
        assertEquals(RuntimeProfile.MATERIAL, parsed.runtime)
        assertFalse(parsed.trustedJava)
        assertFalse(parsed.experimentalSyncUi)
        assertNull(draft.edit(draft.initial))
    }

    @Test fun omittedDefaultsAreNotWrittenUntilChangedAndTheWholeChangeIsReversible() {
        val before = draft.initial
        assertEquals(26, before.minSdk)
        assertEquals(34, before.targetSdk)
        assertFalse(before.edgeToEdge)
        assertEquals("system", before.orientation)
        val rename = requireNotNull(draft.edit(before.copy(name = "Next")))
        assertEquals(source.replace("测试", "Next"),
            source.replaceRange(rename.start, rename.start + rename.length, rename.replacement))
        val updated = before.copy(minSdk = 35, targetSdk = 36, orientation = "landscape", edgeToEdge = true,
            permissions = setOf("android.permission.VIBRATE", "android.permission.CAMERA"))
        val change = requireNotNull(draft.edit(updated))
        val text = source.replaceRange(change.start, change.start + change.length, change.replacement)
        val reopened = ProjectSettingsDraft(text)
        assertEquals(updated, reopened.initial)
        assertNull(reopened.edit(updated))
        assertNull(draft.edit(before))
        assertEquals(source, text.replaceRange(change.start, change.start + change.replacement.length,
            source.substring(change.start, change.start + change.length)))
    }

    @Test fun changingExplicitValuesPreservesEscapedKeysUnknownFieldsAndWhitespace() {
        val raw = source.dropLast(1) + ",\r\n  " +
            """"min\u0053dk": 27, "targetSdk": 35, "orientation": "portrait", "edgeToEdge": true}"""
        val loaded = ProjectSettingsDraft(raw)
        val change = requireNotNull(loaded.edit(loaded.initial.copy(minSdk = 26, orientation = "system", edgeToEdge = false)))
        val text = raw.replaceRange(change.start, change.start + change.length, change.replacement)
        assertEquals(raw.replace("27", "26").replace("portrait", "system").replace("true", "false"), text)
    }
}
