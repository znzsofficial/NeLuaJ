package com.nekolaska.editor

import com.nekolaska.config.ProjectConfig
import com.nekolaska.layout.RuntimeProfile
import org.junit.Assert.*
import org.junit.Test

class ProjectSettingsDraftTest {
    @Test fun nativePageModeNeverGrantsTrustOrChangesUnrelatedSettings() {
        val source = """{"appName":"A","packageName":"org.test","future":{"experimentalSyncUi":true,"n":1.00}}"""
        val draft = ProjectSettingsDraft(source)
        assertFalse(draft.initial.experimentalSyncUi)
        assertEquals(ProjectSettingsDraft.Modules.AUTOMATIC, draft.modules)
        assertThrows(ProjectConfig.Invalid::class.java) {
            draft.edit(draft.initial.copy(experimentalSyncUi = true))
        }
        val fields = draft.initial.copy(trustedJava = true, experimentalSyncUi = true)
        val native = draft.edit(fields)!!.updated(source)
        assertEquals(source.dropLast(1) + """, "trustedJava": true, "experimentalSyncUi": true}""", native)
        val reopened = ProjectSettingsDraft(native)
        assertEquals(fields, reopened.initial)
        assertEquals(ProjectSettingsDraft.Modules.AUTOMATIC, reopened.modules)
        assertNull(reopened.edit(fields))
        assertThrows(ProjectConfig.Invalid::class.java) { reopened.edit(fields.copy(trustedJava = false)) }
        val changed = reopened.edit(fields.copy(runtime = RuntimeProfile.MATERIAL))!!.updated(native)
        assertTrue(ProjectConfig.parse(changed).experimentalSyncUi)
        val disabled = reopened.edit(fields.copy(experimentalSyncUi = false))!!.updated(native)
        assertTrue(ProjectConfig.parse(disabled).trustedJava)
        assertFalse(ProjectConfig.parse(disabled).experimentalSyncUi)
    }

    @Test fun nativeModeHonorsEscapedModuleKeysAndPreservesExplicitVmSelection() {
        val source = """{"appName":"A","packageName":"org.test","trustedJava":true,"jvm\u004dodules": [ ],"experimentalSync\u0055i":false}"""
        val draft = ProjectSettingsDraft(source)
        assertEquals(ProjectSettingsDraft.Modules.VM_ONLY, draft.modules)
        val enabled = draft.edit(draft.initial.copy(experimentalSyncUi = true))!!.updated(source)
        assertEquals(source.replace("false", "true"), enabled)
        assertFalse(ProjectConfig.parse(enabled).automaticJvm)
        val selected = source.replace("[ ]", """[ "lib\/page.lua" ]""")
        val explicit = ProjectSettingsDraft(selected)
        assertEquals(ProjectSettingsDraft.Modules.EXPLICIT, explicit.modules)
        assertThrows(ProjectConfig.Invalid::class.java) {
            explicit.edit(explicit.initial.copy(experimentalSyncUi = true))
        }
        val updated = explicit.edit(explicit.initial.copy(version = "2"))!!.updated(selected)
        assertTrue(updated.startsWith(selected.dropLast(1)))
    }

    @Test fun switchingProfilePreservesTrustUnknownFieldsAndOriginalSpelling() {
        val source = """{"appName":"A","packageName":"org.test","other":{"runtime":"legacy","x":1.00}}"""
        val draft = ProjectSettingsDraft(source)
        assertEquals(RuntimeProfile.LITE, draft.initial.runtime)
        assertFalse(draft.initial.trustedJava)
        assertNull(draft.edit(draft.initial))
        val material = draft.edit(draft.initial.copy(runtime = RuntimeProfile.MATERIAL))!!.updated(source)
        assertEquals(source.dropLast(1) + """, "runtime": "material"}""", material)
        val escaped = material.replace("\"runtime\": ", "\"run\\u0074ime\": ")
        val next = ProjectSettingsDraft(escaped)
        val trusted = next.edit(next.initial.copy(runtime = RuntimeProfile.ANDROIDX, trustedJava = true))!!.updated(escaped)
        assertEquals(escaped.replace("material", "androidx").dropLast(1) + """, "trustedJava": true}""", trusted)
        val reopened = ProjectSettingsDraft(trusted)
        assertTrue(reopened.initial.trustedJava)
        val reset = reopened.edit(reopened.initial.copy(trustedJava = false))!!.updated(trusted)
        assertEquals(trusted.replace("true", "false"), reset)
        assertEquals(RuntimeProfile.ANDROIDX, ProjectConfig.parse(reset).runtime)
    }

    @Test fun normalizedNameRoundTripsWithoutRewritingModuleSelection() {
        val selected = """"jvm\u004dodules": [ "lib\/page.lua" ]"""
        val source = """{"appName":" A ",$selected,"packageName":"org.demo"}"""
        val draft = ProjectSettingsDraft(source)
        assertNull(draft.edit(draft.initial.copy(name = "  A ")))
        val output = draft.edit(draft.initial.copy(name = "  演示😀  ", version = "2.0"))!!.updated(source)
        assertTrue(output, selected in output)
        assertTrue(output, """"appName":"演示😀"""" in output)
        assertEquals(listOf("lib/page.lua"), ProjectConfig.parse(output).jvmModules)
        val reopened = ProjectSettingsDraft(output)
        assertNull(reopened.edit(reopened.initial))
        assertThrows(ProjectConfig.Invalid::class.java) { draft.edit(draft.initial.copy(name = "A\n")) }
    }

    @Test fun iconCanBeAddedChangedAndRemovedWithoutRewritingOtherKeys() {
        val base = """"appName": "A","extra":{"icon":"literal"},"packageName":"demo.app""""
        val icon = """"i\u0063on" : "assets/星图.png""""
        for (text in listOf("{$icon, $base}", "{$base, $icon}", "{\r\n  $base,\r\n  $icon}")) {
            val draft = ProjectSettingsDraft(text)
            assertEquals("assets/星图.png", draft.initial.icon)
            val edit = draft.edit(draft.initial.copy(icon = "", name = "B", code = "2"))!!
            val updated = edit.updated(text)
            assertNull(ProjectConfig.parse(updated).icon)
            assertEquals("B", ProjectConfig.parse(updated).appName)
            assertTrue(updated.contains(""""extra":{"icon":"literal"}"""))
            val reset = ProjectSettingsDraft(updated)
            val inserted = reset.edit(reset.initial.copy(icon = "assets/new.png"))!!.updated(updated)
            assertEquals("assets/new.png", ProjectConfig.parse(inserted).icon)
            assertThrows(ProjectConfig.Invalid::class.java) {
                reset.edit(reset.initial.copy(icon = "assets/../wrong.png"))
            }
        }
    }

    private val input = "\uFEFF{\r\n\t\"app\\u004Eame\" : \"😀\",\r\n\t\"packageName\":\"org.demo\",\r\n" +
        "\t\"other\":{\"appName\":\"ignore\", \"n\":1.00e+3},\r\n\t\"trustedJava\":true\r\n}\r\n"

    private fun SettingsEdit.updated(text: String) = text.replaceRange(start, start + length, replacement)

    @Test fun permissionsAreExplicitAndPreserveUnrelatedFields() {
        val draft = ProjectSettingsDraft(input)
        val camera = setOf("android.permission.CAMERA")
        val changed = draft.edit(draft.initial.copy(permissions = camera))!!.updated(input)
        assertEquals(camera, ProjectConfig.parse(changed).permissions)
        val next = ProjectSettingsDraft(changed)
        val cleared = next.edit(next.initial.copy(permissions = emptySet()))!!.updated(changed)
        assertTrue(ProjectConfig.parse(cleared).permissions.isEmpty())
        assertTrue(cleared.contains("1.00e+3"))
        for (bad in listOf("null", "true", """["CAMERA"]""",
            """["android.permission.CAMERA","android.permission.CAMERA"]""")) {
            assertThrows(ProjectConfig.Invalid::class.java) {
                ProjectConfig.parse(changed.replace("""["android.permission.CAMERA"]""", bad))
            }
        }
    }

    @Test fun sourceRangesPreserveNestedFieldsEscapesAndLineEndings() {
        val draft = ProjectSettingsDraft(input)
        assertNull(draft.edit(draft.initial))
        val changed = draft.initial.copy(name = "示例\"😀", version = "2.0", code = "42")
        val output = draft.edit(changed)!!.updated(input)
        assertEquals(input.replace("\"😀\"", "\"示例\\\"😀\"")
            .replace("true", "true,\r\n\t\"versionName\": \"2.0\",\r\n\t\"versionCode\": 42"), output)
        assertEquals(changed, ProjectSettingsDraft(output).initial)
        assertTrue(ProjectConfig.parse(output).trustedJava)
    }

    @Test fun existingLastFieldCanChangeWhileAppendingAnOptionalField() {
        val source = """{"versionName":"1","packageName":"org.test","appName":"test"}"""
        val draft = ProjectSettingsDraft(source)
        val change = draft.edit(draft.initial.copy(name = "new", code = "2100000000"))!!
        assertEquals(source.indexOf("\"test\""), change.start)
        assertEquals(6, change.length)
        assertEquals(source.dropLast(7) + "\"new\", \"versionCode\": 2100000000}", change.updated(source))
    }

    @Test fun invalidDraftAndFieldInjectionNeverProduceAnEdit() {
        val draft = ProjectSettingsDraft(input)
        val fields = draft.initial
        for (bad in listOf(fields.copy(name = " "), fields.copy(packageName = "com.nekolaska.Builder"),
            fields.copy(packageName = "com.nekolaska.builder.next"),
            fields.copy(code = "2100000001"), fields.copy(code = "0"), fields.copy(code = "1,\"x\":true"),
            fields.copy(version = "v\n2"))) {
            assertThrows(ProjectConfig.Invalid::class.java) { draft.edit(bad) }
        }
        val bad = NeLuaSettings.prepare(input.replace("org.demo", "invalid"))
        assertNotNull(bad.error)
        assertEquals(3, bad.line)
        assertNull(NeLuaSettings.prepare(input).error)
    }
}
