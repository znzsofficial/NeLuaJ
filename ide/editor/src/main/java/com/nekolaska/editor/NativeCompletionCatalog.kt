package com.nekolaska.editor

import com.nekolaska.config.JsonSyntax
import com.nekolaska.layout.RuntimeProfile
import com.nekolaska.language.TaskApi
import com.nekolaska.language.ApplicationNames
import org.json.JSONObject
import java.util.Collections

/** Vocabulary for APPLICATION buffers. Legacy Activity globals and user symbols
 * do not belong to a process-wide dictionary. */
internal object NativeCompletionCatalog {
    private val words = ("and break do else elseif end false for function if in local nil not or repeat " +
        "return then true until while require await").split(' ') +
        (ApplicationNames.globals - ApplicationNames.nativePage - "xTask")
    private val modern = ("async continue try catch finally defer import export as when case default type error " +
        "apply also let Boolean String Int Number").split(' ') + TaskApi.namespaces

    private val ui = listOf(
        "drawable(painter)", "themeColor(role)",
        "nativeView(parent, id, className)", "activity()", "setTitle(title)", "toast(message)",
        "loadlayout(layout, views)", "inflate(layout)", "render(layout)", "theme(mode)", "update(id, fields)", "click(id, action)", "text(id, text)",
        "checked(id, checked)", "onText(id, handler)", "onChecked(id, handler)", "clearChange(id)",
        "image(id, path)", "resetZoom(id)", "enabled(id, value)", "announce(id)", "finish()",
        "onItem(id, handler)", "row(id, title, detail, badge, highlighted)",
        "keyedRow(id, key, title, detail, badge, highlighted)", "showRows(id, firstVisible)",
        "pages(id, total, size, current, request)", "commitRows(id, offset)",
        "root(id)", "mount(id)", "mountFixed(id)", "list(parent, id, titleId, detailId, selected)",
        "group(parent, id, horizontal)", "label(parent, id, text)", "button(parent, id, text)",
        "meter(parent, id)", "progress(id, value, max)", "font(id, sp, color, bold)",
        "background(id, color, radius)", "padding(id, horizontal, vertical)",
        "layout(id, weight, minHeight, above, below)"
    )
    private val java = listOf("bind(className)", "new(class, signature, ...)", "call(receiver, signature, ...)",
        "proxy(interface, handler)", "releaseProxy(proxy)")
    private val json = listOf("decode(text)", "encode(value)", "array()")
    private val strings = listOf("byte(text, first, last)", "char(...)", "find(text, pattern, start, plain)",
        "format(format, ...)", "gmatch(text, pattern, start)", "gsub(text, pattern, replacement, limit)",
        "pack(format, ...)", "packsize(format)", "unpack(format, data, position)", "rep(text, count, separator)",
        "len(text)", "lower(text)", "match(text, pattern, start)", "reverse(text)", "sub(text, first, last)", "upper(text)")
    private val tables = listOf("concat(list, separator, first, last)", "insert(list, value)", "pack(...)",
        "unpack(list, first, last)", "move(source, first, last, target, destination)", "remove(list, position)",
        "sort(list, compare)", "create(sequenceSize, recordSize)", "clear(list)")
    private val numbers = "abs acos asin ceil cos deg exp floor frexp modf rad sin sqrt tan tointeger type"
        .split(' ').map { "$it(value)" } + listOf("atan(y, x)", "fmod(x, y)", "ldexp(value, exponent)",
        "log(value, base)", "max(value, ...)", "min(value, ...)", "random(first, last)",
        "randomseed(x, y)", "ult(x, y)")
    private val utf8 = listOf("char(...)", "codepoint(text, first, last, lax)", "codes(text, lax)",
        "len(text, first, last, lax)", "offset(text, count, start)")
    val signatures = mapOf("ui" to ui, "java" to java, "json" to json, "string" to strings, "table" to tables,
        "math" to numbers, "utf8" to utf8,
        "screen" to listOf("show(layout, title, showToolbar)", "title(text)", "toolbar()"),
        "theme" to listOf("color(role)", "isDark()"),
        "window" to listOf("edgeToEdge(enabled)", "applyInsets(view, options)", "insets()", "width()", "height()",
            "keepScreenOn(enabled)", "lightStatusBar(enabled)")).mapValues { (_, values) ->
        values.associateBy { it.substringBefore('(') }
    }

    private val notes = mapOf(
        "ui.onItem" to "绑定列表行点击，回调接收从 1 开始的行号。支持 List 和有 id 的 AndroidX RecyclerView",
        "ui.row" to "暂存列表行，用 ui.showRows 发布。RecyclerView 首次绑定时自动安装纵向布局和适配器",
        "ui.keyedRow" to "用唯一且稳定的字符串键暂存行，重排后可保留滚动位置",
        "ui.showRows" to "替换列表内容。firstVisible 为 0 时保留位置，正整数定位到指定行",
        "string.rep" to "重复文本，可在各段之间插入分隔符。次数非正时返回空串，结果最多 1 MiB",
        "screen.show" to "安装页面，返回 views 和工具栏。标题和工具栏开关可省略，也可传入包含 layout、title、toolbar、back 的表",
        "screen.title" to "更新页面与工具栏标题",
        "screen.toolbar" to "返回当前原生工具栏，隐藏时返回 nil",
        "theme.color" to "按主题角色读取 ARGB 整数，例如 primary、onPrimary、surfaceContainer、outlineVariant、error",
        "theme.isDark" to "当前页面是否使用深色主题",
        "window.edgeToEdge" to "控制内容是否延伸到系统栏下方",
        "window.applyInsets" to "按窗口遮挡调整内边距，options 可省略，支持 left、top、right、bottom、ime 布尔值",
        "window.insets" to "返回像素遮挡 left、top、right、bottom、ime 及输入法可见性 imeVisible",
        "window.width" to "当前窗口宽度，单位 px",
        "window.height" to "当前窗口高度，单位 px",
        "window.keepScreenOn" to "控制当前窗口是否保持屏幕常亮",
        "window.lightStatusBar" to "传 true 在浅色背景上使用深色状态栏图标",
        "json.decode" to "解析 JSON 文本，失败返回 nil 和原因。JSON null 保留为 json.null",
        "json.encode" to "返回 JSON 文本，失败返回 nil 和原因。连续整数键表编码为数组，空表默认为对象",
        "json.array" to "创建空 JSON 数组，编码为 []",
        "json.null" to "表示 JSON null，在表中保留该字段或数组元素",
        "ui.nativeView" to "向布局容器添加原生控件，需要 trustedJava 与对应 Runtime",
        "ui.activity" to "当前 Activity，需 trustedJava，调用仍在 Lua 线程",
        "ui.drawable" to "原生页面返回 Drawable，绘制回调接收 canvas、width、height，更新后调用 invalidateSelf()",
        "ui.themeColor" to "原生页面返回 ARGB 整数，支持 primary、primaryContainer、onPrimaryContainer、surface、onSurface、surfaceVariant、onSurfaceVariant、outline",
        "ui.setTitle" to "设置当前 Activity 的标题", "ui.toast" to "显示短消息",
        "ui.inflate" to "渲染页面并返回按 ID 索引的控件，每页一次",
        "ui.loadlayout" to "返回 Java 根视图，按 ID 将真实控件写入空表 views，需 experimentalSyncUi 与 trustedJava",
        "ui.render" to "渲染页面布局，每页一次", "ui.click" to "绑定点击回调",
        "ui.text" to "更新控件文字", "ui.onText" to "监听用户输入，回调接收字符串",
        "ui.onChecked" to "监听选中状态，回调接收布尔值", "ui.update" to "按控件 ID 更新属性表",
        "ui.image" to "替换图片", "ui.progress" to "更新进度与上限", "ui.finish" to "关闭当前页面",
        "string.find" to "返回匹配的起止字节位置和捕获值", "string.sub" to "按字节截取，从 1 开始",
        "string.pack" to "按格式将参数打包为二进制字符串",
        "string.packsize" to "返回固定长度格式所需的字节数，变长格式会报错",
        "string.unpack" to "解包二进制字符串，返回各字段和下一个字节位置。position 可省略，默认从 1 开始",
        "string.len" to "返回字节数", "utf8.len" to "返回 Unicode 码点数",
        "table.insert" to "追加元素，或使用 insert(list, position, value) 插入",
        "table.concat" to "使用分隔符连接列表", "table.sort" to "原地排序，可提供比较函数")

    fun detail(owner: String, member: String): String = notes["$owner.$member"] ?: when (owner) {
        "java" -> "Java 需启用 trustedJava"
        "ui" -> "页面控件"
        "string", "table", "math", "utf8" -> "Lua $owner 库"
        else -> owner.ifEmpty { "NeLua" }
    }

    fun taskVisible(item: TaskApi, syncUi: Lazy<Boolean>?) = when {
        item.nativeOnly -> syncUi?.value == true
        item == TaskApi.LAUNCH -> syncUi?.value != true
        else -> true
    }

    fun hints(owner: String, member: String, arg: Int, modern: Boolean, syncUi: Lazy<Boolean>?): List<EditorCompletion.Row> {
        if (owner in ApplicationNames.nativePage && (!modern || syncUi?.value != true)) return emptyList()
        if (modern && owner in TaskApi.namespaces) {
            return TaskApi.entries.mapNotNull { item ->
                if (item.namespace != owner || item.member != member ||
                    !taskVisible(item, syncUi)) return@mapNotNull null
                hint(item.signature, item.detail, arg)
            }
        }
        val signature = signatures[owner]?.get(member) ?: return emptyList()
        if (owner == "table" && member == "insert") {
            return listOfNotNull(hint(signature, detail(owner, member), arg),
                hint("insert(list, position, value)", "在指定位置插入，后面的元素顺移", arg))
        }
        return listOfNotNull(hint(signature, detail(owner, member), arg))
    }

    fun workerHints(arg: Int) = listOfNotNull(hint("request(\"worker\", module, ...)",
        "独立 Lua 状态，jobs.add 对应 jobs/add.lua 或 jobs/add/init.lua，模块返回函数，最多 15 个标量参数", arg))

    // Help existing scripts without promoting a compatibility alias in the global vocabulary.
    fun legacyTaskHints(arg: Int) = listOfNotNull(hint("xTask(work, callback, dispatcher)",
        "兼容调用，新代码使用 Task.background。后台读取捕获快照，请返回计算结果。callback 和 dispatcher 可省略", arg))

    private fun hint(signature: String, detail: String, arg: Int): EditorCompletion.Row? {
        val params = signature.substringAfter('(').substringBeforeLast(')').split(", ")
        if (params.first().isEmpty()) return if (arg == 1) EditorCompletion.Row(signature, detail) else null
        if (arg > params.size && params.last() != "...") return null
        val index = minOf(arg, params.size)
        return EditorCompletion.Row(signature, detail,
            index = index, active = params[index - 1])
    }

    fun words(modernSyntax: Boolean) = EditorVocabulary().apply {
        addNames(words.toTypedArray())
        if (modernSyntax) addNames(modern.toTypedArray())
        for ((owner, functions) in signatures) {
            if (!modernSyntax && owner in ApplicationNames.nativePage) continue
            addPackage(owner, functions.keys.map { "$it()" }.toTypedArray())
        }
        addPackage("res", arrayOf("string", "color", "dimen", "drawable"))
        addPackage("json", arrayOf("null"))
        addPackage("math", arrayOf("pi", "huge", "maxinteger", "mininteger"))
        addPackage("utf8", arrayOf("charpattern"))
        publish()
    }

    private const val INDEX_BYTES = 256 * 1024
    private const val MAX_NODES = 16_384
    private val segment = Regex("[a-zA-Z_][a-zA-Z0-9_]{0,127}")
    // The Lite template has no AndroidX or Material. Never infer application
    // dependencies from classes loaded by Sora or the IDE's own activities.
    fun platformClass(name: String) = RuntimeProfile.LITE.allowsClass(name)

    /** android.json maps packages and classes to child objects. Stop at the
     * first class component, so nested class metadata cannot become a package. */
    fun classNames(index: String): List<String> {
        if (JsonSyntax.check(index, { Thread.currentThread().isInterrupted }, INDEX_BYTES, true)?.line != 0)
            return emptyList()
        val result = sortedSetOf<String>()
        var visited = 0
        fun visit(node: JSONObject, prefix: String, depth: Int) {
            require(depth < 16 && !Thread.currentThread().isInterrupted)
            for (key in node.keys()) {
                require(++visited <= MAX_NODES)
                val child = node.getJSONObject(key)
                val name = prefix + key
                if (!segment.matches(key) || name.length > LuaClassPath.LIMIT) continue
                if (key[0] in 'A'..'Z') {
                    if (platformClass(name)) result.add(name)
                } else visit(child, "$name.", depth + 1)
            }
        }
        return try {
            visit(JSONObject(index.removePrefix("\uFEFF")), "", 0)
            Collections.unmodifiableList(result.toList())
        } catch (_: Exception) {
            emptyList()
        }
    }
}
