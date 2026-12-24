package com.nekolaska.apk

import org.junit.Assert.*
import org.junit.Test

class UpgradeCheckTest {
    private val prior = UpgradeCheck.Target("org.sample.notes", 8L, setOf("original"))

    @Test fun firstInstallAlsoRequiresTheVerifiedIdentityAndCompatibleDevice() {
        val identity = ApkIdentity(prior.name, "1.0", prior.version)
        fun reason(target: UpgradeCheck.Target, api: Int = 30) =
            UpgradeCheck.candidateProblem(target, identity, "ORIGINAL", 30, api)
        assertNull(reason(prior))
        assertNotNull(reason(prior.copy(name = "other")))
        assertNotNull(reason(prior.copy(version = (1L shl 32) + prior.version)))
        assertNotNull(reason(prior.copy(certificates = setOf("replacement"))))
        assertNotNull(reason(prior.copy(certificates = emptySet())))
        assertNotNull(reason(prior.copy(certificates = setOf("original", "replacement"))))
        assertTrue(reason(prior, 29)!!.contains("API 30"))
    }

    @Test fun permitsNewInstallsReinstallAndSameKeyUpgrade() {
        assertNull(UpgradeCheck.compare(prior, null))
        assertNull(UpgradeCheck.compare(prior, prior))
        assertNull(UpgradeCheck.compare(prior.copy(version = 9L), prior))
    }

    @Test fun rejectsDowngradeWithoutTruncatingVersionCodeMajor() {
        val installed = prior.copy(version = (1L shl 32) + 1)
        assertTrue(UpgradeCheck.compare(prior, installed)!!.contains(installed.version.toString()))
    }

    @Test fun missingOrMismatchedSignersNeverAuthorizeReplacement() {
        for (keys in listOf(emptySet(), setOf("other"), setOf("original", "other"))) {
            assertNotNull(UpgradeCheck.compare(prior, prior.copy(certificates = keys)))
            assertNotNull(UpgradeCheck.compare(prior.copy(certificates = keys), prior))
        }
        assertNotNull(UpgradeCheck.compare(prior.copy(certificates = emptySet()), null))
        assertNotNull(UpgradeCheck.compare(prior.copy(name = "org.sample.other"), prior))
    }
}
