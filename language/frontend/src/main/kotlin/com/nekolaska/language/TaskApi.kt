package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*

/** Shared surface for the binder and editor. The runtime stays independent of the parser. */
enum class TaskApi(val member: String, val signature: String, val detail: String,
                   val cold: Boolean = true, val namespace: String = "Task", val nativeOnly: Boolean = false) {
    REQUEST("request", "request(key, ...)", "创建请求，用 await 或 Task.launch 启动。独立模块计算用 request(\"worker\", \"jobs.add\", 41)"),
    ALL("all", "all(request, ...)", "并发等待请求，按输入顺序取各自首值"),
    GATHER("gather", "gather(task, ...)", "仅原生页面：将 1..16 个互不相同、未消费的 Lua async 函数任务组合为一次性冷任务，不接受宿主请求或任务组。用 await 或 Task.launch(group, callback) 启动，成功时按输入顺序每项一张表，n 记录返回值个数（含尾部 nil）。首错取消未完成的兄弟任务", nativeOnly = true),
    DELAY("delay", "delay(ms)", "等待毫秒数，0 表示让出执行权"),
    TIMEOUT("timeout", "timeout(ms, request)", "为单个请求或 Task.all 设置超时。原生页也可包装未消费、未计时的 Task.gather 组一次，原组失效。从 await 或 launch 起计时，含暂停时间，不抢占 Lua。组超时先清理子任务，await 处可捕获 e.kind == \"Timeout\""),
    ENSURE_ACTIVE("ensureActive", "ensureActive()", "立即检查当前任务是否已取消", false),
    LAUNCH("launch", "launch(task)", "仅协程页：启动页面任务，返回句柄", false),
    LAUNCH_CALLBACK("launch", "launch(request, callback)", "启动宿主请求，普通同步函数接收结果。原生页还可传 Task.gather 组，立即返回句柄，下一轮主线程启动。成功时每项一张含 n 的表，失败时传 nil 和消息字符串，组超时为 Task group timed out。暂停时恢复后交付", false),
    BACKGROUND("background", "background(work, callback)", "独立 Lua 状态后台计算，捕获普通数据快照，完成后回到原页面，失败回调 nil 和错误信息", false),
    COMPAT("compat", "compat(\"page\")", "返回 task、xTask，工作和回调均在页面协程执行", false),
    CANCEL("cancel", "cancel(handle)", "取消页面任务。原生页组合在结果交付前仍可取消，离页自动取消，先清理子任务再清理父任务，取消不回调", false),
    ACTIVE("isActive", "isActive(handle)", "查询页面任务是否仍在运行或排队。原生页组合在进入回调前已失活", false),
    PERMISSION("request", "request(name)", "请求工程已声明的系统权限", namespace = "permission"),
    PICK("pick", "pick(mime)", "选择文档，返回临时 content URI", namespace = "file"),
    FILE_READ("read", "read(uri)", "读取本页选择的 UTF-8 文档，最多 256 KiB", namespace = "file"),
    FILE_SAVE("save", "save(name, text)", "选择位置另存 UTF-8 文本，最多 256 KiB。返回 true 或 nil 和原因", namespace = "file"),
    APP_READ("read", "read(path)", "读取应用私有 UTF-8 文本，失败返回 nil 和原因", namespace = "appfile"),
    APP_WRITE("write", "write(path, text)", "写入应用私有 UTF-8 文本，失败返回 nil 和原因", namespace = "appfile"),
    APP_READ_BYTES("readBytes", "readBytes(path)", "读取应用私有文件为二进制字符串，失败返回 nil 和原因", namespace = "appfile"),
    APP_WRITE_BYTES("writeBytes", "writeBytes(path, bytes)", "写入二进制字符串，失败返回 nil 和原因", namespace = "appfile"),
    APP_EXISTS("exists", "exists(path)", "检查应用私有路径是否存在，失败返回 nil 和原因", namespace = "appfile"),
    APP_LIST("list", "list(path)", "列出应用私有目录，空字符串表示根目录。失败返回 nil 和原因", namespace = "appfile"),
    APP_DELETE("delete", "delete(path)", "删除应用私有文件，失败返回 nil 和原因", namespace = "appfile"),
    READ("read", "read(path)", "读取 assets 内 UTF-8 文本", namespace = "asset"),
    INPUT("input", "input()", "获取页面参数", namespace = "page"),
    RESTORED("restored", "restored()", "取回重建后的子页面结果", namespace = "page"),
    OPEN("open", "open(route, value)", "打开子页面并等待结果", namespace = "page"),
    EXTERNAL("external", "external(intent)", "仅可信原生页面：用 Intent 启动外部 Activity。await 返回 code, reason, data：成功为非零 resultCode、nil、原始 Intent 或 nil；取消或失败返回 nil, reason", namespace = "page", nativeOnly = true),
    FINISH("finish", "finish(value)", "返回结果并关闭页面", namespace = "page"),
    GET("get", "get(key)", "读取持久化值", namespace = "store"),
    PUT("put", "put(key, value)", "保存字符串、整数或布尔值", namespace = "store"),
    REMOVE("remove", "remove(key)", "删除持久化值", namespace = "store"),
    HTTP_GET("get", "get(endpoint)", "请求工程配置的 HTTPS 端点", namespace = "http"),
    HTTP_REQUEST("request", "request(options)", "请求工程 HTTPS 端点，选项表支持 endpoint、method、query、headers、body", namespace = "http"),
    HTTP_CANCEL("cancel", "cancel(endpoint)", "取消指定端点的请求", namespace = "http");

    companion object {
        val namespaces = entries.mapTo(linkedSetOf()) { it.namespace }.toSet()
        fun named(name: String, namespace: String = "Task") =
            entries.firstOrNull { it.namespace == namespace && it.member == name }

        /** Only offer built-ins for an unshadowed reference, including in async bodies. */
        fun isReceiver(parsed: ModernLua.Parsed, offset: Int, namespace: String = "Task"): Boolean {
            val id = parsed.tokens.indexOfFirst { it.start == offset }
            return id >= 0 && parsed.tokens[id].text == namespace && parsed.facts.owners[id] == -1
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
                    is Member -> !target.method && target.base is Name && facts.owners[target.start] == -1 &&
                        named(tokens[target.key.start].text, tokens[target.start].text)?.cold == true
                    else -> false
                }
                if (discarded) report(target.start, "任务创建后未使用，函数体不会执行。请用 await 等待任务或保存任务值")
            }
        }
    }
}
