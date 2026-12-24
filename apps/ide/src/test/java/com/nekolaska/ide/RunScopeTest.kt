package com.nekolaska.ide

import com.nekolaska.config.ProjectConfig
import org.junit.Assert.*
import org.junit.Test

class RunScopeTest {
    private val project = ProjectIdentity.fresh()
    private fun scope(extra: String = "", stamp: String = "folder", identity: ProjectIdentity = project,
                      shared: Boolean = false, java: Boolean = false, libraries: Map<String, String> = emptyMap()) =
        RunScope(identity, stamp, ProjectConfig.parse("""{"appName":"Demo","packageName":"app.demo"$extra}"""),
            java, shared, libraries)

    @Test fun binariesRequireRenewedTrustOnAdditionChangeRenameOrRemoval() {
        val paths = linkedMapOf("libs/b.aar" to "v2", "libs/a.jar" to "v1")
        val original = scope(libraries = paths)
        assertFalse(scope(libraries = paths.toSortedMap()).shouldAsk(true, original.fingerprint))
        for (next in listOf(emptyMap(), paths - "libs/b.aar", paths + ("libs/a.jar" to "changed"),
            paths - "libs/a.jar" + ("libs/c.jar" to "v1"))) {
            assertTrue(scope(libraries = next).shouldAsk(true, original.fingerprint))
        }
        assertTrue("libs/a.jar" in original.details)
    }

    @Test fun confirmationBelongsToOneProjectAndAccessScope() {
        val first = scope()
        assertTrue(first.shouldAsk(true, null))
        assertFalse(scope(""","versionName":"2.0"""").shouldAsk(true, first.fingerprint))
        assertNotEquals(first.key, scope(identity = ProjectIdentity.fresh()).key)
        for (changed in listOf(scope(stamp = "replacement"), scope(shared = true),
            scope(""","trustedJava":true"""), scope(""","trustedJava":true,"experimentalSyncUi":true"""))) {
            assertTrue(changed.shouldAsk(true, first.fingerprint))
        }
        val trusted = scope(""","trustedJava":true""")
        assertTrue(scope(""","trustedJava":true""", java = true).shouldAsk(true, trusted.fingerprint))
    }

    @Test fun globalOptOutIncludesNativePagesAndDoesNotModifyRememberedScope() {
        val previous = scope().fingerprint
        val native = scope(""","trustedJava":true,"experimentalSyncUi":true""", shared = true)
        assertFalse(native.shouldAsk(false, null))
        assertFalse(native.shouldAsk(false, previous))
        assertTrue(native.shouldAsk(true, previous))
        assertFalse(native.shouldAsk(true, native.fingerprint))
    }
}
