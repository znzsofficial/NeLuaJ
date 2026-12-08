package org.luaj.android

import org.luaj.Globals
import org.luaj.LuaError
import org.luaj.LuaTable
import org.luaj.LuaValue
import org.luaj.Varargs
import org.luaj.lib.OneArgFunction
import java.io.File
import java.util.Locale
import kotlin.math.abs

internal class ResourceLanguage(
    private val paths: ResourcePaths,
    private val globals: Globals,
    private val locale: () -> Locale,
) {
    private var selection: Pair<Locale, String>? = null
    private var selecting = false

    fun current(): String {
        val locale = locale()
        selection?.let { if (it.first == locale) return it.second }
        if (selecting) throw LuaError("Recursive locale selection in res/string/default.lua")
        selecting = true
        try {
            val tag = select(locale)
            selection = locale to tag
            return tag
        } finally {
            selecting = false
        }
    }

    private fun select(locale: Locale): String {
        val language = locale.language
        val country = locale.country
        if (country.isNotEmpty()) {
            val regional = "$language-r$country"
            if (paths.file("res/string", "$regional.lua").isFile) return regional
        }
        if (paths.file("res/string", "$language.lua").isFile) return language
        val fallback = paths.file("res/string", "default.lua")
        if (fallback.isFile) {
            val value = globals.loadfile(fallback.absolutePath).call()
            if (value.isstring()) return value.tojstring()
        }
        return "en"
    }
}

internal class ResourceTable(val projectRoot: File?, private val language: ResourceLanguage) : LuaTable() {
    private val languageKey = valueOf("language")
    private var useSelectedLanguage = true

    init {
        super.rawset(languageKey, valueOf(language.current()))
    }

    override fun rawget(key: LuaValue): LuaValue {
        val value = super.rawget(key)
        return if (key.raweq(languageKey)) liveLanguage(value) else value
    }

    override fun next(key: LuaValue): Varargs {
        val entry = super.next(key)
        return if (entry.arg1().raweq(languageKey)) varargsOf(entry.arg1(), liveLanguage(entry.arg(2))) else entry
    }

    override fun rawset(key: LuaValue, value: LuaValue) {
        super.rawset(key, value)
        if (key.raweq(languageKey)) useSelectedLanguage = false
    }

    // Keep `language` visible to rawget and pairs without replacing the Lua table or user overrides.
    private fun liveLanguage(value: LuaValue): LuaValue =
        if (useSelectedLanguage && !value.isnil()) valueOf(language.current()) else value
}

internal abstract class ResourceLookupTable : LuaValue() {
    override fun type(): Int = TTABLE
    override fun typename(): String = "table"
    override fun get(key: LuaValue): LuaValue = get(key.tojstring())
    abstract override fun get(key: String): LuaValue
}

internal open class ResourceOverlay(
    private val paths: ResourcePaths,
    private val globals: Globals,
    private val directory: String,
    private val select: () -> String?,
) : ResourceLookupTable() {
    private var snapshot: Pair<String?, LuaTable>? = null

    override fun get(key: String): LuaValue = checktable()[key]

    override fun checktable(): LuaTable = valuesFor(select())

    protected fun valuesFor(variant: String?): LuaTable {
        snapshot?.let { if (it.first == variant) return it.second }
        val values = LuaTable()
        load("init", values)
        if (variant != null) load(variant, values)
        // Publish only after both chunks succeed, without retaining keys from the old variant.
        snapshot = variant to values
        return values
    }

    private fun load(name: String, values: LuaTable) {
        val file = paths.file(directory, "$name.lua")
        if (file.isFile) globals.loadfile(file.absolutePath, values).call()
    }
}

internal class ResourcePlurals(
    paths: ResourcePaths,
    globals: Globals,
    private val language: ResourceLanguage,
) : ResourceOverlay(paths, globals, "res/plurals", language::current) {
    override fun get(key: String): LuaValue {
        val tag = language.current()
        val value = valuesFor(tag)[key]
        if (!value.istable()) return NIL
        return object : OneArgFunction() {
            override fun call(quantity: LuaValue): LuaValue {
                val count = quantity.toint()
                val table = value.checktable()
                val form = pluralForm(tag, count)
                val template = table[form].takeUnless { it.isnil() } ?: table["other"]
                if (template.isstring()) {
                    val text = template.tojstring()
                    if ("%d" in text) return valueOf(text.replace("%d", count.toString()))
                }
                return template
            }
        }
    }

    private fun pluralForm(language: String, quantity: Int): String {
        if (language.startsWith("ru")) {
            val count = abs(quantity.toLong())
            val last = (count % 10).toInt()
            val lastTwo = (count % 100).toInt()
            return when {
                last == 1 && lastTwo != 11 -> "one"
                last in 2..4 && lastTwo !in 12..14 -> "few"
                last == 0 || last in 5..9 || lastTwo in 11..14 -> "many"
                else -> "other"
            }
        }
        return when (quantity) {
            0 -> "zero"
            1 -> "one"
            2 -> "two"
            else -> "other"
        }
    }
}
