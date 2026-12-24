package com.nekolaska.editor

import com.nekolaska.config.ProjectConfig
import com.nekolaska.layout.RuntimeProfile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NeLuaConfigTest {
    @get:Rule val temp = TemporaryFolder()
    private val identity = """"appName":" 演示😀 ","packageName":"org.example.demo""""
    private val root get() = temp.root
    private val marker get() = root.resolve("nelua.json")
    private fun read() = NeLuaConfig.read(root.path)

    @Test fun runtimeIsStrictlyWhitelistedAndIndependentOfJavaAccess() {
        marker.writeText("{$identity}")
        assertEquals(RuntimeProfile.LITE, ProjectConfig.parse(marker.readBytes()).runtime)
        assertEquals("lite", read()!!.runtime)
        assertFalse(read()!!.trustedJava)
        for (id in listOf("lite", "androidx", "material")) {
            marker.writeText("""{$identity,"runtime":"$id","trustedJava":true}""")
            assertEquals(id, read()!!.runtime)
            assertTrue(read()!!.trustedJava)
            assertFalse(ProjectConfig.parse("""{$identity,"runtime":"$id"}""").trustedJava)
        }
        for (value in listOf("null", "42", "true", "[]", "{}", "\"\"", "\"LITE\"", "\"lite \"", "\"custom\"")) {
            val text = """{$identity,"other":{"runtime":"lite"},
                "run\u0074ime":$value}"""
            val issue = requireNotNull(ProjectConfig.diagnose(text)) { value }
            assertEquals(value, 2, issue.line)
            assertTrue(issue.message, "runtime" in issue.message)
        }
    }

    @Test fun draftChecksDoNotChangeDiskAndMissingFieldsMarkTheRoot() {
        marker.writeText("{$identity}")
        val draft = "\uFEFF\r\n{\"other\":{\"packageName\":false},\"appName\":\"demo\"}"
        val issue = ProjectConfig.diagnose(draft)
        assertEquals("{", draft.substring(issue.start, issue.end))
        val array = "\uFEFF\r\n  []"
        val rootType = requireNotNull(ProjectConfig.diagnose(array))
        assertEquals(2, rootType.line)
        assertEquals("[", array.substring(rootType.start, rootType.end))
        assertEquals(2, NeLuaConfig.checkBuffer(draft).line)
        assertNull(NeLuaConfig.checkBuffer(marker.readText()).error)
        assertEquals("{$identity}", marker.readText())
    }

    @Test fun metadataLocatesDuplicateAndInvalidKeysWithoutMatchingNestedDecoys() {
        marker.writeText("{$identity,\n\"other\":{\"versionCode\":2},\n\"versionCode\":false}")
        assertEquals(3, read()!!.line)
        marker.writeText("{$identity,\n\"app\\u004eame\":\"again\"}")
        assertEquals(2, read()!!.line)
        marker.writeText("{$identity,\n\"versionCode\":4}")
        assertNull(read()!!.line)
    }

    @Test fun invalidListEntriesUseTheirExactUtf16Range() {
        val camera = "\"android.permission.CAMERA\""
        for ((key, first, bad) in listOf(
            Triple("permissions", camera, camera),
            Triple("permissions", camera, "{\"nested\":[1,2]}"),
            Triple("jvm\\u004dodules", "\"lib/a.lua\"", "\"lib/a.lua\""),
            Triple("jvmModules", "\"lib/a.lua\"", "\"../b.lua\"")
        )) {
            val source = "\uFEFF{$identity,\r\n\"decoy\":{\"$key\":[$bad]},\r\n\"$key\":[$first,\r\n $bad]}"
            val issue = requireNotNull(ProjectConfig.diagnose(source))
            assertEquals(key, 4, issue.line)
            assertEquals(key, source.lastIndexOf(bad), issue.start)
            assertEquals(key, bad, source.substring(issue.start, issue.end))
        }
    }

    @Test fun onlyAbsenceAllowsLegacyFallback() {
        temp.newFile("init.lua").writeText("error('never execute me')")
        assertFalse(NeLuaConfig.present(root.path))
        assertNull(read())
        marker.writeText("\uFEFF{$identity}")
        assertTrue(NeLuaConfig.present(root.path))
        assertNull(NeLuaConfig.validate(marker.readText()))
        assertNotNull(NeLuaConfig.validate("{}"))
        val info = read()!!
        assertNull(info.error)
        assertEquals("演示😀", info.appName)
        assertEquals("org.example.demo", info.packageName)
        assertEquals("1", info.versionCode)
        assertEquals("1.0", info.versionName)
        assertNull(info.icon)
        marker.writeBytes(byteArrayOf(0xc3.toByte()))
        assertTrue(read()!!.error!!.contains("UTF-8"))
        marker.writeText(" ".repeat(65537))
        assertNotNull(read()!!.error)
        assertTrue(marker.delete() && marker.mkdir())
        assertNotNull(read()!!.error)
    }

    @Test fun invalidJsonTypesAndReferencesAreRejectedWithoutCoercion() {
        for (field in listOf(
            "\"schemaVersion\":2", "\"versionCode\":1.5", "\"versionCode\":\"12\"",
            "\"versionCode\":2100000001", "\"versionName\":null", "\"trustedJava\":\"true\"",
            "\"icon\":\"assets/../secret.png\"", "\"icon\":\"assets/dir\\\\file.png\"",
            "\"icon\":\"assets/http:icon.png\"", "\"pages\":{\"detail\":\"../outside\"}",
            "\"endpoints\":{\"a\":\"http://example.org\"}", "\"endpoints\":{\"a\":\"https://user@example.org\"}",
            "\"trustedJava\":false,\"trusted\\u004Aava\":true", "\"pages\":{\"a\":\"x\",\"a\":\"y\"}",
            "'other':3", "\"other\":1,", "\"other\":1} {}"
        )) {
            marker.writeText("{$identity,$field}")
            assertNotNull(field, read()!!.error)
        }
        for (name in listOf("invalid", "com.nekolaska.Builder", "github.znzsofficial.neluaj",
                "github.znzsofficial.neluaj.next", "com.nekolaska.builder.next")) {
            marker.writeText("{$identity}".replace("org.example.demo", name))
            assertTrue(read()!!.error!!.contains("packageName"))
        }
        marker.writeText("{\n\"appName\": }")
        assertTrue(read()!!.error!!.contains("第 2 行"))
    }

    @Test fun snapshotBindsAssetsModulesAndMetadataToOneVersion() {
        val main = temp.newFile("main.lua")
        val buffer = "return function() end"
        marker.writeText("""{$identity,"schemaVersion":1,"icon":"assets/logo.png","pages":{"more":"detail"},
            "endpoints":{"index":"https://example.org/data"},"trustedJava":true,"versionCode":2100000000}""")
        fun snapshot() = NeLuaProject.snapshot(root, main, buffer)
        assertTrue(snapshot().report.contains("icon"))
        val icon = temp.newFolder("assets").resolve("logo.png").apply { writeText("placeholder") }
        assertEquals(icon.canonicalPath, read()!!.icon)
        assertTrue(snapshot().report.contains("pages.more"))
        temp.newFolder("detail").resolve("init.lua").writeText("return {}")
        val result = snapshot()
        assertTrue(result.report, result.sources.containsKey("main.lua"))
        val config = ProjectConfig.parse(result.assets.getValue("nelua.json"))
        assertEquals("detail", config.pages["more"])
        assertTrue(config.trustedJava)
        assertEquals(2100000000L, config.versionCode)
        assertEquals("https://example.org/data", config.endpoints["index"])
        val stale = NeLuaProject.snapshot(root, main, buffer) { marker.writeText("{$identity}") }
        assertTrue(stale.report.contains("已改变"))
        assertTrue(stale.sources.isEmpty())
        assertFalse(ProjectConfig.parse(marker.readBytes()).trustedJava)
    }
}
