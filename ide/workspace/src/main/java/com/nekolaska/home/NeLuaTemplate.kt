package com.nekolaska.home

import com.nekolaska.config.ProjectConfig
import com.nekolaska.data.InitConfigContract
import com.nekolaska.io.AuthorizedProjectDirectory
import com.nekolaska.language.LuaLexer
import com.nekolaska.layout.RuntimeProfile
import org.json.JSONObject
import java.io.File

/** Render only bundled, explicitly named files. The default remains the legacy manifest's counter. */
object NeLuaTemplate {
    enum class Preset(val title: String, val summary: String, val packageName: String, internal val assets: String) {
        ANDROID("一秒计时", "通过异步点击事件延时更新文字，等待时界面仍可操作", "com.example.timer", "android"),
        STARTER("简洁起步", "一个页面和一份布局，适合从零搭建", "com.example.starter", "starter"),
        COUNTER("计数器", "点击按钮，更新页面上的数字", "com.example.counter", "files"),
        FORM("输入表单", "校验姓名，提交后显示问候语，支持清空重填", "com.example.form", "form"),
        PAGES("多页应用", "从首页打开详情，传入数据并接收结果", "com.example.pages", "pages")
    }

    private val placeholder = Regex("""\{\{([A-Za-z][A-Za-z0-9]*)\}\}|\{\{|\}\}""")

    fun create(directory: File, folderName: String, appName: String, packageName: String,
               read: (String) -> String): File =
        create(AuthorizedProjectDirectory(directory.path), folderName, appName, packageName, { false }, read = read)

    internal fun create(directory: AuthorizedProjectDirectory, folderName: String, appName: String,
                        packageName: String, cancelled: () -> Boolean, preset: Preset = Preset.COUNTER,
                        read: (String) -> String): File =
        create(directory, folderName, appName, packageName, cancelled, preset, RuntimeProfile.LITE, read)

    internal fun create(directory: AuthorizedProjectDirectory, folderName: String, appName: String,
                        packageName: String, cancelled: () -> Boolean, preset: Preset, profile: RuntimeProfile,
                        read: (String) -> String): File {
        require(appName.length in 1..100 && appName == appName.trim() && !appName.endsWith('.') &&
            appName.none { it.isISOControl() || it in "\\/:*?<>|" } && !ProjectTree.reservedName(appName) &&
            Charsets.UTF_8.newEncoder().canEncode(appName) && appName.toByteArray().size <= 180) {
            "请输入有效的应用名，最多 100 个字符且不超过 180 个 UTF-8 字节"
        }
        require(packageName.length <= 126 && InitConfigContract.validPackageName(packageName)) {
            "请输入有效的包名，例如 com.example.app，不能含 Java 保留字"
        }

        fun render(file: String, vararg replacements: Pair<String, String>): ByteArray {
            val directoryName = when {
                file != "nelua.json" -> preset.assets
                preset == Preset.ANDROID || preset == Preset.PAGES -> preset.assets
                else -> "files"
            }
            val source = read("$directoryName/$file.tpl")
            require(source.length <= LuaLexer.MAX_BYTES && source.isNotBlank() && '\u0000' !in source &&
                Charsets.UTF_8.newEncoder().canEncode(source)) { "模板文件不可用：$file" }
            val tokens = replacements.toMap()
            val used = mutableSetOf<String>()
            // Only scan the original. Dollar signs and braces in the label are plain text.
            val text = placeholder.replace(source) { match ->
                val key = match.groupValues[1]
                used.add(key)
                requireNotNull(tokens[key]) { "$file 中的占位符无效：${match.value}" }
            }
            require(used == tokens.keys) { "模板缺少占位符：$file" }
            val output = if (file == "layout.lua" || file == "detail_layout.lua") layout(text, profile) else text
            return output.toByteArray().also { require(it.size <= LuaLexer.MAX_BYTES) { "模板过大：$file" } }
        }

        val base = render("nelua.json", "appNameJson" to JSONObject.quote(appName),
            "packageNameLua" to JSONObject.quote(packageName))
        val config = JSONObject(base.decodeToString()).put("runtime", profile.id).toString(2).plus("\n").toByteArray()
        val parsed = ProjectConfig.parse(config)
        require(parsed.appName == appName && parsed.packageName == packageName && parsed.runtime == profile) {
            "模板中的应用信息不一致"
        }
        require(parsed.trustedJava && parsed.experimentalSyncUi) { "原生页面需要启用 Java 访问和同步界面" }
        // The name rules above exclude backslashes and control characters.
        val quoted = "\"" + appName.replace("\"", "\\\"") + "\""
        val files = linkedMapOf(
            "nelua.json" to config,
            "main.lua" to render("main.lua"),
            "res/layout/main.lua" to when (preset) {
                Preset.FORM, Preset.PAGES -> render("layout.lua")
                else -> render("layout.lua", "appNameLua" to quoted)
            },
            "README.md" to render("README.md", "appNameText" to markdown(appName))
        )
        if (preset == Preset.PAGES) {
            files["detail.lua"] = render("detail.lua")
            files["res/layout/detail.lua"] = render("detail_layout.lua")
        }
        return ProjectTree.publish(directory, folderName, cancelled) { stage ->
            for ((path, bytes) in files) stage.write(path, bytes)
        }
    }

    /** Bundled layouts double as Lite source for the manifest renderer. Rewrite
     * only explicit widget imports and the first name in each static table.
     * Labels, comments, property keys and other string literals are opaque. */
    private fun layout(text: String, profile: RuntimeProfile): String {
        val classes = when (profile) {
            RuntimeProfile.LITE -> return text
            RuntimeProfile.ANDROIDX -> mapOf(
                "android.widget.Button" to "androidx.appcompat.widget.AppCompatButton",
                "android.widget.TextView" to "androidx.appcompat.widget.AppCompatTextView",
                "android.widget.EditText" to "androidx.appcompat.widget.AppCompatEditText"
            )
            RuntimeProfile.MATERIAL -> mapOf(
                "android.widget.Button" to "com.google.android.material.button.MaterialButton",
                "android.widget.TextView" to "com.google.android.material.textview.MaterialTextView",
                "android.widget.EditText" to "com.google.android.material.textfield.TextInputEditText"
            )
        }
        val tokens = LuaLexer.tokenize(text)
        val imports = mutableMapOf<String, String>()
        return buildString {
            var cursor = 0
            for ((i, token) in tokens.withIndex()) {
                val replacement = when (tokens.getOrNull(i - 1)?.text) {
                    "import" -> {
                        val original = token.literal as? String ?: continue
                        val target = classes[original] ?: continue
                        require(target in profile.widgets()) { "运行底包缺少控件 $target" }
                        imports[original.substringAfterLast('.')] = target.substringAfterLast('.')
                        "\"$target\""
                    }
                    "{" -> {
                        if (token.kind != "name" || tokens.getOrNull(i + 1)?.text != ",") continue
                        imports[token.text] ?: continue
                    }
                    else -> continue
                }
                append(text, cursor, token.start)
                append(replacement)
                cursor = token.end
            }
            append(text, cursor, text.length)
        }
    }

    private fun markdown(label: String) = buildString {
        for (char in label) when (char) {
            '&' -> append("&amp;")
            '`', '_', '{', '}', '[', ']', '#', '!' -> append('\\').append(char)
            else -> append(char)
        }
    }
}
