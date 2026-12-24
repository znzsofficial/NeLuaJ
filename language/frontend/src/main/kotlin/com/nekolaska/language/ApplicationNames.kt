package com.nekolaska.language

import com.nekolaska.editor.LuaAst

/** Globals installed by the application host. Task calls, require and dialect keywords
 * have separate lowering rules. This contract is also the IDE's top-level vocabulary. */
object ApplicationNames {
    /** Parameter names are insertion hints. Only the fixed arity is binding. */
    class SyncHook(val name: String, arguments: List<Pair<String, String>>, val detail: String) {
        val parameters = arguments.map { it.first }
        val parameterTypes = arguments.map { it.second }
        val signature = parameters.joinToString(", ", "$name(", ")")
    }

    const val BACK_HOOK = "onBackPressed"
    val syncHooks = listOf(
        SyncHook(BACK_HOOK, emptyList(),
            "原生页同步返回回调：仅首个返回值为布尔值 true 时消费本次返回，其他情况执行默认返回。"),
        SyncHook("onCreateOptionsMenu", listOf("menu" to "android.view.Menu"),
            "原生页同步菜单创建通知：通过 menu 添加菜单项，忽略返回值。"),
        SyncHook("onOptionsItemSelected", listOf("item" to "android.view.MenuItem"),
            "原生页同步菜单选择回调：item 是选中的菜单项，仅首个返回值为布尔值 true 时消费本次选择。")
    ).associateBy { it.name }

    /** Lifecycle declarations retain their existing flexible arity. Lexical bindings win. */
    val pageHooks = setOf("onResume", "onPause", "onDestroy") + syncHooks.keys

    /** Original UTF-16 declaration offsets survive the editor's import and annotation projection. */
    fun nativeParameters(parsed: ModernLua.Parsed): Map<Int, String> {
        val declarations = parsed.tree.statements.filterIsInstance<LuaAst.FunctionDecl>().filter {
            !it.local && it.target is LuaAst.Name && parsed.tokens[it.target.start].text in syncHooks
        }
        if (declarations.isEmpty()) return emptyMap()
        val owners = parsed.facts.owners
        val writes = mutableMapOf<String, Int>()
        for (i in parsed.tokens.indices) {
            val name = parsed.tokens[i].text
            if (owners[i] == -1 && name in syncHooks && parsed.index.role(i) != "R")
                writes[name] = (writes[name] ?: 0) + 1
        }
        return buildMap {
            for (stmt in declarations) {
                val target = stmt.target.start
                val hook = syncHooks.getValue(parsed.tokens[target].text)
                val fn = stmt.function
                if (owners[target] != -1 || writes[hook.name] != 1 || fn.async || fn.vararg ||
                    fn.parameters.size != hook.parameters.size) continue
                fn.parameters.forEachIndexed { i, p ->
                    if (p.start !in parsed.facts.mutable) put(parsed.tokens[p.start].start, hook.parameterTypes[i])
                }
            }
        }
    }
    /** Only installed by trusted Android pages that execute on the UI thread. */
    val nativePage: Set<String> = setOf("activity", "loadlayout", "screen", "theme", "window")
    /** Names resolved against the current state by both bytecode and synchronous Class code. */
    val standard: Set<String> = setOf(
        "tostring", "tonumber", "type", "assert", "select", "pairs", "ipairs", "next",
        "pcall", "xpcall", "getmetatable", "setmetatable", "rawget", "rawset", "rawequal", "rawlen",
        "string", "table", "math", "utf8"
    )
    val globals: Set<String> = standard + setOf("print", "ui", "res", "java", "json", "xTask") + nativePage
}
