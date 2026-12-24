package com.nekolaska.apk

import android.content.pm.PackageInfo
import android.os.Build

import com.android.apksig.ApkVerifier
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.zip.ZipFile

internal data class ApkIdentity(val packageName: String, val versionName: String?, val versionCode: Long)

@Suppress("DEPRECATION")
internal fun PackageInfo.identity() = ApkIdentity(
    packageName,
    versionName,
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) longVersionCode else versionCode.toLong()
)

// android:versionCodeMajor's binary XML ID, independent of the device doing the build.
private const val VERSION_CODE_MAJOR_ID = 0x01010576

/** Only the APK is handed off; its standalone signature and identity must match the export. */
internal fun verifyHandoffApk(apk: File, expectedApp: ApkIdentity, certificateSha256: String) {
    val result = verifySignatures(apk)
    checkSigner(result.signerCertificates.singleOrNull(), certificateSha256, "APK")
    checkApkIdentity(apk, expectedApp)
}

internal fun checkApkIdentity(apk: File, expectedApp: ApkIdentity) {
    // Read the binary manifest even when this device is below the output APK's minimum SDK.
    val manifest = readBuildManifest(apk)
    val name = manifest.packageName ?: throw IOException("The signed APK has no package name")
    val version = manifest.versionCode ?: throw IOException("The signed APK has no version code")
    val major = manifest.manifestElement?.searchAttributeByResourceId(VERSION_CODE_MAJOR_ID)?.data ?: 0
    val actual = ApkIdentity(name, manifest.versionName, (major.toLong() shl 32) or (version.toLong() and 0xffffffffL))
    if (actual != expectedApp) {
        throw IOException("APK package or version differs from confirmation. Expected $expectedApp; found $actual.")
    }
}

internal fun verifySignatures(apk: File, idsig: File? = null, platform: Int? = null): ApkVerifier.Result {
    val description = if (platform == null) "APK signature" else "APK signature on API $platform"
    val result = try {
        ApkVerifier.Builder(apk).apply {
            if (idsig != null) setV4SignatureFile(idsig)
            if (platform != null) {
                setMinCheckedPlatformVersion(platform)
                setMaxCheckedPlatformVersion(platform)
            }
        }.build().verify()
    } catch (error: Exception) {
        throw IOException("$description verification failed: ${error.message}", error)
    }
    if (!result.isVerified) {
        val details = result.allErrors.joinToString("\n")
        throw IOException("$description verification failed.\n$details".trimEnd())
    }
    return result
}

internal fun checkSigner(certificate: X509Certificate?, expectedSha256: String, signature: String) {
    if (certificate == null) throw IOException("$signature does not have exactly one verified signer")
    val actualDigest = MessageDigest.getInstance("SHA-256").digest(certificate.encoded).hexString()
    if (!actualDigest.equals(expectedSha256, ignoreCase = true)) {
        throw IOException("$signature signing certificate differs from the confirmed certificate")
    }
}

internal fun manifestBytesEqual(before: File, after: File): Boolean {
    fun bytes(apk: File) = ZipFile(apk).use { zip ->
        val entry = requireNotNull(zip.getEntry("AndroidManifest.xml"))
        require(entry.size in 1..1024L * 1024L) { "应用清单大小异常" }
        zip.getInputStream(entry).use { it.readBytes() }
    }
    return bytes(before).contentEquals(bytes(after))
}

internal fun readBuildManifest(apk: File): AndroidManifestBlock = ZipFile(apk).use { zip ->
    val entry = zip.getEntry("AndroidManifest.xml") ?: throw IOException("The APK has no manifest")
    AndroidManifestBlock().apply { zip.getInputStream(entry).use { readBytes(it) } }
}
