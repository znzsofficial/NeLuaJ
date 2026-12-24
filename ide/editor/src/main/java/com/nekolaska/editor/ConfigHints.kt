package com.nekolaska.editor

import com.nekolaska.config.JsonSyntax
import com.nekolaska.config.ProjectConfig

/** Probe only the edited key. The same strict parser as ProjectConfig must confirm its root position. */
internal object ConfigHints {
    private val fields = linkedMapOf(
        "appName" to ("应用名称" to "\"\""),
        "packageName" to ("应用包名" to "\"\""),
        "versionName" to ("版本名称" to "\"1.0\""),
        "versionCode" to ("版本号" to "1"),
        "runtime" to ("lite、androidx 或 material" to "\"lite\""),
        "icon" to ("assets 内的 PNG 路径" to "\"\""),
        "minSdk" to ("最低 Android API" to ProjectConfig.MIN_SDK.toString()),
        "targetSdk" to ("目标 Android API" to ProjectConfig.DEFAULT_TARGET_SDK.toString()),
        "orientation" to ("system、portrait 或 landscape" to "\"system\""),
        "edgeToEdge" to ("边到边显示" to "false"),
        "pages" to ("页面与脚本路径" to "{}"),
        "endpoints" to ("网络地址" to "{}"),
        "permissions" to ("申请的权限" to "[]"),
        "trustedJava" to ("仅在信任工程时启用 Java" to "false"),
        "experimentalSyncUi" to ("原生页面需要可信 Java" to "false"),
        "jvmModules" to ("省略自动选择，空数组使用纯 VM" to "[]"),
        "schemaVersion" to ("配置格式版本" to "1")
    )

    fun query(path: String, text: String, caret: Int, inspect: Boolean, revision: Long): NativeCompletion.Result? {
        if (caret !in 0..text.length || text.length > ProjectConfig.MAX_BYTES) return null
        var start = caret
        while (start > 0 && text[start - 1].isLetterOrDigit()) start--
        val prefix = text.substring(start, caret)
        if (!inspect && prefix.isEmpty()) return null
        if (start > 0 && text[start - 1] == '"') start--
        var end = caret
        while (end < text.length && text[end].isLetterOrDigit()) end++
        if (text.getOrNull(end) == '"') end++
        var next = end
        while (next < text.length && text[next].isWhitespace()) next++
        val existing = text.getOrNull(next) == ':'
        val marker = "\"_neluaCaret\""
        val probe = text.replaceRange(start, end, if (existing) marker else "$marker:null")
        var expectedValue = start + marker.length + 1
        if (existing) {
            expectedValue += next - end
            while (expectedValue < probe.length && probe[expectedValue].isWhitespace()) expectedValue++
        }
        val keys = mutableSetOf<String>()
        var root = false
        val check = JsonSyntax.check(probe, { Thread.currentThread().isInterrupted }, ProjectConfig.MAX_BYTES, true) { key, from, _ ->
            if (key == "_neluaCaret" && from == expectedValue) root = true
            keys.add(key)
        }
        if (!root || check?.line != 0) return null
        val rows = fields.mapNotNull { (key, field) ->
            if (key in keys || !key.startsWith(prefix, true)) return@mapNotNull null
            val (label, value) = field
            val insert = if (existing) "\"$key\"" else "\"$key\": $value"
            val cursor = start + insert.length - if (!existing && value in listOf("\"\"", "{}", "[]")) 1 else 0
            NativeCompletion.Row(key, "field", label,
                replacement = NativeCompletion.Replacement(start, end, insert, cursor))
        }
        if (rows.isEmpty()) return null
        return NativeCompletion.Result(path, text, caret, revision, rows, tapReplacement = inspect)
    }
}
