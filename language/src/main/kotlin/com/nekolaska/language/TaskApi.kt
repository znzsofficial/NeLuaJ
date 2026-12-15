package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*

/** Shared surface for the binder and editor. The runtime stays independent of the parser. */
enum class TaskApi(val member: String, val signature: String, val detail: String, val cold: Boolean = true) {
    REQUEST("request", "request(key, ...)", "创建请求，await 时启动"),
    ALL("all", "all(request, ...)", "并发等待请求，按输入顺序取各自首值"),
    DELAY("delay", "delay(ms)", "等待毫秒数，0 表示让出执行权"),
    TIMEOUT("timeout", "timeout(ms, request)", "为单个请求或请求组设置超时"),
    ENSURE_ACTIVE("ensureActive", "ensureActive()", "立即检查当前任务是否已取消", false),
    LAUNCH("launch", "launch(task)", "启动页面任务，返回句柄", false),
    COMPAT("compat", "compat(\"page\")", "返回 task、xTask，工作和回调均在页面协程执行", false),
    CANCEL("cancel", "cancel(handle)", "取消页面任务", false),
    ACTIVE("isActive", "isActive(handle)", "查询页面任务是否仍在运行或排队", false);

    companion object {
        fun named(name: String) = entries.firstOrNull { it.member == name }

        /** Only offer built-ins for an unshadowed reference, including in async bodies. */
        fun isReceiver(parsed: ModernLua.Parsed, offset: Int): Boolean {
            val id = parsed.tokens.indexOfFirst { it.start == offset }
            return id >= 0 && parsed.tokens[id].text == "Task" && parsed.facts.owners[id] == -1
        }

        internal fun check(tokens: List<LuaToken>, facts: SemanticFacts, report: (Int, String) -> Unit) {
            val factories = hashSetOf<Int>()
            facts.index.visit { node ->
                when (node) {
                    is FunctionDecl -> if (node.local && node.function.async) factories.add(node.target.start)
                    is Local -> if (node.destructure.isEmpty()) node.values.forEachIndexed { index, value ->
                        if (value is FunctionExpr && value.async)
                            node.names.getOrNull(index)?.let { factories.add(it.start) }
                    }
                    else -> Unit
                }
            }
            factories.removeAll(facts.mutable)
            facts.index.visit { node ->
                if (node !is Invoke || node.call.prefixAwait) return@visit
                val target = node.call.callee
                val discarded = when (target) {
                    is Name -> facts.owners[target.start] in factories
                    is Member -> !target.method && target.base is Name && tokens[target.start].text == "Task" &&
                        facts.owners[target.start] == -1 && named(tokens[target.key.start].text)?.cold == true
                    else -> false
                }
                if (discarded) report(target.start, "任务创建后未使用，函数体不会执行。请用 await 等待任务或保存任务值")
            }
        }
    }
}
