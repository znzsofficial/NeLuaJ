package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*

/** Only unambiguous field names. Computed expressions never run in the editor. */
object TableKeys {
    fun name(field: Field, tokens: List<LuaToken>): String? {
        val key = field.key ?: return null
        val token = tokens[key.start]
        return when {
            !field.computed && key is Name -> token.text
            field.computed && key is Literal && token.kind == "string" &&
                token.text.first() in "\"'" && '\\' !in token.text -> token.literal as? String
            else -> null
        }?.takeIf { it.length <= 128 }
    }

    fun duplicates(table: Table, tokens: List<LuaToken>, report: (Int, Int) -> Unit) {
        val first = hashMapOf<String, Int>()
        for (field in table.fields) {
            val key = name(field, tokens) ?: continue
            val id = field.key!!.start
            val line = first.putIfAbsent(key, tokens[id].line) ?: continue
            report(id, line)
        }
    }
}
