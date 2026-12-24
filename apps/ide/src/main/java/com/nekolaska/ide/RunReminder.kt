package com.nekolaska.ide

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import com.nekolaska.config.ProjectConfig

/** Local acknowledgement only. Never grants Android permissions or enables Java. */
internal class RunReminder(context: Context) {
    private val prefs = context.getSharedPreferences("run-reminders", Context.MODE_PRIVATE)
    var enabled: Boolean
        get() = prefs.getBoolean("enabled", true)
        set(value) { prefs.edit().putBoolean("enabled", value).apply() }

    fun needsConfirmation(scope: RunScope) =
        scope.shouldAsk(enabled, prefs.getString(scope.key, null))

    fun remember(scope: RunScope) = prefs.edit().putString(scope.key, scope.fingerprint).apply()
    fun reset() = prefs.edit().clear().apply()

    companion object {
        fun sharedFiles(context: Context) = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
            else context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }
}

internal class RunScope(identity: ProjectIdentity, stamp: String, config: ProjectConfig,
                        javaSources: Boolean, sharedFiles: Boolean,
                        libraries: Map<String, String> = emptyMap()) {
    val key = identity.key
    val synchronousUi = config.experimentalSyncUi
    val trustedJava = config.trustedJava
    val fingerprint = DeckHistory.digest(buildString {
        fun field(value: Any) {
            val text = value.toString()
            append(text.length).append(':').append(text)
        }
        field(stamp)
        field(config.packageName)
        field(config.runtime.id)
        field(config.trustedJava)
        field(config.experimentalSyncUi)
        field(javaSources)
        field(sharedFiles)
        field(config.permissions.size)
        config.permissions.sorted().forEach { field(it) }
        config.endpoints.toSortedMap().forEach { (name, url) -> field(name); field(url) }
        if (libraries.isNotEmpty()) {
            field("libs/")
            field(libraries.size)
            libraries.toSortedMap().forEach { (path, version) -> field(path); field(version) }
        }
    })

    val details = buildString {
        if (config.trustedJava) append("\n此工程已配置 Java 访问，可以调用 Android API。")
        if (javaSources) append("\n工程包含 Java 源码。")
        if (libraries.isNotEmpty()) append("\n工程包含 ${libraries.size} 个本地库，可执行其中的 Java 代码：\n")
            .append(libraries.keys.sorted().joinToString("\n"))
        if (sharedFiles) append("\nIDE 已有共享目录访问权限。")
        if (config.permissions.isNotEmpty()) append("\n工程声明权限：").append(config.permissions.joinToString())
    }

    fun shouldAsk(enabled: Boolean, remembered: String?): Boolean =
        enabled && remembered != fingerprint
}
