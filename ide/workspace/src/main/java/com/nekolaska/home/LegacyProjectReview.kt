package com.nekolaska.home

import com.nekolaska.data.InitConfigContract
import com.nekolaska.data.InitField
import com.nekolaska.editor.LuaAst
import com.nekolaska.editor.LuaAstParser
import com.nekolaska.io.AuthorizedProjectDirectory
import com.nekolaska.language.ApplicationModules
import com.nekolaska.language.LuaLexer
import com.nekolaska.language.LuaToken
import com.nekolaska.language.RunSnapshot
import java.util.Locale

/** Collect only evidence for the conversion form. Do not try to emulate an old host. */
internal class LegacyProjectReview {
    private var metadata = emptyMap<String, String>()
    private var configOnly = false
    private var mayLoadInit = false
    private val imports = mutableSetOf<String>()
    private val modules = mutableSetOf<String>()
    private val risks = LegacyProjectRisks()
    private val dependencies = linkedMapOf<String, String>()
    private var dynamic: String? = null
    private val unknownPaths = mutableListOf<String>()
    private var unreadableModule: String? = null
    private var iconBytes = 0
    private var assetBytes = 0
    private var assetCount = 0
    private var initBytes = 0
    private var analysisRemaining = ApplicationModules.MAX_BYTES
    private val deferred = mutableListOf<String>()

    fun accept(name: String, bytes: ByteArray) {
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (extension != "lua") {
            assetBytes += bytes.size
            assetCount++
        }
        if (name == "icon.png" && bytes.size >= 8 &&
            String(bytes, 0, 8, Charsets.ISO_8859_1) == "\u0089PNG\r\n\u001a\n") iconBytes = bytes.size
        val text = ProjectContent.check(name, bytes, legacy = true) ?: return
        if (extension != "lua") {
            if (extension in setOf("aly", "luaj", "js", "kt", "java")) mayLoadInit = true
            return
        }
        if (name != LegacyProjectCopy.INIT && bytes.size > minOf(analysisRemaining, LuaLexer.MAX_BYTES)) {
            mayLoadInit = true
            deferred.add(name)
            return
        }
        if (name != LegacyProjectCopy.INIT) analysisRemaining -= bytes.size
        if (name == LegacyProjectCopy.INIT) {
            initBytes = bytes.size
            require(!sensitive.containsMatchIn(text)) { "init.lua 可能含密码、签名或密钥，请先手动整理" }
            metadata = try { InitConfigContract.literalMetadata(text) }
            catch (_: IllegalArgumentException) { emptyMap() }
        }
        val module = ApplicationModules.name(name)
        if (module == null || !modules.add(module)) {
            mayLoadInit = true
            unknownPaths.add(name)
        }
        try {
            val tokens = LuaLexer.tokenize(text)
            if (name == LegacyProjectCopy.INIT) {
                for ((index, token) in tokens.withIndex()) {
                    if (token.kind != "string" || tokens.getOrNull(index + 1)?.text != "]" ||
                        tokens.getOrNull(index + 2)?.text != "=") continue
                    // An undecodable escaped key could conceal a credential name.
                    val key = token.literal as? String
                    require(key != null && !secretName.matches(key)) {
                        "init.lua 有无法识别或敏感的字段名，请先手动整理"
                    }
                }
                configOnly = isStaticConfiguration(tokens)
                risks.configuration(text, tokens)
            } else {
                val tree = LuaAstParser.parse(tokens)
                if (tree == null) {
                    risks.unparsedImports(name, tokens)
                    unresolved(name)
                } else {
                    val calls = ApplicationModules.imports(tokens, tree)
                    calls.mapNotNullTo(imports) { it.module }
                    for (call in calls) {
                        val moduleName = call.module
                        val site = "$name:${call.line}"
                        if (moduleName == null) {
                            if (dynamic == null) dynamic = site
                        } else if (dependencies.size < ApplicationModules.MAX_MODULES + 4) {
                            dependencies.putIfAbsent(moduleName, site)
                        }
                    }
                    risks.source(name, tokens, tree)
                    if (calls.any { it.module == null } || calls.size != tokens.count { it.text == "require" } ||
                        tokens.any { it.text in loaders }) mayLoadInit = true
                }
            }
        } catch (_: IllegalStateException) {
            unresolved(name)
        } catch (_: StackOverflowError) {
            unresolved(name)
        }
    }

    private fun unresolved(name: String) {
        mayLoadInit = true
        if (unreadableModule == null) unreadableModule = name
    }

    private fun isStaticConfiguration(tokens: List<LuaToken>): Boolean {
        if (metadata.isEmpty()) return false
        val tree = LuaAstParser.parse(tokens) ?: return false
        return tree.statements.all { statement ->
            if (statement !is LuaAst.Assign || statement.op != "=") return@all false
            val target = statement.targets.singleOrNull() as? LuaAst.Name ?: return@all false
            val key = tokens[target.start].text
            if (key !in fields) return@all false
            when (val value = statement.values.singleOrNull()) {
                is LuaAst.Literal -> tokens[value.start].text != "..."
                is LuaAst.Table -> key == "user_permission" && value.fields.all { entry ->
                    entry.key == null && entry.value is LuaAst.Literal && tokens[entry.value.start].kind == "string"
                }
                else -> false
            }
        }
    }

    fun preview(directory: AuthorizedProjectDirectory, versions: Map<String, String>, skipped: Int): LegacyProjectCopy.Preview {
        // Even a literal import might use a legacy relative path or an external loader.
        fun occupied(path: String) = versions.keys.any { it.equals(path, true) || it.startsWith("$path/", true) }
        // Publishing adds the JSON file, optionally a second PNG and possibly
        // moves init.lua from the source budget to the auxiliary-file budget.
        val archive = configOnly && !mayLoadInit && "init" !in imports && modules.containsAll(imports) &&
            !occupied(LegacyProjectCopy.ARCHIVE) && assetCount + 2 <= RunSnapshot.ASSETS &&
            assetBytes + initBytes < RunSnapshot.TOTAL_ASSETS
        val iconConflict = occupied(LegacyProjectCopy.ICON) || versions.keys.any {
            it.equals("assets", true) || it.startsWith("assets/", true) && !it.startsWith("assets/")
        }
        val copyIcon = iconBytes > 0 && !iconConflict && assetCount + (if (archive) 3 else 2) <= RunSnapshot.ASSETS &&
            assetBytes + iconBytes + (if (archive) initBytes else 0) < RunSnapshot.TOTAL_ASSETS
        val checks = buildList {
            if (deferred.isNotEmpty()) add("原样保留，超过静态分析范围：" +
                deferred.joinToString(limit = 4, truncated = "…") +
                "。编译前请拆分源码，或将模型等数据转换为资源并调整读取代码。")
            addAll(risks.warnings(modules))
            if ("res/string/init.lua" in versions)
                add("请将 res/string/init.lua 中的默认字符串整理到 res/values/strings.json，并核对语言覆盖项。")
            val absent = dependencies.filterKeys { it !in modules }
            if (absent.isNotEmpty()) add("工程内未找到对应模块：" + absent.entries.joinToString(limit = 4) {
                val label = it.key.takeIf { key -> key.length <= 120 && moduleName.matches(key) } ?: "非标准路径"
                "$label（${it.value}）"
            })
            dynamic?.let { add("动态 require 需改成静态工程模块名：$it") }
            unreadableModule?.let { add("无法完整分析引用：$it") }
            if (unknownPaths.isNotEmpty()) add("模块路径不受支持或存在冲突：" +
                unknownPaths.joinToString(limit = 4, truncated = "…"))
        }
        val warnings = buildList {
            add("只复制已保存的文件。副本使用默认协程页面，Java 信任和同步界面均关闭。请重新核对权限和主题。")
            if (metadata["package_name"].isNullOrBlank()) add("未能静态确认包名，请手动填写。")
            add(when {
                archive -> "副本中仅含旧配置的 init.lua 将另存为 init.lua.txt。"
                occupied(LegacyProjectCopy.ARCHIVE) -> "init.lua.txt 路径已占用，保留原 init.lua。"
                else -> "保留 init.lua 模块原文，应用配置以 nelua.json 为准。"
            })
            addAll(checks)
            if (skipped > 0) add("已排除 $skipped 个隐藏、缓存、历史、构建或密钥条目。")
            if (copyIcon) add("保留原图标并复制到 assets/icon.png。")
            else if (iconBytes > 0) add(if (iconConflict) "图标路径冲突，保留原文件，请在副本中选择图标。"
                else "资源接近上限，保留原图标文件，暂不设置应用图标。")
        }
        return LegacyProjectCopy.Preview(directory, versions, archive, copyIcon,
            metadata["app_name"] ?: directory.root.fileName.toString(), metadata["package_name"].orEmpty(),
            metadata["ver_name"] ?: "1.0", metadata["ver_code"] ?: "1", warnings, checks)
    }

    private companion object {
        val fields = InitField.entries.flatMapTo(mutableSetOf()) { listOfNotNull(it.key, it.alias) }
        val loaders = setOf("load", "loadfile", "dofile", "loadstring", "import", "_G", "_ENV", "package", "debug")
        val moduleName = Regex("""[A-Za-z_][A-Za-z_0-9]*(?:\.[A-Za-z_][A-Za-z_0-9]*)*""")
        val secretName = Regex(
            "(?:(?:key[_-]?store|store|key|sign(?:ing)?|ks)[_-]?)?(?:pass(?:wd|word)?|pwd)" +
                "|(?:sign(?:ing)?|private|secret|api|access)[_-]?key|key[_-]?store(?:[_-]?(?:file|path))?" +
                "|store[_-]?file|key[_-]?alias|secret|(?:api[_-]?|access[_-]?)?token",
            RegexOption.IGNORE_CASE
        )
        val sensitive = Regex("""\b(?:${secretName.pattern})\b[\s'"\]]*=""", RegexOption.IGNORE_CASE)
    }
}
