package com.nekolaska.editor

import com.nekolaska.config.ProjectConfig
import com.nekolaska.io.FileMutationEngine
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** Passive metadata for the Lua UI. Only an absent marker permits legacy discovery. */
object NeLuaConfig {
    @JvmStatic fun present(rootPath: String): Boolean =
        !Files.notExists(File(rootPath, "nelua.json").toPath(), NOFOLLOW_LINKS)

    @JvmStatic fun validate(text: String): String? = ProjectConfig.diagnose(text)?.message

    internal fun checkBuffer(text: String): Info {
        val issue = ProjectConfig.diagnose(text)
        return Info(error = issue?.message, line = issue?.line)
    }

    class Info internal constructor(config: ProjectConfig? = null, val icon: String? = null,
                                     val error: String? = null, val line: Int? = null,
                                     internal val version: String? = null) {
        val appName = config?.appName
        val packageName = config?.packageName
        val versionName = config?.versionName
        val versionCode = config?.versionCode?.toString()
        val runtime = config?.runtime?.id
        val trustedJava = config?.trustedJava == true
    }

    @JvmStatic fun read(rootPath: String): Info? {
        val root = File(rootPath)
        val marker = root.resolve("nelua.json")
        return try {
            if (!present(rootPath)) return null
            if (Files.isSymbolicLink(root.toPath()) || !Files.isRegularFile(marker.toPath(), NOFOLLOW_LINKS))
                return Info(error = "nelua.json：需要工程内的普通文件")
            val file = FileMutationEngine.inspect(marker.path, null, ProjectConfig.MAX_BYTES, allowDirectory = false)
            val bytes = file.bytes
                ?: return Info(error = "nelua.json：无法读取或超过 64 KiB")
            val config = try {
                ProjectConfig.parse(bytes)
            } catch (invalid: ProjectConfig.Invalid) {
                return Info(error = invalid.message, line = invalid.locate(bytes.decodeToString()).line, version = file.version)
            }
            val icon = config.icon?.takeIf(ProjectResources::imageAllowed)?.let { path ->
                val candidate = root.canonicalFile.resolve(path)
                if (candidate.canonicalFile == candidate && Files.isRegularFile(candidate.toPath(), NOFOLLOW_LINKS))
                    candidate.path else null
            }
            Info(config, icon, version = file.version)
        } catch (invalid: IllegalArgumentException) {
            Info(error = invalid.message ?: "nelua.json：配置无效")
        } catch (_: Exception) {
            Info(error = "nelua.json：无法读取或已改变")
        }
    }
}
