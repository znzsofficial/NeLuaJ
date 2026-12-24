package com.nekolaska.apk

import android.os.Bundle
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** Public artifact facts only. Never serialize a signing object, document URI or source snapshot. */
internal data class PackReceipt(val result: PhonePack.Result, val userSigned: Boolean) {
    enum class Stage(val wire: String, val title: String) {
        BUILD("build", "已验证 APK"), RESIGN("resign", "已重新签名并验证 APK"), EXPORT("export", "已导出 APK")
    }

    val type get() = if (userSigned) "用户 PKCS12 签名" else "实验签名"

    fun summary(stage: Stage): String = with(result) {
        buildString {
            append("${stage.title}（$type）")
            codeSha256?.let { append("\n用户代码 SHA-256  $it") }
            append("\n${identity.packageName}  ${identity.versionName} (${identity.versionCode})")
            if (platform.isNotEmpty()) append("\n$platform")
            append("\nAPK SHA-256  $hash\n证书 SHA-256  $certificateSha256")
        }
    }

    fun output(stage: Stage) = Bundle().apply {
        putString("nelua.output", summary(stage))
        putString("nelua.stage", stage.wire)
        putBoolean("nelua.userSigned", userSigned)
    }

    fun save() = Bundle().apply {
        putString("file", result.apk.name)
        putString("name", result.name)
        putString("package", result.identity.packageName)
        putString("version", result.identity.versionName)
        putLong("code", result.identity.versionCode)
        putString("hash", result.hash)
        putString("cert", result.certificateSha256)
        putString("codeSha256", result.codeSha256)
        putString("platform", result.platform)
        putBoolean("signed", userSigned)
    }

    companion object {
        fun restore(cache: File, state: Bundle, checkActive: () -> Unit): PackReceipt {
            fun required(key: String) = requireNotNull(state.getString(key))
            val identity = ApkIdentity(required("package"), state.getString("version"), state.getLong("code"))
            val file = cachedFile(cache, required("file"))
            val code = state.getString("codeSha256")?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }
            val result = PhonePack.Result(file, required("name"), identity, required("hash"), required("cert"),
                codeSha256 = code, platform = state.getString("platform").orEmpty().take(160))
            check(sha256(file, checkActive) == result.hash)
            checkActive()
            verifyHandoffApk(file, result.identity, result.certificateSha256)
            check(state.containsKey("signed"))
            return PackReceipt(result, state.getBoolean("signed"))
        }

        fun cachedFile(cache: File, name: String): File {
            require(name.endsWith(".apk") && '/' !in name && '\\' !in name)
            val folder = cache.resolve("nelua-outputs")
            val file = folder.resolve(name)
            require(Files.isDirectory(folder.toPath(), NOFOLLOW_LINKS) &&
                Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS))
            return file
        }
    }
}
