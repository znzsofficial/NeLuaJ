package com.nekolaska.editor

import org.luaj.LuaTable
import org.luaj.LuaValue

/** Expose the native vocabulary to the existing one-based Lua controller. */
class LuaVocabulary {
    private val index = EditorVocabulary()
    fun addNames(values: Array<String>) = apply { index.addNames(values) }
    fun addClasses(values: List<String>) = apply { index.addClasses(values) }
    fun addPackage(name: String, values: Array<String>) = apply { index.addPackage(name, values) }
    fun publish() = index.publish()
    fun isReady() = index.isReady()

    fun completeClass(text: String, caret: Int): LuaValue {
        val choices = index.completeClass(text, caret) ?: return LuaValue.NIL
        return LuaTable().apply {
            set("java", LuaValue.TRUE)
            set("start", choices.start)
            set("finish", choices.end)
            choices.names.forEachIndexed { i, path ->
                set(i + 1, LuaTable().apply {
                    set("kind", "class")
                    set("label", path)
                    set("insert", path)
                    set("caret", path.length + caret - choices.end)
                })
            }
        }
    }

    fun complete(text: String, caret: Int): LuaValue {
        val choices = index.complete(text, caret) ?: return LuaValue.NIL
        return LuaTable().apply {
            set("start", choices.start)
            set("vocabulary", LuaValue.TRUE)
            choices.names.forEachIndexed { n, name -> set(n + 1, LuaValue.valueOf(name)) }
        }
    }
}
