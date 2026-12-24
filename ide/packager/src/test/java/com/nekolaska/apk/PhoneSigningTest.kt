package com.nekolaska.apk

import android.content.SharedPreferences
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.lang.reflect.Proxy
import java.security.KeyStore
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class PhoneSigningTest {
    @get:Rule val temp = TemporaryFolder()

    private companion object {
        fun password() = "local-test-only".toCharArray()
        val first by lazy { PhoneSigning.generate("first", password()) }
        val second by lazy { PhoneSigning.generate("second", password()) }
    }

    private fun store(bytes: ByteArray) = KeyStore.getInstance("PKCS12").apply {
        load(bytes.inputStream(), password())
    }

    private fun export(store: KeyStore) = ByteArrayOutputStream().also {
        store.store(it, password())
    }.toByteArray()

    @Test fun backupRoundTripsWithExplicitAndDefaultAliasAndWipesPasswords() {
        val pass = password()
        val key = PhoneSigning.open(first.inputStream(), "", pass)
        assertTrue(pass.all { it == '\u0000' })
        assertEquals("first", key.alias)
        val expected = MessageDigest.getInstance("SHA-256").digest(store(first).getCertificate("first").encoded)
        assertEquals(expected.hexString(), key.certificateSha256)
        assertEquals(key.certificateSha256, PhoneSigning.open(first.inputStream(), "FIRST", password()).certificateSha256)
        val wrong = "incorrect".toCharArray()
        val separate = password()
        val error = assertThrows(IllegalArgumentException::class.java) {
            PhoneSigning.open(first.inputStream(), "first", wrong, separate)
        }
        assertFalse(error.message.orEmpty().contains("incorrect"))
        assertTrue(wrong.all { it == '\u0000' } && separate.all { it == '\u0000' })
    }

    @Test fun multipleKeysNeedAnAliasAndTheCorrectEntryPassword() {
        val keys = store(first)
        val another = store(second)
        keys.setKeyEntry("second", another.getKey("second", password()),
            "alternate".toCharArray(), another.getCertificateChain("second"))
        val bytes = export(keys)
        for (alias in listOf("", "unknown", "second", "f\u0131rst")) assertThrows(IllegalArgumentException::class.java) {
            PhoneSigning.open(bytes.inputStream(), alias, password())
        }
        val chosen = PhoneSigning.open(bytes.inputStream(), "second", password(), "alternate".toCharArray())
        assertEquals(PhoneSigning.open(second.inputStream(), "", password()).certificateSha256, chosen.certificateSha256)
    }

    @Test fun whitespaceInAnImportedAliasDistinguishesTwoSigningIdentities() {
        val keys = store(first)
        val another = store(second)
        keys.setKeyEntry(" first", another.getKey("second", password()), password(),
            another.getCertificateChain("second"))
        val bytes = export(keys)
        val selected = PhoneSigning.open(bytes.inputStream(), " first", password())
        assertEquals(PhoneSigning.open(second.inputStream(), "", password()).certificateSha256,
            selected.certificateSha256)
        assertNotEquals(PhoneSigning.open(bytes.inputStream(), "first", password()).certificateSha256,
            selected.certificateSha256)
    }

    @Test fun mismatchedCertificateCannotAuthorizeSigning() {
        val forged = KeyStore.getInstance("PKCS12").apply {
            load(null, password())
            setKeyEntry("wrong", store(first).getKey("first", password()), password(),
                store(second).getCertificateChain("second"))
        }
        val input = export(forged)
        assertThrows(IllegalArgumentException::class.java) {
            PhoneSigning.open(input.inputStream(), "wrong", password())
        }
    }

    @Test fun generationAndReadLimitsFailClosed() {
        val weak = "x".toCharArray()
        assertThrows(IllegalArgumentException::class.java) { PhoneSigning.generate("invalid", weak) }
        assertEquals('\u0000', weak.single())
        assertThrows(IllegalArgumentException::class.java) { PhoneSigning.generate("bad/name", password()) }
        for (bytes in listOf(byteArrayOf(), byteArrayOf(0x30, 1), ByteArray(2 * 1024 * 1024 + 1))) {
            assertThrows(IllegalArgumentException::class.java) {
                PhoneSigning.open(bytes.inputStream(), "", password())
            }
        }
    }

    private fun preferences(): SharedPreferences {
        val values = mutableMapOf<String, Any?>()
        val types = arrayOf(SharedPreferences::class.java, SharedPreferences.Editor::class.java)
        return Proxy.newProxyInstance(javaClass.classLoader, types) { proxy, method, args ->
            when (method.name) {
                "getAll" -> values.toMap()
                "getString", "getInt", "getBoolean" -> values[args!![0] as String] ?: args[1]
                "edit" -> proxy
                "putString", "putInt", "putBoolean" -> {
                    values[args!![0] as String] = args[1]
                    proxy
                }
                "commit" -> true
                else -> error(method.name)
            }
        } as SharedPreferences
    }

    @Test fun legacyJksWithSeparatePasswordsAndLocaleAliasIsReadOnlyAndNeverRotates() {
        val source = store(first)
        val legacy = KeyStore.getInstance("JKS").apply {
            load(null, password())
            setKeyEntry("f\u0131rst", source.getKey("first", password()), "old-entry".toCharArray(),
                source.getCertificateChain("first"))
        }
        val bytes = export(legacy)
        assertEquals(0xfe, bytes.first().toInt() and 0xff)
        val dir = temp.newFolder()
        val file = dir.resolve("neluaj.jks")
        file.writeBytes(bytes)
        val prefs = preferences()
        prefs.edit().putString("alias", "FIRST").putString("keyPass", "old-entry")
            .putString("storePass", String(password())).commit()
        val expected = PhoneSigning.open(first.inputStream(), "", password()).certificateSha256
        assertEquals(expected.uppercase(), MySigner(dir, prefs).certificateSha256())
        assertArrayEquals(bytes, file.readBytes())
        val damaged = bytes.clone()
        damaged[damaged.lastIndex] = (damaged.last().toInt() xor 1).toByte()
        file.writeBytes(damaged)
        assertThrows(IOException::class.java) { MySigner(dir, prefs).certificateSha256() }
        assertArrayEquals(damaged, file.readBytes())
        assertTrue(file.delete())
        assertThrows(IOException::class.java) { MySigner(dir, prefs).certificateSha256() }
        assertFalse(file.exists())
    }

    @Test fun interruptedReplacementRestoresOriginalAndMissingKeyNeverRotates() {
        val dir = temp.newFolder()
        val prefs = preferences()
        val original = MySigner(dir, prefs).certificateSha256()
        val key = dir.resolve("neluaj.jks")
        val previous = key.copyTo(dir.resolve("neluaj.jks.previous"))
        val hash = sha256(previous) {}.uppercase()
        key.writeText("incomplete")
        val journal = dir.resolve("neluaj.jks.replacement")
        journal.writeText("00000000-0000-0000-0000-000000000000\n$hash")
        assertEquals(original, MySigner(dir, prefs).certificateSha256())
        assertFalse(journal.exists())
        // A legacy install may have the same key but no transaction ID yet.
        val legacy = preferences()
        assertEquals(original, MySigner(dir, legacy).certificateSha256())
        assertTrue(key.delete())
        for (saved in listOf(prefs, legacy)) {
            assertThrows(IOException::class.java) { MySigner(dir, saved).certificateSha256() }
            assertFalse(key.exists())
        }
    }

    @Test fun replacingSignatureProducesExactlyOneConfirmedNewSigner() {
        val identity = ApkIdentity("org.example.signingfixture", "1.0", 1L)
        val manifest = temp.newFile("AndroidManifest.xml")
        AndroidManifestBlock().apply {
            setPackageName(identity.packageName)
            setVersionCode(1)
            setVersionName("1.0")
            setMinSdkVersion(26)
            setTargetSdkVersion(29)
            getOrCreateApplicationElement()
            refreshFull()
            writeBytes(manifest)
        }
        val unsigned = temp.newFile("unsigned.apk")
        ZipOutputStream(unsigned.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry(manifest.name))
            manifest.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
        val oldKey = MySigner(temp.newFolder(), preferences())
        val fingerprint = oldKey.certificateSha256()
        val newKey = PhoneSigning.open(second.inputStream(), "", password())
        val oldApk = temp.newFile("old.apk")
        val newApk = temp.newFile("new.apk")
        assertThrows(IOException::class.java) { oldKey.sign(unsigned, oldApk, newKey.certificateSha256) }
        assertEquals(0L, oldApk.length())
        oldKey.sign(unsigned, oldApk, fingerprint)
        verifyHandoffApk(oldApk, identity, fingerprint)
        ZipFile(oldApk).use { assertNotNull(it.getEntry("META-INF/XCERT.SF")) }
        newKey.sign(oldApk, newApk)
        verifyHandoffApk(newApk, identity, newKey.certificateSha256)
        ZipFile(newApk).use {
            assertNotNull(it.getEntry("META-INF/NELUA.SF"))
            assertNull(it.getEntry("META-INF/XCERT.SF"))
        }
        assertThrows(IOException::class.java) { verifyHandoffApk(newApk, identity, fingerprint) }
    }
}
