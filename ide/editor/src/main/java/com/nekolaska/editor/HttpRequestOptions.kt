package com.nekolaska.editor

import com.nekolaska.language.LuaToken
import com.nekolaska.language.ModernLua
import com.nekolaska.language.TableKeys
import com.nekolaska.language.TaskApi

/** Only a direct request literal has a known shape. Nested query/header names are user data. */
internal object HttpRequestOptions {
    private val fields = linkedMapOf(
        "endpoint" to "nelua.json 的 endpoints 中的端点名",
        "method" to "HTTP 请求方法",
        "query" to "查询参数表",
        "headers" to "请求头表",
        "body" to "请求正文"
    )

    fun table(call: LuaAst.Call, tokens: List<LuaToken>): LuaAst.Table? {
        val callee = call.callee as? LuaAst.Member ?: return null
        val api = TaskApi.HTTP_REQUEST
        if (callee.method || callee.base !is LuaAst.Name || tokens[callee.start].text != api.namespace ||
            tokens[callee.key.start].text != api.member) return null
        return call.arguments.singleOrNull() as? LuaAst.Table
    }

    fun missing(table: LuaAst.Table, tokens: List<LuaToken>, hole: Int): Map<String, String>? {
        val seen = mutableSetOf<String>()
        var target = false
        for (field in table.fields) {
            if (!field.computed && field.key?.start == hole) target = true
            else if (!seen.add(TableKeys.name(field, tokens) ?: return null)) return null
        }
        return if (target) fields.filterKeys { it !in seen } else null
    }

    /** Call token to endpoint token. Callers must verify the binding before using the result. */
    fun endpoints(parsed: ModernLua.Parsed): Map<Int, Int> {
        if (parsed.tokens.none { it.text == "request" }) return emptyMap()
        val locations = mutableMapOf<Int, Int>()
        LuaAstIndex(parsed.tree).visit { node ->
            if (node !is LuaAst.Call) return@visit
            val options = table(node, parsed.tokens) ?: return@visit
            locations[node.start] = endpoint(options, parsed.tokens) ?: return@visit
        }
        return locations
    }

    private fun endpoint(table: LuaAst.Table, tokens: List<LuaToken>): Int? {
        var index: Int? = null
        for (field in table.fields) {
            val key = TableKeys.name(field, tokens) ?: return null
            if (key != "endpoint") continue
            if (index != null || field.value !is LuaAst.Literal) return null
            index = field.value.start
        }
        return index
    }
}
