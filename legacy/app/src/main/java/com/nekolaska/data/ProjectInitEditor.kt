package com.nekolaska.data

import com.androlua.activity.LuaBytecodeCompiler
import com.nekolaska.io.FileMutationEngine
import org.json.JSONObject
import org.luaj.LuaTable
import org.luaj.LuaValue.valueOf
import java.io.File

/** Lua bridge for project settings. Passive callers never evaluate project code. */
object ProjectInitEditor {
    fun explicitMetadata(projectDir: String): LuaTable = report {
        val raw = InitConfigContract.readSource(directory(projectDir).resolve("init.lua"))
        val metadata = InitConfigContract.literalMetadata(raw)
        LuaTable().apply {
            set("ok", valueOf(true))
            set("values", LuaTable().apply {
                metadata.forEach { (key, value) -> set(key, valueOf(value)) }
            })
        }
    }

    fun summary(projectDir: String): LuaTable = report {
        val folder = directory(projectDir)
        val raw = InitConfigContract.readSource(folder.resolve("init.lua"))
        try {
            success(InitConfigContract.read(raw, folder.name))
        } catch (error: InitConfigException) {
            failure("invalid", error.issue).apply {
                val identity = runCatching { InitConfigContract.literalMetadata(raw) }.getOrNull()
                if (identity != null) {
                    set("values", LuaTable().apply {
                        identity["app_name"]?.let { set("app_name", valueOf(it)) }
                        identity["package_name"]?.let { set("package_name", valueOf(it)) }
                    })
                }
            }
        }
    }

    fun open(projectDir: String): LuaTable = report {
        val folder = directory(projectDir)
        val snapshot = observe(folder)
        val document = InitConfigContract.read(source(snapshot), folder.name)
        checkSyntax(document.source)
        success(document, snapshot.version)
    }

    fun save(projectDir: String, expectedVersion: String, fields: LuaTable): LuaTable = report {
        val folder = directory(projectDir)
        val snapshot = observe(folder)
        if (snapshot.version != expectedVersion) return@report conflict()

        val document = InitConfigContract.read(source(snapshot), folder.name)
        val edited = document.edit(formValues(fields))
        checkSyntax(edited.source)
        if (edited === document) return@report success(document, snapshot.version)

        val result = JSONObject(FileMutationEngine.saveText("", snapshot.path.toString(), edited.source, expectedVersion))
        when (result.optString("outcome")) {
            "committed" -> success(edited, result.getString("version"), changed = true)
            "partial" -> {
                // A late failure after publication is a success only if those exact bytes are still on disk.
                val actual = observe(folder)
                if (source(actual) == edited.source) success(edited, actual.version, changed = true) else conflict()
            }
            else -> {
                val error = result.optJSONObject("error")
                when (error?.optString("code")) {
                    "CONFLICT" -> conflict()
                    "BUSY", "LOCK_REQUIRED" -> failure("busy")
                    else -> failure("io", InitConfigIssue(null, 0, 0,
                        error?.optString("message").orEmpty().ifBlank { "Cannot save init.lua" }))
                }
            }
        }
    }

    fun normalizePermission(name: String): String? = InitConfigContract.normalizePermission(name)

    private fun directory(path: String): File = File(path).also {
        require(path.isNotEmpty() && it.isDirectory) { "Project folder is unavailable" }
    }

    private fun observe(folder: File) = FileMutationEngine.inspect(
        folder.resolve("init.lua").absolutePath, directory = null,
        maxBytes = InitConfigContract.MAX_SOURCE_BYTES, allowDirectory = false
    )

    private fun source(snapshot: FileMutationEngine.Observation): String {
        if (snapshot.kind == "missing") return ""
        return requireNotNull(snapshot.bytes?.let(FileMutationEngine::decodeUtf8)) { "Expected UTF-8 in init.lua" }
    }

    private fun checkSyntax(source: String) {
        LuaBytecodeCompiler.checkSyntax(source, "init.lua")?.let { (message, line) ->
            throw InitConfigException(InitConfigIssue(null, line ?: 0, 0, message))
        }
    }

    private fun formValues(fields: LuaTable): ProjectInitValues {
        fun text(key: String) = fields.get(key).checkjstring()
        fun number(key: String) = text(key).trim().toIntOrNull()
            ?: throw InitConfigException(InitConfigIssue(key, 0, 0, "Expected a whole number"))
        val permissions = fields.get("user_permission").checktable()
        return ProjectInitValues(
            appName = text("app_name"),
            packageName = text("package_name"),
            versionName = text("ver_name"),
            versionCode = number("ver_code"),
            debuggable = fields.get("debug_mode").checkboolean(),
            targetSDK = number("target_sdk"),
            minSDK = number("min_sdk"),
            theme = text("NeLuaJ_Theme"),
            userPermission = (1..permissions.length()).map { permissions.get(it).checkjstring() }
        )
    }

    private fun success(document: InitConfigDocument, version: String? = null, changed: Boolean = false) = LuaTable().apply {
        set("ok", valueOf(true))
        set("changed", valueOf(changed))
        version?.let { set("version", valueOf(it)) }
        val config = document.values
        set("values", LuaTable().apply {
            set("app_name", valueOf(config.appName))
            set("package_name", valueOf(config.packageName))
            set("ver_name", valueOf(config.versionName))
            set("ver_code", valueOf(config.versionCode))
            set("min_sdk", valueOf(config.minSDK))
            set("target_sdk", valueOf(config.targetSDK))
            set("debug_mode", valueOf(config.debuggable))
            set("NeLuaJ_Theme", valueOf(config.theme))
            set("user_permission", LuaTable().apply {
                config.userPermission.forEachIndexed { index, name -> set(index + 1, valueOf(name)) }
            })
        })
        set("diagnostics", LuaTable().apply {
            document.validationErrors().forEachIndexed { index, issue -> set(index + 1, issue.toLua()) }
        })
    }

    private inline fun report(action: () -> LuaTable): LuaTable = try {
        action()
    } catch (error: InitConfigException) {
        failure("invalid", error.issue)
    } catch (error: Exception) {
        failure("io", InitConfigIssue(null, 0, 0, error.message ?: "Cannot read init.lua"))
    }

    private fun conflict() = failure("conflict")

    private fun failure(code: String, issue: InitConfigIssue? = null) = LuaTable().apply {
        set("ok", valueOf(false))
        set("code", valueOf(code))
        issue?.let { set("issue", it.toLua()) }
    }

    private fun InitConfigIssue.toLua() = LuaTable().apply {
        key?.let { set("field", valueOf(it)) }
        set("line", valueOf(line))
        set("detail", valueOf(this@toLua.toString().take(800)))
    }
}
