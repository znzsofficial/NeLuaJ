package com.nekolaska.apk

import com.nekolaska.config.ProjectConfig
import com.nekolaska.config.AarManifest
import com.nekolaska.layout.RuntimeProfile
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class ManifestPlatformTest {
    @get:Rule val temp = TemporaryFolder()
    private fun shell(profile: RuntimeProfile = RuntimeProfile.LITE) =
        readBuildManifest(File(requireNotNull(System.getProperty("nelua.templates")), profile.templateAsset))

    private fun encoded(manifest: AndroidManifestBlock): AndroidManifestBlock {
        val file = temp.newFile()
        manifest.refreshFull()
        manifest.writeBytes(file)
        return AndroidManifestBlock().apply { file.inputStream().use { readBytes(it) } }
    }

    @Test fun jniExtractionAndExactAbiInventoryAreCheckedAfterManifestEncoding() {
        val path = "lib/arm64-v8a/libprobe.so"
        val file = temp.newFile()
        ZipOutputStream(file.outputStream()).use {
            it.putNextEntry(ZipEntry(path))
            it.write(1)
        }
        val app = shell()
        RuntimeTemplate.extractNativeLibraries(app)
        val manifest = encoded(app)
        ZipFile(file).use { zip ->
            RuntimeTemplate.checkNativeLibraries(manifest, zip, setOf(path))
            for (expected in listOf(emptySet(), setOf(path, "lib/x86_64/libprobe.so"))) {
                assertThrows(IllegalArgumentException::class.java) {
                    RuntimeTemplate.checkNativeLibraries(manifest, zip, expected)
                }
            }
            manifest.applicationElement.searchAttributeByResourceId(android.R.attr.extractNativeLibs)
                .setValueAsBoolean(false)
            assertThrows(IllegalArgumentException::class.java) {
                RuntimeTemplate.checkNativeLibraries(encoded(manifest), zip, setOf(path))
            }
        }
    }

    private fun library() = AarManifest.parse("""
        <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="demo.lib">
          <uses-sdk android:minSdkVersion="28"/>
          <uses-permission android:name="android.permission.INTERNET"/>
          <uses-permission android:name="android.permission.VIBRATE"/>
          <application>
            <activity android:name="demo.lib.Detail" android:exported="false"/>
            <service android:name="demo.lib.Work" android:exported="false"/>
            <receiver android:name="demo.lib.Refresh" android:exported="false"/>
          </application>
        </manifest>
    """.trimIndent().toByteArray())

    @Test fun aarCannotRaiseSdkOrAddAnUnapprovedPermission() {
        val manifest = shell()
        val baseline = RuntimeTemplate.Platform(26, 34, "system")
        val requested = RuntimeTemplate.Platform(28, 34, "system")
        val required = library()
        assertThrows(java.io.IOException::class.java) {
            RuntimeTemplate.configure(manifest, baseline, setOf("android.permission.VIBRATE"), required)
        }
        assertThrows(java.io.IOException::class.java) {
            RuntimeTemplate.configure(manifest, requested, emptySet(), required)
        }
        RuntimeTemplate.checkPlatform(manifest, baseline, emptySet())
    }

    @Test fun mergedComponentsAreExactAndPrivateAfterBinaryRoundTrip() {
        val required = library()
        val platform = RuntimeTemplate.Platform(30, 36, "portrait")
        val permissions = setOf("android.permission.VIBRATE")
        fun merged(): AndroidManifestBlock {
            val manifest = shell()
            RuntimeTemplate.configure(manifest, platform, permissions, required)
            manifest.packageName = "org.example.application"
            return encoded(manifest)
        }
        val correct = merged()
        RuntimeTemplate.checkPlatform(correct, platform, permissions, required)
        assertEquals(2, correct.usesPermissions.size)
        assertEquals(3, correct.applicationElement.getElementsCount("activity"))
        assertNull(correct.getActivity("demo.lib.Detail", false).searchAttributeByResourceId(android.R.attr.screenOrientation))
        fun reject(change: AndroidManifestBlock.() -> Unit) {
            val tampered = encoded(merged().apply(change))
            assertThrows(IllegalArgumentException::class.java) {
                RuntimeTemplate.checkPlatform(tampered, platform, permissions, required)
            }
        }
        reject { applicationElement.getElement("service").searchAttributeByResourceId(android.R.attr.exported).setValueAsBoolean(true) }
        reject { applicationElement.getElement("receiver").newElement("intent-filter") }
        reject { applicationElement.getElement("receiver").createAndroidAttribute("enabled", android.R.attr.enabled).setValueAsBoolean(true) }
        reject { applicationElement.getElement("service").searchAttributeByResourceId(android.R.attr.name).setValueAsString("demo.lib.Other") }
        reject { applicationElement.newElement("service") }
        reject { getUsesPermission("android.permission.VIBRATE").createAndroidAttribute("maxSdkVersion", android.R.attr.maxSdkVersion).setValueAsString("28") }
    }

    @Test fun realTemplatesRoundTripSdkPermissionsThemeAndBothActivityDirections() {
        for (profile in RuntimeProfile.values()) {
            for ((direction, expected) in mapOf("system" to null, "portrait" to 1, "landscape" to 0)) {
                val manifest = shell(profile)
                val platform = if (direction == "system") RuntimeTemplate.Platform(26, 34, direction)
                    else RuntimeTemplate.Platform(30, 36, direction)
                val permissions = setOf("android.permission.CAMERA", "android.permission.VIBRATE")
                val theme = RuntimeTemplate.configure(manifest, platform, permissions)
                manifest.packageName = "org.example.repacked"
                val result = encoded(manifest)
                assertEquals(theme, RuntimeTemplate.checkPlatform(result, platform, permissions))
                assertEquals(platform.minSdk, result.minSdkVersion)
                assertEquals(platform.targetSdk, result.targetSdkVersion)
                for (name in listOf("LuaScreenActivity", "ProjectPageActivity")) {
                    val activity = result.getActivity("com.nekolaska.ui.$name", false)
                    assertEquals(expected, activity.searchAttributeByResourceId(android.R.attr.screenOrientation)?.data)
                }
            }
        }
    }

    @Test fun changedSdkOrientationExportsAndPermissionsAreRejected() {
        val platform = RuntimeTemplate.Platform(28, 35, "portrait")
        fun changed(mutate: AndroidManifestBlock.() -> Unit) {
            val manifest = shell()
            RuntimeTemplate.configure(manifest, platform, emptySet())
            manifest.mutate()
            val rebuilt = encoded(manifest)
            assertThrows(IllegalArgumentException::class.java) {
                RuntimeTemplate.checkPlatform(rebuilt, platform, emptySet())
            }
        }
        changed { setMinSdkVersion(26) }
        changed { setTargetSdkVersion(34) }
        changed { manifestElement.newElement("application") }
        changed { manifestElement.getElement("uses-sdk").createAndroidAttribute("maxSdkVersion", android.R.attr.maxSdkVersion).setValueAsString("34") }
        changed { getActivity("com.nekolaska.ui.LuaScreenActivity", false).getElement("intent-filter").newElement("data") }
        changed { getActivity("com.nekolaska.ui.ProjectPageActivity", false).newElement("intent-filter") }
        changed { applicationElement.createAndroidAttribute("enabled", android.R.attr.enabled).setValueAsBoolean(false) }
        changed { addUsesPermission("android.permission.VIBRATE") }
        changed {
            getActivity("com.nekolaska.ui.ProjectPageActivity", false)
                .searchAttributeByResourceId(android.R.attr.screenOrientation).data = 0
        }
        changed {
            getActivity("com.nekolaska.ui.ProjectPageActivity", false)
                .searchAttributeByResourceId(android.R.attr.exported).setValueAsBoolean(true)
        }
    }

    @Test fun summaryUsesConfigIncludingPlainDefaultsAndForcedEdgeToEdgeCaveat() {
        fun summary(options: String) = platformSummary(ProjectConfig.parse(
            """{"appName":"Sample","packageName":"org.example.sample"$options}"""))
        assertTrue("最低 API 26，目标 API 34" in summary(""))
        assertTrue("跟随系统" in summary(""))
        val options = ""","minSdk":30,"targetSdk":36,"orientation":"portrait""""
        assertTrue("系统可能强制" in summary(options))
        assertTrue("竖屏" in summary(options))
        assertTrue("已请求" in summary(options + ""","edgeToEdge":true"""))
    }
}
