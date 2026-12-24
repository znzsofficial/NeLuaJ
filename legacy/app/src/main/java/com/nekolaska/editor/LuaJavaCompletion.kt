package com.nekolaska.editor

import org.luaj.LuaTable
import org.luaj.LuaValue

/** Compatibility bridge for the existing LuaJ++ popup. Preserve one-based rows
 * and omit unavailable fields, including insertion for signature-only hints. */
object LuaJavaCompletion {
    @JvmStatic fun complete(text: String, caret: Int): LuaValue {
        val result = EditorCompletion.complete(text, caret) ?: return LuaValue.NIL
        return popup(result)
    }

    internal fun popup(result: EditorCompletion.Result): LuaTable {
        return LuaTable().apply {
            set("java", LuaValue.TRUE)
            set("popupRows", LuaValue.TRUE)
            set("start", result.start)
            result.rows.forEachIndexed { position, row ->
                set(position + 1, LuaTable().apply {
                    set("label", row.label)
                    set("selectable", LuaValue.valueOf(row.insert != null))
                    set("kind", when {
                        row.insert == null -> "signature"
                        '(' in row.label -> "method"
                        else -> "field"
                    })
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
