package com.nekolaska.editor

import android.app.Activity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nekolaska.language.ModernLua
import com.nekolaska.language.NeLuaSource
import com.nekolaska.layout.LayoutRenderer
import com.nekolaska.layout.LayoutSpec

/** Interpret a literal layout, never load project modules or invoke their callbacks. */
object NeLuaLayoutPreview {
    @JvmStatic fun show(activity: Activity, text: String): String? {
        if (activity.isFinishing || activity.isDestroyed) return "页面已关闭"
        return try {
            val root = LayoutSpec.parse(read(text))
            val dialog = MaterialAlertDialogBuilder(activity)
            val view = LayoutRenderer.render(dialog.context, root, linkedMapOf())
            dialog.setTitle("NeLua 布局预览").setView(view)
                .setPositiveButton(android.R.string.ok, null).show()
            null
        } catch (failure: RuntimeException) {
            failure.message?.take(300) ?: "无法预览此布局"
        } catch (_: StackOverflowError) {
            "布局嵌套过深"
        }
    }

    internal fun read(text: String): Map<Any, Any> {
        require(NeLuaSource.enabled(text)) { "请在布局文件首行写 --!nelua" }
        val result = ModernLua.analyze(text)
        result.issues.firstOrNull()?.let {
            throw IllegalArgumentException("第 ${NeLuaSource.line(text, it.offset)} 行 · ${it.message}")
        }
        val parsed = requireNotNull(result.parsed) { "无法解析布局" }
        val statement = parsed.tree.statements.singleOrNull() as? LuaAst.Return
        val root = statement?.values?.singleOrNull() as? LuaAst.Table
        require(root != null && parsed.tokens.first().text == "return") {
            "请打开仅包含 return { … } 的布局模块"
        }
        fun table(node: LuaAst.Table, depth: Int): Map<Any, Any> {
            require(depth <= 32) { "布局嵌套过深" }
            val entries = linkedMapOf<Any, Any>()
            var index = 1
            for (field in node.fields) {
                val line = parsed.tokens[field.start].line
                require(!field.computed) { "第 $line 行 · 不支持计算键" }
                val key = field.key?.let { parsed.tokens[it.start].text } ?: index++
                require(key !in entries) { "第 $line 行 · 重复属性 $key" }
                val value = field.value
                val token = parsed.tokens[value.start]
                entries[key] = when {
                    value is LuaAst.Table -> table(value, depth + 1)
                    value !is LuaAst.Literal -> null
                    token.text == "true" -> true
                    token.text == "false" -> false
                    token.kind == "number" -> token.text.toIntOrNull()
                    token.kind == "string" -> {
                        // Decimal escapes are bytes in Lua. Avoid showing a different
                        // string for multi-byte UTF-8 or malformed escape sequences.
                        require(token.text.startsWith('[') || safeQuoted(token.text)) {
                            "第 $line 行 · 请直接使用 UTF-8 文本或长字符串"
                        }
                        token.literal as? String
                    }
                    else -> null
                } ?: throw IllegalArgumentException("第 $line 行 · 预览只支持静态表、字符串、整数和布尔值")
            }
            return entries
        }
        return table(root, 1)
    }

    private fun safeQuoted(raw: String): Boolean {
        var i = 1
        while (i < raw.lastIndex) {
            when (raw[i++]) {
                '\n', '\r' -> return false
                '\\' -> when (raw[i++]) {
                    in '0'..'9' -> {
                        val start = i - 1
                        while (i - start < 3 && raw[i] in '0'..'9') i++
                        if (raw.substring(start, i).toInt() > 127) return false
                    }
                    'z' -> while (raw[i] in " \r\n\t\u000b\u000c") i++
                    '\r' -> if (raw[i] == '\n') i++
                }
            }
        }
        return true
    }
}
