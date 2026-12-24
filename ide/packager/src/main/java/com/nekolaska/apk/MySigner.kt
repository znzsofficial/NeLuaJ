package com.nekolaska.apk

import android.content.SharedPreferences
import org.bouncycastle.asn1.pkcs.EncryptedPrivateKeyInfo
import java.security.KeyFactory
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.X509Certificate
import java.security.interfaces.DSAKey
import java.util.Locale
import java.util.UUID

internal class MySigner(filesDir: File, private val prefs: SharedPreferences) {
    private companion object {
        const val DEFAULT_ALIAS = "Alias@neluaj"
        const val DEFAULT_KEY_PASS = "KeyPass@neluaj"
        const val DEFAULT_STORE_PASS = "StorePass@neluaj"
        const val DEFAULT_CN = "NeLuaJ"
        const val DEFAULT_ORG = "NeLuaJ"
        const val DEFAULT_COUNTRY = "CN"
        const val DEFAULT_VALIDITY_YEARS = 60

        private const val LEGACY_KEY_SEEN = "legacySigningKeySeen"
        private const val KEY_TRANSACTION_ID = "signingKeyTransactionId"
        private val keyLock = Any()
    }

    private val keyFile = filesDir.resolve("neluaj.jks")
    private val pendingKey = filesDir.resolve("neluaj.jks.pending")
    private val previousKey = filesDir.resolve("neluaj.jks.previous")
    private val journalFile = filesDir.resolve("neluaj.jks.replacement")
    private val journalTemp = filesDir.resolve("neluaj.jks.replacement.tmp")

    /** Opens the signing key for preflight; call on an IO dispatcher. */
    fun certificateSha256(): String = synchronized(keyLock) {
        openSigningKeyLocked(allowCreate = true).certificateSha256
    }

    fun sign(input: File, output: File, expectedCertificateSha256: String) {
        synchronized(keyLock) {
            val key = openSigningKeyLocked(allowCreate = false)
            if (key.certificateSha256 != expectedCertificateSha256) throw SigningIdentityChangedException()
            signApk(input, output, "XCERT", key.privateKey, key.certificates)
        }
    }

    private fun openSigningKeyLocked(allowCreate: Boolean): LoadedSigningKey {
        recoverReplacementLocked()
        val settings = readSettingsLocked()
        if (settings.hasKey) {
            // Remember legacy keys as well, so a missing file after first use does not rotate it.
            recordLegacyKeyLocked(settings)
            return loadSigningKey(readCurrentKeyLocked(), settings.config.credentials)
        }
        if (!allowCreate) throw SigningIdentityChangedException()
        if (settings.transactionId != null || prefs.getBoolean(LEGACY_KEY_SEEN, false)) {
            throw IOException("The current signing key is missing; import a backup or confirm a new key")
        }

        val bytes = generateKey(settings.config)
        val key = loadSigningKey(bytes, settings.config.credentials)
        createKeyLocked(settings.config, bytes)
        return key
    }

    private fun recordLegacyKeyLocked(settings: SigningSettings) {
        if (settings.transactionId == null && !prefs.getBoolean(LEGACY_KEY_SEEN, false)) {
            if (!prefs.edit().putBoolean(LEGACY_KEY_SEEN, true).commit()) {
                throw IOException("Could not remember the current signing key")
            }
        }
    }

    private fun readCurrentKeyLocked(): ByteArray {
        if (!keyIsRegularLocked()) throw InvalidSigningKeyException()
        return keyFile.inputStream().use { readStoreBytes(it) }
    }

    private fun keyIsRegularLocked() = Files.isRegularFile(keyFile.toPath(), NOFOLLOW_LINKS)

    private fun readSettingsLocked() = SigningSettings(
        config = SigningConfig(
            credentials = SigningCredentials(
                alias = prefs.getString("alias", DEFAULT_ALIAS) ?: DEFAULT_ALIAS,
                keyPass = prefs.getString("keyPass", DEFAULT_KEY_PASS) ?: DEFAULT_KEY_PASS,
                storePass = prefs.getString("storePass", DEFAULT_STORE_PASS) ?: DEFAULT_STORE_PASS
            ),
            commonName = prefs.getString("cn", DEFAULT_CN) ?: DEFAULT_CN,
            organization = prefs.getString("org", DEFAULT_ORG) ?: DEFAULT_ORG,
            country = prefs.getString("country", DEFAULT_COUNTRY) ?: DEFAULT_COUNTRY,
            validityYears = prefs.getInt("validityYears", DEFAULT_VALIDITY_YEARS)
        ),
        hasKey = hasKeyLocked(),
        transactionId = prefs.getString(KEY_TRANSACTION_ID, null)
    )

    private fun hasKeyLocked() = !Files.notExists(keyFile.toPath(), NOFOLLOW_LINKS)

    private fun commitSettingsLocked(config: SigningConfig, transactionId: String) {
        val oldValues = prefs.all
        val editor = prefs.edit()
            .putString("alias", config.credentials.alias)
            .putString("keyPass", config.credentials.keyPass)
            .putString("storePass", config.credentials.storePass)
            .putString("cn", config.commonName)
            .putString("org", config.organization)
            .putString("country", config.country)
            .putInt("validityYears", config.validityYears)
            .putString(KEY_TRANSACTION_ID, transactionId)
        try {
            if (!editor.commit()) throw IOException("Could not write signing settings")
        } catch (failure: Exception) {
            // SharedPreferences can update its in-memory values even when commit fails.
            try {
                val rollback = prefs.edit()
                for (name in listOf("alias", "keyPass", "storePass", "cn", "org", "country", KEY_TRANSACTION_ID)) {
                    rollback.putString(name, oldValues[name] as String?)
                }
                val validity = oldValues["validityYears"] as Int?
                if (validity != null) {
                    rollback.putInt("validityYears", validity)
                } else {
                    rollback.remove("validityYears")
                }
                if (!rollback.commit()) throw IOException("Could not restore signing settings")
            } catch (rollbackFailure: Exception) {
                failure.addSuppressed(rollbackFailure)
            }
            throw failure
        }
    }

    private fun createKeyLocked(config: SigningConfig, bytes: ByteArray) {
        val transactionId = UUID.randomUUID().toString()
        try {
            pendingKey.writeSynced { it.write(bytes) }
            journalTemp.writeSynced { it.write("$transactionId\n-".toByteArray()) }
            moveKey(journalTemp, journalFile)
            moveKey(pendingKey, keyFile)
            // Once this synchronous commit starts, complete it or roll it back under the lock.
            commitSettingsLocked(config, transactionId)
        } catch (failure: Exception) {
            try {
                recoverReplacementLocked()
            } catch (rollbackFailure: Exception) {
                failure.addSuppressed(rollbackFailure)
            }
            throw failure
        }
        // If cleanup cannot finish, the next operation can replay the completed journal.
        if (journalFile.delete()) previousKey.delete()
    }

    private fun recoverReplacementLocked() {
        pendingKey.delete()
        journalTemp.delete()
        if (!Files.notExists(journalFile.toPath(), NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(journalFile.toPath(), NOFOLLOW_LINKS) || journalFile.length() !in 38L..101L) {
                throw IOException("Could not read signing replacement journal")
            }
            val values = journalFile.readLines()
            if (values.size != 2) throw IOException("Could not read signing replacement journal")
            val (transactionId, previousHash) = values
            if (transactionId.length != 36 || (previousHash != "-" && previousHash.length != 64)) {
                throw IOException("Could not read signing replacement journal")
            }
            // Older journals can also describe a replacement with a previous key to restore.
            if (transactionId != prefs.getString(KEY_TRANSACTION_ID, null)) {
                if (previousHash == "-") {
                    Files.deleteIfExists(keyFile.toPath())
                } else if (Files.isRegularFile(previousKey.toPath(), NOFOLLOW_LINKS) && previousKey.sha256() == previousHash) {
                    moveKey(previousKey, keyFile)
                } else if (!keyIsRegularLocked() || keyFile.sha256() != previousHash) {
                    // If recovery itself was interrupted after the move, the current file is already restored.
                    throw IOException("Could not restore the previous signing key")
                }
            }
            Files.delete(journalFile.toPath())
        }
        previousKey.delete()
    }

    private inline fun File.writeSynced(write: (OutputStream) -> Unit) {
        outputStream().use { output ->
            write(output)
            output.fd.sync()
        }
    }

    private fun moveKey(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    }
}

private data class SigningCredentials(val alias: String, val keyPass: String, val storePass: String) {
    override fun toString() = "SigningCredentials(redacted)"
}

private data class SigningConfig(
    val credentials: SigningCredentials,
    val commonName: String,
    val organization: String,
    val country: String,
    val validityYears: Int
)

private data class SigningSettings(
    val config: SigningConfig,
    val hasKey: Boolean,
    val transactionId: String?
)

private class InvalidSigningKeyException : IOException("Could not open a usable signing key")
private class SigningIdentityChangedException : IOException("Signing identity or settings changed; review and try again")

private class LoadedSigningKey(val privateKey: PrivateKey, val certificates: List<X509Certificate>) {
    val certificateSha256 = certificates.first().encoded.sha256()
}

private fun canonicalJksAlias(alias: String): String = alias.lowercase(Locale.ROOT)

private fun generateKey(config: SigningConfig): ByteArray = try {
    require(config.validityYears in 1..(Int.MAX_VALUE / (30 * 12)))
    // Android PKCS12 uses one password. Only new stores use this policy; JKS keeps both.
    val password = config.credentials.storePass.toCharArray()
    try {
        generateSigningStore(canonicalJksAlias(config.credentials.alias), password, config.commonName,
            config.organization, config.country, 30 * 12 * config.validityYears)
    } finally {
        password.fill('\u0000')
    }
} catch (_: Exception) {
    throw IOException("Could not generate a signing key")
}

private const val MAX_STORE_BYTES = 16 * 1024 * 1024
private const val JKS_MAGIC = 0xFEEDFEED.toInt()
private const val JKS_DIGEST_SIZE = 20
private val legacyAliasLocales = listOf("tr", "az", "lt").map(Locale::forLanguageTag)

private fun readStoreBytes(input: InputStream): ByteArray {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) return bytes.toByteArray()
        if (bytes.size() + count > MAX_STORE_BYTES) throw InvalidSigningKeyException()
        bytes.write(buffer, 0, count)
    }
}

private fun loadSigningKey(bytes: ByteArray, credentials: SigningCredentials): LoadedSigningKey {
    try {
        // Keep the existing filename and transaction journal. Never rewrite a legacy store.
        val loaded = if (bytes.firstOrNull() == 0x30.toByte()) {
            val password = credentials.storePass.toCharArray()
            try {
                val store = KeyStore.getInstance("PKCS12").apply { load(bytes.inputStream(), password) }
                val alias = canonicalJksAlias(credentials.alias)
                require(store.size() == 1 && store.isKeyEntry(alias))
                LoadedSigningKey(store.getKey(alias, password) as PrivateKey,
                    store.getCertificateChain(alias).map { it as X509Certificate })
            } finally {
                password.fill('\u0000')
            }
        } else {
            openJks(bytes, credentials)
        }
        val privateKey = loaded.privateKey
        val publicKey = loaded.certificates.first().publicKey
        val algorithm = when (publicKey.algorithm.uppercase()) {
            "RSA" -> "SHA256withRSA"
            "EC", "ECDSA" -> "SHA256withECDSA"
            "DSA" -> if ((publicKey as DSAKey).params.q.bitLength() <= 160) "SHA1withDSA" else "SHA256withDSA"
            else -> throw InvalidSigningKeyException()
        }
        val challenge = "NeLuaJ Builder signing key validation".toByteArray()
        val proof = Signature.getInstance(algorithm).run {
            initSign(privateKey)
            update(challenge)
            sign()
        }
        val verified = Signature.getInstance(algorithm).run {
            initVerify(publicKey)
            update(challenge)
            verify(proof)
        }
        if (!verified) throw InvalidSigningKeyException()
        return loaded
    } catch (_: Exception) {
        throw InvalidSigningKeyException()
    }
}

private fun openJks(bytes: ByteArray, credentials: SigningCredentials): LoadedSigningKey {
    val bodySize = bytes.size - JKS_DIGEST_SIZE
    require(bodySize >= 12)
    val digest = MessageDigest.getInstance("SHA-1")
    for (character in credentials.storePass) {
        digest.update((character.code ushr 8).toByte())
        digest.update(character.code.toByte())
    }
    digest.update("Mighty Aphrodite".toByteArray(Charsets.US_ASCII))
    digest.update(bytes, 0, bodySize)
    require(MessageDigest.isEqual(digest.digest(), bytes.copyOfRange(bodySize, bytes.size)))

    // Validate all lengths against the bounded, authenticated store before allocation.
    val input = DataInputStream(ByteArrayInputStream(bytes, 0, bodySize))
    require(input.readInt() == JKS_MAGIC)
    val version = input.readInt()
    require(version == 1 || version == 2)
    val entries = input.readInt()
    require(entries in 0..input.available() / 18)

    val requested = credentials.alias
    val canonical = canonicalJksAlias(requested)
    val legacy = legacyAliasLocales.map { requested.lowercase(it) }
    val seen = mutableSetOf<String>()
    var encrypted: ByteArray? = null
    val chain = mutableListOf<X509Certificate>()
    val factory = CertificateFactory.getInstance("X.509")
    fun field(keep: Boolean): ByteArray? {
        val size = input.readInt()
        require(size in 1..input.available())
        if (keep) return ByteArray(size).also { input.readFully(it) }
        require(input.skipBytes(size) == size)
        return null
    }
    repeat(entries) {
        val type = input.readInt()
        val alias = input.readUTF()
        require(seen.add(alias))
        // Older generators lowercased with the device locale. Reject ambiguous matches.
        val match = canonicalJksAlias(alias) == canonical || alias in legacy
        if (match) require(type == 1 && encrypted == null)
        input.readLong()
        val count = when (type) {
            1 -> {
                val key = field(match)
                if (match) encrypted = key
                input.readInt()
            }
            2 -> 1
            else -> throw InvalidSigningKeyException()
        }
        require(count in 0..input.available() / 4)
        repeat(count) {
            if (version == 2) {
                val format = input.readUTF()
                if (match) require(format.equals("X.509", true) || format.equals("X509", true))
            }
            field(match)?.let { chain.add(factory.generateCertificate(it.inputStream()) as X509Certificate) }
        }
    }
    require(input.available() == 0 && chain.isNotEmpty())
    val info = EncryptedPrivateKeyInfo.getInstance(requireNotNull(encrypted))
    val password = credentials.keyPass.toByteArray(Charsets.UTF_16BE)
    val encoded = try {
        LegacyKeyProtector(password).recover(info)
    } finally {
        password.fill(0)
    }
    try {
        val algorithm = chain.first().publicKey.algorithm
        val key = KeyFactory.getInstance(algorithm).generatePrivate(PKCS8EncodedKeySpec(encoded))
        return LoadedSigningKey(key, chain)
    } finally {
        encoded.fill(0)
    }
}

private fun ByteArray.sha256(): String = MessageDigest.getInstance("SHA-256")
    .digest(this).toHex()

private fun File.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().use { source ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = source.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().toHex()
}

private fun ByteArray.toHex() = joinToString("") { "%02X".format(it) }
