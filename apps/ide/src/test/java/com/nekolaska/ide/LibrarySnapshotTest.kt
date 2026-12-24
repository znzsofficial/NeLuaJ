package com.nekolaska.ide

import com.nekolaska.editor.NeLuaProject
import com.nekolaska.editor.MavenLock
import com.nekolaska.editor.NeLuaRun
import com.nekolaska.home.ProjectContent
import com.nekolaska.home.ProjectFileBudget
import com.nekolaska.home.MavenResolver
import com.nekolaska.language.RunSnapshot
import com.nekolaska.layout.ResourceArchive
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibrarySnapshotTest {
    @get:Rule val temp = TemporaryFolder()
    private val config = """{"appName":"Demo","packageName":"org.demo","trustedJava":true}"""
    private val main by lazy { temp.newFile("main.lua").apply { writeText("import 'demo.LibraryMarker'\nreturn 1") } }
    private val json by lazy { temp.newFile("nelua.json").apply { writeText(config) } }
    private val libs by lazy { temp.newFolder("libs") }
    private val jar by lazy {
        val bytes = requireNotNull(javaClass.getResourceAsStream("/demo/LibraryMarker.class")).use { it.readBytes() }
        zip("demo/LibraryMarker.class" to bytes)
    }
    private val aar by lazy {
        zip("AndroidManifest.xml" to "<manifest/>".toByteArray(),
            "assets/lib/help.txt" to "help".toByteArray(),
            "assets/lib/logo.png" to byteArrayOf(1, 2, 3),
            "res/values/names.xml" to """<resources><string name="title">Hello</string></resources>""".toByteArray())
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { output ->
            for ((name, bytes) in entries) {
                output.putNextEntry(ZipEntry(name))
                output.write(bytes)
                output.closeEntry()
            }
        }
        return buffer.toByteArray()
    }

    private fun snapshot(verify: () -> Unit = {}) = NeLuaProject.snapshot(temp.root, main, main.readText(),
        includeAdvice = true, direct = true, overlays = mapOf(json to json.readText()), beforeVerify = verify)

    @Test fun resolvedTransitiveJarAndAarStayPinnedAcrossOfflineBuilds() {
        val pom = """<project><modelVersion>4.0.0</modelVersion><groupId>demo</groupId>
            <artifactId>api</artifactId><version>1</version></project>"""
        val rootPom = pom.replace("</project>", """<dependencies><dependency>
            <groupId>demo</groupId><artifactId>ui</artifactId><version>1</version><type>aar</type>
            </dependency></dependencies></project>""")
        val childPom = pom.replace("api", "ui").replace("</project>", "<packaging>aar</packaging></project>")
        val data = mapOf("demo/api/1/api-1.pom" to rootPom.encodeToByteArray(), "demo/api/1/api-1.jar" to jar,
            "demo/ui/1/ui-1.pom" to childPom.encodeToByteArray(), "demo/ui/1/ui-1.aar" to aar)
        val plan = MavenResolver({ path, _ -> data.getValue(path) }).resolve(listOf("demo:api:1"))
        val (name, lock) = MavenLock.create("CENTRAL", plan.artifacts.associate { it.path to (it.coordinate to it.sha256) })
        val importer = LibraryImport(temp.root)
        assertEquals(3, importer.addMaven(plan.files, name, lock).size)
        assertTrue(importer.addMaven(plan.files, name, lock).isEmpty())
        val frozen = snapshot()
        assertTrue(frozen.report, frozen.sources.isNotEmpty())
        assertEquals(mapOf("libs/api-1.jar" to "demo:api:1", "libs/ui-1.aar" to "demo:ui:1"), frozen.dependencies?.pins)
        assertArrayEquals(jar, frozen.assets["libs/api-1.jar"])
        assertEquals("help", frozen.assets.getValue("assets/lib/help.txt").decodeToString())
        temp.root.resolve("libs/ui-1.aar").writeBytes(zip("AndroidManifest.xml" to "<manifest/>".encodeToByteArray()))
        val changed = snapshot()
        assertTrue(changed.report, changed.sources.isEmpty() && "SHA-256" in changed.report)
    }

    @Test fun mavenPinsAreOfflineInputsNotPackagedAssets() {
        val file = libs.resolve("marker-1.jar").apply { writeBytes(jar) }
        val (name, bytes) = MavenLock.create("CENTRAL", mapOf("libs/marker-1.jar" to ("demo:marker:1" to MavenLock.hash(jar))))
        val lock = libs.resolve(name).apply { writeBytes(bytes) }
        val data = snapshot()
        assertTrue(data.report, data.sources.isNotEmpty())
        assertTrue(lock in data.versions)
        assertFalse("libs/$name" in data.assets)
        assertEquals("demo:marker:1", data.dependencies?.pins?.get("libs/marker-1.jar"))
        assertTrue(snapshot { lock.appendText("x") }.sources.isEmpty())
        val tampered = snapshot()
        assertTrue(tampered.report, tampered.sources.isEmpty() && "锁文件" in tampered.report)
        lock.writeBytes(bytes)
        file.delete()
        val absent = snapshot()
        assertTrue(absent.report, absent.sources.isEmpty() && "demo:marker:1" in absent.report)
    }

    @Test fun frozenInputsSeparateCodeAssetsAndResourceTablesAndTrustExactBytes() {
        val file = libs.resolve("marker.jar").apply { writeBytes(jar) }
        libs.resolve("sample.aar").writeBytes(aar)
        json.writeText(config.dropLast(1) + """, "icon":"assets/lib/logo.png"}""")
        val data = snapshot()
        assertEquals(data.report, setOf("main.lua"), data.sources.keys)
        val bytes = ByteArrayOutputStream()
        RunSnapshot.write(bytes, data.sources, data.assets)
        val received = RunSnapshot.read(bytes.toByteArray().inputStream())
        assertArrayEquals(jar, received["libs/marker.jar"])
        assertArrayEquals(aar, received["libs/sample.aar"])
        assertEquals("help", received.getValue("assets/lib/help.txt").decodeToString())
        val catalog = ResourceArchive.read(received.getValue("assets/nelua.values").inputStream())
        assertTrue("@string/title" in catalog.references())
        val model = ProjectDependencies(requireNotNull(data.dependencies))
        assertTrue(model.search(model.current, "LibraryMarker", true).isEmpty())
        assertFalse("libs/marker.jar" in model.targets(temp.root, data.inputs))
        val plan = NeLuaRun.prepareDirect(temp.newFolder("cache").path, temp.root.path, main.path, main.readText(), false)
        try {
            assertNull(plan.error)
            assertFalse(plan.containsJava)
            assertEquals(data.versions.getValue(file), plan.libraries["libs/marker.jar"])
        } finally { plan.discard() }
        val changed = snapshot { file.writeBytes(jar + 0.toByte()) }
        assertTrue(changed.sources.isEmpty() && "改变" in changed.report)
    }

    @Test fun untrustedMalformedAndConflictingLibrariesCannotBePublished() {
        val file = libs.resolve("bad.jar").apply { writeText("bad") }
        json.writeText(config.replace("true", "false"))
        assertTrue(snapshot().configIssue!!.message.contains("trustedJava"))
        json.writeText(config)
        val bad = snapshot()
        assertTrue(bad.assets.isEmpty() && "bad.jar" in bad.report)
        file.writeBytes(jar)
        libs.resolve("sample.aar").writeBytes(aar)
        val collision = temp.newFolder("assets", "lib").resolve("HELP.txt").apply { writeText("different") }
        assertTrue("冲突" in snapshot().report)
        assertTrue(collision.delete())
        temp.newFolder("java", "demo").resolve("LibraryMarker.java").writeText("package demo; class LibraryMarker {}")
        val duplicate = snapshot()
        assertTrue(duplicate.sources.isEmpty() && "demo.LibraryMarker" in duplicate.report)
    }

    @Test fun manifestRequirementsBlockSnapshotsUntilProjectExplicitlyOptsIn() {
        libs.resolve("marker.jar").writeBytes(jar)
        val manifest = """<manifest xmlns:android="http://schemas.android.com/apk/res/android">
            <uses-sdk android:minSdkVersion="29"/>
            <uses-permission android:name="android.permission.CAMERA"/>
        </manifest>"""
        libs.resolve("needs.aar").writeBytes(zip("AndroidManifest.xml" to manifest.toByteArray()))
        val low = snapshot()
        assertTrue(low.report, low.sources.isEmpty() && "minSdk" in low.report)
        json.writeText(config.dropLast(1) + ""","minSdk":29}""")
        val missing = snapshot()
        assertTrue(missing.report, missing.sources.isEmpty() && "android.permission.CAMERA" in missing.report)
        json.writeText(config.dropLast(1) + ""","minSdk":29,"permissions":["android.permission.CAMERA"]}""")
        val valid = snapshot()
        assertTrue(valid.report, "libs/needs.aar" in valid.assets)
    }

    @Test fun onlyValidatedDirectLibraryPathsAreExemptFromBinaryBackupRejection() {
        assertNull(ProjectContent.check("libs/marker.jar", jar))
        assertThrows(IllegalArgumentException::class.java) { ProjectContent.check("libs/marker.jar", jar, legacy = true) }
        assertThrows(IllegalArgumentException::class.java) { ProjectContent.check("assets/marker.jar", jar) }
        val budget = ProjectFileBudget()
        budget.admit("libs/one.jar", RunSnapshot.LIBRARY_LIMIT.toLong())
        budget.admit("libs/two.jar", RunSnapshot.LIBRARY_LIMIT.toLong())
        assertThrows(IllegalArgumentException::class.java) { budget.admit("libs/three.jar", 1) }
    }
}
