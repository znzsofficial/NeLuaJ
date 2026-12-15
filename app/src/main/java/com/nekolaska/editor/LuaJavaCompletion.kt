package com.nekolaska.editor

import org.luaj.LuaTable
import org.luaj.LuaValue

/** Compatibility bridge for the existing LuaJ++ popup. Preserve one-based rows
 * and omit unavailable fields, including insertion for signature-only hints. */
object LuaJavaCompletion {
    @JvmStatic fun complete(text: String, caret: Int): LuaValue {
        val result = EditorCompletion.complete(text, caret) ?: return LuaValue.NIL
        return LuaTable().apply {
            set("java", LuaValue.TRUE)
            set("start", result.start)
            result.rows.forEachIndexed { position, row ->
                set(position + 1, LuaTable().apply {
                    set("label", row.label)
                    set("detail", row.detail)
                    row.insert?.let { set("insert", it) }
                    row.caret?.let { set("caret", it) }
                    row.index?.let { set("index", it) }
                    row.active?.let { set("active", it) }
                })
            }
        }
    }
}
