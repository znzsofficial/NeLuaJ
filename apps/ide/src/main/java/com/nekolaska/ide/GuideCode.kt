package com.nekolaska.ide

import com.nekolaska.editor.LuaHighlight
import com.nekolaska.editor.LuaHighlight.Kind

/** Use the same UTF-16 ranges as the editor. Never interpret examples as markup. */
internal object GuideCode {
    fun highlight(source: String): String = buildString {
        fun appendText(start: Int, end: Int) {
            for (i in start until end) when (val c = source[i]) {
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '&' -> append("&amp;")
                else -> append(c)
            }
        }
        var cursor = 0
        for (token in LuaHighlight.scan(source) { false }) {
            val style = when (token.kind) {
                Kind.KEYWORD -> "kw"
                Kind.COMMENT -> "comment"
                Kind.NUMBER -> "num"
                Kind.FUNCTION -> "fn"
                Kind.STRING -> "str"
                Kind.OPERATOR -> "op"
                else -> continue
            }
            appendText(cursor, token.start)
            append("""<span class="$style">""")
            appendText(token.start, token.end)
            append("</span>")
            cursor = token.end
        }
        appendText(cursor, source.length)
    }
}
