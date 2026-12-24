package com.nekolaska.apk

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

/** Preflight for PhonePack's single-signer APKs. No rotation lineage is emitted.
 * Package visibility can hide an installation. Android still decides every install. */
internal object UpgradeCheck {
    internal data class Target(val name: String, val version: Long, val certificates: Set<String>)

    /** Bind Android's parsed candidate to the artifact that passed the APK verifier. */
    internal fun candidateProblem(candidate: Target, verified: ApkIdentity, signer: String,
                                  minSdk: Int, deviceSdk: Int): String? {
        if (candidate.name != verified.packageName || candidate.version != verified.versionCode)
            return "系统识别的包名或版本码与已验证的 APK 不符，已暂停安装"
        if (candidate.certificates.singleOrNull()?.equals(signer, ignoreCase = true) != true)
            return "系统识别的签名与已验证的 APK 不符，已暂停安装"
        if (deviceSdk < minSdk)
            return "此 APK 至少需要 API $minSdk，当前设备为 API $deviceSdk。请另存后在兼容设备上安装。"
        return null
    }

    internal fun compare(candidate: Target, installed: Target?): String? {
        if (candidate.certificates.size != 1) return "无法确认 APK 的签名证书，请重新打包"
        if (installed == null) return null
        if (candidate.name != installed.name) return "安装目标与 APK 包名不符"
        if (installed.certificates.isEmpty()) return "无法读取已安装应用的签名，已暂停安装"
        if (candidate.certificates != installed.certificates) {
            val current = installed.certificates.joinToString { it.take(16) }
            val next = candidate.certificates.single().take(16)
            return "签名不同，不能覆盖 ${candidate.name}。请用原密钥重新签名或更改包名。\n" +
                "证书 SHA-256 前缀\n已安装  $current\n待安装  $next"
        }
        if (candidate.version < installed.version)
            return "版本码 ${candidate.version} 低于已安装的 ${installed.version}，请在工程设置中提高版本码"
        return null
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.target(): Target {
        val current = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
        val fingerprints = current.orEmpty().mapTo(sortedSetOf()) { certificate ->
            MessageDigest.getInstance("SHA-256").digest(certificate.toByteArray()).hexString()
        }
        val app = identity()
        return Target(app.packageName, app.versionCode, fingerprints)
    }

    /** Called on IO immediately before sharing the immutable, previously verified artifact. */
    @Suppress("DEPRECATION")
    fun blockReason(context: Context, result: PhonePack.Result, checkActive: () -> Unit): String? {
        if (sha256(result.apk, checkActive) != result.hash) return "APK 已变化，请重新打包"
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
            else PackageManager.GET_SIGNATURES
        val info = pm.getPackageArchiveInfo(result.apk.absolutePath, flags)
            ?: return "无法读取 APK 身份，请重新打包"
        val candidate = info.target()
        val minSdk = info.applicationInfo?.minSdkVersion ?: return "无法读取 APK 的最低系统版本"
        candidateProblem(candidate, result.identity, result.certificateSha256, minSdk, Build.VERSION.SDK_INT)
            ?.let { return it }
        checkActive()
        val installed = try { pm.getPackageInfo(candidate.name, flags).target() }
            catch (_: PackageManager.NameNotFoundException) { null }
        return compare(candidate, installed)
    }
}
