package com.androlua

import github.znzsofficial.neluaj.R
import org.luaj.Globals
import org.luaj.LuaTable
import org.luaj.LuaValue
import java.io.File

/** The explicit run path retains legacy execution in its separate Lua environment. */
internal class ProjectInitRuntime private constructor(
    private val environment: LuaTable,
    private val returned: LuaTable?
) {
    val appName: String? get() = field("app_name", "appname", LuaValue::isstring)?.tojstring()
    val debuggable: Boolean? get() = field("debug_mode", "debugmode", LuaValue::isboolean)?.toboolean()

    fun themeResource(): Int? {
        field("NeLuaJ_Theme", accepts = LuaValue::isstring)?.let {
            return R.style::class.java.getField(it.tojstring()).getInt(null)
        }
        val legacy = field("theme", accepts = { it.isint() || it.isstring() }) ?: return null
        if (legacy.isint()) return legacy.toint()
        val name = legacy.tojstring()
        if (name.startsWith("Theme_NeLuaJ_")) return R.style::class.java.getField(name).getInt(null)
        return android.R.style::class.java.getField(name.removePrefix("android.R.style.")).getInt(null)
    }

    private fun field(key: String, alias: String? = null, accepts: (LuaValue) -> Boolean): LuaValue? {
        fun read(table: LuaTable): LuaValue? {
            val primary = table.rawget(key)
            if (accepts(primary)) return primary
            return alias?.let(table::rawget)?.takeIf(accepts)
        }
        return returned?.let(::read) ?: read(environment)
    }

    companion object {
        @JvmStatic
        fun load(globals: Globals, path: String): ProjectInitRuntime {
            val environment = LuaTable()
            val result = loadChunk(globals, path, environment).call()
            return ProjectInitRuntime(environment, result as? LuaTable)
        }

        fun loadChunk(globals: Globals, path: String, environment: LuaValue): LuaValue =
            File(path).inputStream().buffered().use { stream ->
                // Ignore a text BOM in the loader; leave the original bytes and binary chunks intact.
                stream.mark(3)
                if (stream.read() != 0xef || stream.read() != 0xbb || stream.read() != 0xbf) stream.reset()
                globals.load(stream, "@$path", "bt", environment)
            }
    }
}
