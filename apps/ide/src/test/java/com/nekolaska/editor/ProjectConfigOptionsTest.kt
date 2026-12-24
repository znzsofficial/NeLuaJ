package com.nekolaska.editor

import com.nekolaska.config.ProjectConfig
import org.junit.Assert.*
import org.junit.Test

class ProjectConfigOptionsTest {
    private fun config(fields: String = "") =
        """{"appName":"Demo","packageName":"org.demo"$fields}"""

    @Test fun defaultsMatchRuntimeTemplateAndOverridesRetainExplicitIntent() {
        val original = ProjectConfig.parse(config())
        assertEquals(26, original.minSdk)
        assertEquals(34, original.targetSdk)
        assertFalse(original.edgeToEdge)
        assertEquals("system", original.orientation)
        for (sdk in 34..36) {
            val adjusted = ProjectConfig.parse(config(""","orientation":"portrait","minSdk":$sdk,"targetSdk":$sdk"""))
            assertEquals(sdk, adjusted.minSdk)
            assertEquals(sdk, adjusted.targetSdk)
            assertEquals("portrait", adjusted.orientation)
            assertFalse(adjusted.edgeToEdge)
        }
        val wide = ProjectConfig.parse(config(""","orientation":"landscape","edgeToEdge":true"""))
        assertTrue(wide.edgeToEdge)
        assertEquals("landscape", wide.orientation)
    }

    @Test fun sdkAndWindowErrorsAreStrictAndLocated() {
        val invalid = mapOf(
            "targetSdk" to listOf("33", "37", "35.0", "null", "\"34\"", "4294967330"),
            "minSdk" to listOf("25", "35", "26.0", "null", "false", "\"26\""),
            "edgeToEdge" to listOf("null", "1", "\"false\""),
            "orientation" to listOf("null", "\"auto\"", "\" portrait\"", "\"Portrait\"", "1")
        )
        for ((key, values) in invalid) for (value in values) {
            val source = config(",\n\"$key\":$value")
            val error = assertThrows(source, ProjectConfig.Invalid::class.java) { ProjectConfig.parse(source) }
            assertEquals(key, error.field())
            assertEquals(2, error.locate(source).line)
        }
    }

    @Test fun permissionKindsAreDisjointAndUnsupportedGrantsStayRejected() {
        val normal = ProjectConfig.NORMAL_PERMISSIONS
        val dangerous = ProjectConfig.DANGEROUS_PERMISSIONS
        val all = ProjectConfig.OPTIONAL_PERMISSIONS
        assertEquals(normal.size + dangerous.size, all.toSet().size)
        assertEquals(all.toSet(), (normal + dangerous).toSet())
        assertTrue("android.permission.VIBRATE" in normal)
        assertTrue("android.permission.READ_CONTACTS" in dangerous)
        assertEquals(26, ProjectConfig.permissionApi("android.permission.CAMERA"))
        assertEquals(29, ProjectConfig.permissionApi("android.permission.ACTIVITY_RECOGNITION"))
        assertEquals(31, ProjectConfig.permissionApi("android.permission.BLUETOOTH_CONNECT"))
        assertEquals(33, ProjectConfig.permissionApi("android.permission.POST_NOTIFICATIONS"))
        assertEquals(31, ProjectConfig.permissionApi("android.permission.BLUETOOTH_SCAN"))
        assertEquals(33, ProjectConfig.permissionApi("android.permission.READ_MEDIA_IMAGES"))
        assertEquals(34, ProjectConfig.permissionApi("android.permission.FOREGROUND_SERVICE_LOCATION"))
        assertTrue(ProjectConfig.FINE in dangerous)
        val allowed = all.joinToString(",") { "\"$it\"" }
        assertEquals(all.toSet(), ProjectConfig.parse(config(",\"permissions\":[$allowed]")).permissions)
        for (name in listOf("INTERNET", "WRITE_EXTERNAL_STORAGE", "ACCESS_FINE_LOCATION", "SYSTEM_ALERT_WINDOW")) {
            val source = config(",\"permissions\":[\"android.permission.VIBRATE\",\n\"android.permission.$name\"]")
            val error = assertThrows(ProjectConfig.Invalid::class.java) { ProjectConfig.parse(source) }
            assertEquals("permissions", error.field())
            assertEquals(2, error.locate(source).line)
        }
    }
}
