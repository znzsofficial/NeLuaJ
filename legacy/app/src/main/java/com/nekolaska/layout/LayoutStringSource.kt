package com.nekolaska.layout

import com.nekolaska.io.FileMutationEngine
import com.nekolaska.ktx.io.LuaConfigParser
import org.luaj.LuaTable
import org.luaj.LuaValue
import java.io.File

/** Finds the project's visible string declaration without executing its resource files again. */
object LayoutStringSource {
    private val languageName = Regex("[A-Za-z0-9_]+(?:-[A-Za-z0-9_]+)*")
    private val resourceKey = Regex("[A-Za-z_][A-Za-z0-9_]*")
    private val newline = Regex("\r\n|\n\r|\r|\n")

    @JvmStatic
    fun locate(projectDir: String, language: String, key: String, displayed: String): LuaValue {
        if (!languageName.matches(language) || !resourceKey.matches(key)) return LuaValue.NIL
        return try {
            findDeclaration(File(projectDir).canonicalFile, language, key, displayed)
        } catch (_: Exception) {
            LuaValue.NIL
        }
    }

    private fun findDeclaration(project: File, language: String, key: String, displayed: String): LuaValue {
        // res loads init.lua first, then exactly the selected language. Look for the override first.
        val directory = project.resolve("res/string")
        if (directory.canonicalFile != directory || !directory.isDirectory) return LuaValue.NIL
        for (name in listOf(language, "init").distinct()) {
            val file = directory.resolve("$name.lua")
            if (file.canonicalFile != file) return LuaValue.NIL
            val snapshot = FileMutationEngine.inspect(file.path, directory = null, allowDirectory = false)
            if (snapshot.kind == "missing") continue
            val source = snapshot.bytes?.let(FileMutationEngine::decodeUtf8) ?: return LuaValue.NIL
            val keyStart = LuaConfigParser.stringDeclaration(source, key, displayed) ?: continue
            val line = 1 + newline.findAll(source.substring(0, keyStart)).count()
            return LuaTable().apply {
                set("path", file.path)
                set("line", line)
                set("version", snapshot.version)
            }
        }
        return LuaValue.NIL
    }
}
