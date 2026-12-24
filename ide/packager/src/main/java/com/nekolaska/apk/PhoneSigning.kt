package com.nekolaska.apk

import com.android.apksig.ApkSigner
import java.io.File
import java.io.InputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.X509Certificate
import java.security.interfaces.DSAKey
import java.util.UUID
import java.util.concurrent.CancellationException

internal fun signApk(input: File, output: File, v1Name: String, key: PrivateKey, chain: List<X509Certificate>) {
    require(input.canonicalFile != output.canonicalFile) { "Signing requires a separate output APK" }
    val signer = ApkSigner.SignerConfig.Builder(v1Name, key, chain).build()
    val minimum = requireNotNull(readBuildManifest(input).minSdkVersion) { "APK 缺少最低 SDK" }
    ApkSigner.Builder(listOf(signer)).setInputApk(input).setOutputApk(output)
        .setMinSdkVersion(minimum)
        .setV1SigningEnabled(true).setV2SigningEnabled(true).setV3SigningEnabled(true)
        .setV4SigningEnabled(false).setV4ErrorReportingEnabled(false).setVerityEnabled(false)
        .build().sign()
}

/** One user-selected identity. No path, preferences, password or fallback to the test key. */
internal class PhoneSigning private constructor(
    val alias: String,
    private val key: PrivateKey,
    private val chain: List<X509Certificate>
) {
    val certificateSha256: String = MessageDigest.getInstance("SHA-256").digest(chain.first().encoded).hexString()

    fun sign(input: File, output: File) = signApk(input, output, "NELUA", key, chain)

    companion object {
        private const val LIMIT = 2 * 1024 * 1024
        private val newAlias = Regex("[A-Za-z0-9._-]{1,64}")

        private inline fun <T> checked(message: String, task: () -> T): T = try {
            task()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Provider messages may disclose details of the imported key store.
            throw IllegalArgumentException(message)
        }

        /** Caller owns the stream. Both mutable passwords are consumed on every exit. */
        fun open(input: InputStream, alias: String, password: CharArray, keyPassword: CharArray = password): PhoneSigning {
            try {
                require(password.size <= 1024 && keyPassword.size <= 1024) { "密码过长" }
                val store = readStore(input, password)
                // Unicode ignoreCase alone can match a different alias (e.g. dotless ı and i).
                require(alias.isEmpty() || store.isKeyEntry(alias)) { "找不到对应私钥，请检查别名" }
                val aliases = store.aliases().asSequence().filter(store::isKeyEntry)
                    .filter { alias.isEmpty() || it.equals(alias, ignoreCase = true) }.take(2).toList()
                require(aliases.isNotEmpty()) { "找不到对应私钥，请检查别名" }
                require(aliases.size == 1) { "存在多个密钥，请指定唯一的私钥别名" }
                val name = aliases.single()
                val key = checked("私钥密码不正确或密钥不受支持") {
                    store.getKey(name, keyPassword) as PrivateKey
                }
                val chain = checked("缺少有效的 X.509 证书链") {
                    store.getCertificateChain(name).map { it as X509Certificate }.also { require(it.isNotEmpty()) }
                }
                checked("私钥与证书不匹配或签名算法不受支持") {
                    val publicKey = chain.first().publicKey
                    val algorithm = when (publicKey.algorithm.uppercase()) {
                        "RSA" -> "SHA256withRSA"
                        "EC", "ECDSA" -> "SHA256withECDSA"
                        "DSA" -> if ((publicKey as DSAKey).params.q.bitLength() <= 160) "SHA1withDSA" else "SHA256withDSA"
                        else -> error("unsupported")
                    }
                    val challenge = UUID.randomUUID().toString().toByteArray()
                    val proof = Signature.getInstance(algorithm).run {
                        initSign(key)
                        update(challenge)
                        sign()
                    }
                    Signature.getInstance(algorithm).run {
                        initVerify(publicKey)
                        update(challenge)
                        require(verify(proof))
                    }
                }
                return PhoneSigning(name, key, chain)
            } finally {
                password.fill('\u0000')
                keyPassword.fill('\u0000')
            }
        }

        private fun readStore(input: InputStream, password: CharArray): KeyStore {
            val bytes = ByteArray(LIMIT + 1)
            try {
                var count = 0
                while (count < bytes.size) {
                    val read = input.read(bytes, count, bytes.size - count)
                    if (read < 0) break
                    require(read > 0) { "无法读取密钥文件" }
                    count += read
                }
                require(count <= LIMIT) { "密钥文件不能超过 2 MiB" }
                // Some JVM providers transparently accept JKS via the PKCS12 API.
                require(count > 0 && bytes[0] == 0x30.toByte()) { "请选择 PKCS12 格式的密钥文件" }
                return checked("无法打开 PKCS12，请检查文件、密码和设备支持的加密算法") {
                    KeyStore.getInstance("PKCS12").apply { load(bytes.inputStream(0, count), password) }
                }
            } finally {
                bytes.fill(0)
            }
        }

        /** Generate entirely in memory. Only the encrypted PKCS12 goes back to the SAF writer. */
        fun generate(alias: String, password: CharArray): ByteArray {
            try {
                require(newAlias.matches(alias)) { "别名限 1 到 64 位英文字母、数字、点、下划线或短横线" }
                require(password.size in 8..1024) { "密码长度需为 8 到 1024 位" }
                return checked("无法生成 PKCS12，请检查设备支持的密码字符和加密算法") {
                    val bytes = generateSigningStore(alias, password, "NeLua", "NeLua", "CN", 365 * 60)
                    open(bytes.inputStream(), alias, password.copyOf())
                    bytes
                }
            } finally {
                password.fill('\u0000')
            }
        }
    }
}
