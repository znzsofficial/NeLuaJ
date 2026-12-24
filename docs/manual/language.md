# NeLua 语言入门

第一次使用原生 IDE 时，先读[手机工程与打包](phone-project.md)。工程内所有 Lua 文件默认支持 NeLua 语法。内置模板统一使用[顶层页面入口](#原生页面入口)。已有协程工程仍由宿主调用页面返回的函数。下面直接返回计算结果的片段用于学习表达式，不能直接替代页面入口。旧 LuaJ++ 引擎无法执行这些扩展。

## 从新建工程到布局预览

在新建的计数器工程中打开 [res/layout/main.lua](../../ide/content/src/main/assets/templates/nelua/files/layout.lua.tpl)，修改标题后选择「预览布局」。预览直接读取编辑器中的文字，不保存、不执行工程，也不触发按钮事件。

### 用原生控件类声明布局

在布局模块中显式导入控件，将类本身放在表的第一项，无需引号。下面的计数器布局适用于 Material 底包。Lite 工程把第三行换成 `import "android.widget.Button" as ActionButton` 即可。

```lua
import "android.widget.LinearLayout"
import "android.widget.TextView"
import "com.google.android.material.button.MaterialButton" as ActionButton

return {
    LinearLayout, orientation = "vertical", padding = "24dp", gap = 12,
    { TextView, id = "title", text = "今日练习", textSize = "24sp" },
    { TextView, id = "value", text = "0", textSize = 32 },
    { ActionButton, id = "increment", text = "+1", allCaps = false },
}
```

入口用 `loadlayout(layout, views)` 创建控件。根是 LinearLayout 本身，默认横排。类节点也接受 `layout_width`、`layout_height`、`layout_weight`，同一属性不要同时使用两种写法。额外 Java 属性按 setter 的实际参数传递，例如 `allCaps = false` 调用 `setAllCaps(false)`，额外数值不会自动换算成像素。

可在类节点里写 `onClick = function(v) v.text = "完成" end`，也可在入口绑定 `views.increment.onClick`。同一监听器后一次设置会替换前一次。允许挂起的点击回调用 `async function(v)`。

预览只识别已知类、明确的导入和别名，不执行额外 Java setter 与事件。运行时要求工程有权访问该类、它继承受支持的控件类型，且具备公开的单参数 Context 构造器。动态表达式或工程自定义类不在静态预览范围内。

### Material 控件与属性

选择 Material 运行底包，显式导入下表中的类。包名前缀均为 `com.google.android.material.`，例如 `import "com.google.android.material.materialswitch.MaterialSwitch"`，布局中写 `{MaterialSwitch, id="notify", text="接收通知", checked=true}`。

| 类名（省略包名前缀） | 常用属性 |
| --- | --- |
| materialswitch.MaterialSwitch、radiobutton.MaterialRadioButton | text、checked、enabled |
| textfield.MaterialAutoCompleteTextView | text、hint、singleLine，候选数据在页面逻辑里绑定 |
| progressindicator.LinearProgressIndicator、progressindicator.CircularProgressIndicator | max 为正整数，progress 从 0 到 max。设置 indeterminate=true 时省略 progress |
| appbar.MaterialToolbar | title、subtitle |
| card.MaterialCardView | radius、cardElevation、strokeWidth |
| button.MaterialButton | cornerRadius、strokeWidth |

圆角、阴影和描边参数使用非负像素值，描边与按钮圆角用整数。进度控件不包含子项。工具栏由控件自身管理内部视图。

### 页面标题与工具栏

在同时开启 `trustedJava` 和 `experimentalSyncUi` 的工程中，可以用 `screen.show` 安装页面。下面这段代码可替换计数器的整个 `main.lua`。它会加载布局、显示标题栏，并在点击按钮后更新标题和文字。每页只安装一次，使用它时请移除原来的 `loadlayout` 与 `activity.setContentView`。

```lua
local layout = require("res.layout.main")
local views, bar = screen.show(layout, "今日练习", true)
local count = 0
views.increment.onClick = function()
    count = count + 1
    views.value.text = tostring(count)
    screen.title("已完成 " .. count .. " 次")
end
```

`screen.show(layout)` 默认沿用当前 Activity 的标题并显示工具栏。第二个参数为标题，第三个参数传 `false` 可隐藏工具栏。要指定返回按钮，可以把上面的调用换成 `screen.show { layout = layout, title = "详情", toolbar = true, back = true }`。返回按钮默认只在子页显示。

第一个返回值是按 ID 索引的真实控件表。第二个返回值与 `screen.toolbar()` 相同，隐藏时为 `nil`。Lite 返回系统 Toolbar，AndroidX 返回 AppCompat Toolbar，Material 返回 MaterialToolbar。`screen.title(text)` 同步更新 Activity 和工具栏标题。

### 页面主题与窗口

以下接口同样只在可信同步原生页使用，直接调用即可。控件属性中使用主题色时可写 `views.title.setTextColor(theme.color("onSurface"))`。颜色为 ARGB 整数。主题切换后重新读取，`theme.isDark()` 返回当前页面是否使用深色主题。

| 用途 | 可用颜色角色 |
| --- | --- |
| 主要操作 | primary、onPrimary、primaryContainer、onPrimaryContainer |
| 页面与容器 | background、surface、onSurface、surfaceVariant、onSurfaceVariant、surfaceContainer、surfaceContainerLow、surfaceContainerHigh |
| 轮廓与错误 | outline、outlineVariant、error、onError |

`window.width()` 和 `window.height()` 返回当前窗口的像素尺寸。`window.insets()` 返回遮挡快照，left、top、right、bottom 取系统栏和屏幕挖孔在对应边的较大值。ime 是输入法从底部遮挡的像素数，包含导航栏区域，不能与 bottom 直接相加。imeVisible 表示输入法是否可见。

```lua
window.edgeToEdge(true)
window.lightStatusBar(not theme.isDark())
local views = screen.show(require("res.layout.main"))
window.keepScreenOn(true)
-- 不再需要常亮时调用 window.keepScreenOn(false)
```

`screen.show` 会自动处理安全内边距。手动安装页面时可用 `window.applyInsets(root)` 跟随遮挡变化，root 是同一页面的原生 View。第二个参数可指定需要处理的边，例如 `window.applyInsets(root, {top=false, ime=true})`。仅支持 left、top、right、bottom 和 ime 五个布尔选项，均默认开启。重复设置会替换规则，不会叠加内边距。`window.lightStatusBar(true)` 使用适合浅色背景的深色状态栏图标。

### 字符串布局

已有字符串布局仍可使用，也可作为原生布局中的子项。下面的示例保留计数器的控件 ID。属性见[控件与布局参考](layout-reference.md#控件)。

```lua
return {
    "Column", padding = 24, gap = 12,
    { "Text", text = "今日练习", textSize = 24, bold = true },
    { "Row", gap = 12,
        { "Text", id = "value", text = "0", textSize = 24, weight = 1 },
        { "Button", id = "increment", text = "+1" },
    },
}
```

第一项是控件名。Column 纵排，Row 横排，Box 允许子项叠放。根 Column 支持滚动。padding 和 gap 用 dp，gap 仅用于横排和纵排。子项 width、height 接受整数 dp 或 "match"、"wrap"。Column 的子项默认占满宽度，其余尺寸默认包裹内容。线性容器子项设置正整数 weight 且没有指定主轴尺寸时，主轴初始尺寸为 0。

Text、Button、Input、CheckBox 和 Switch 支持 text、textSize（sp）、bold 和 textColor。容器、Text、Image 和 PhotoView 可设 background，颜色写成 #RRGGBB 或 #AARRGGBB。非容器控件支持 enabled。

已有协程页用一次 `ui.inflate(layout)` 或 `ui.render(layout)`，布局 ID 不能重复。前者返回[控件对象](layout-reference.md#控件对象)，后者保留按 ID 操作的写法。同步原生页还可以使用 loadlayout 取得真实控件。预览要求显式导入后直接返回静态布局表。动态布局请在受信任的工程中运行查看。

新建输入表单工程，在 main.lua 中用下面的代码试验输入与点击。输入 `views.` 查找布局 ID，输入 `views.name.` 查看该控件支持的方法。

```lua
local layout = require("res.layout.main")

local views = {}
activity.setContentView(loadlayout(layout, views))
views.submit.onClick = function()
    local name = views.name.getText().toString()
    if name == "" then
        views.name.setError("请输入姓名")
        views.name.requestFocus()
        return
    end
    views.name.setError(nil)
    views.result.text = $"你好，{name}"
end
```

原生输入框的 getText 返回 Editable，使用 toString() 转为 Lua 字符串。原生控件和事件只在当前页面有效。

对于使用 ui.inflate 的协程页面，getText 读取页面记录的最近文本，界面更新在主线程排队。点击回调不接收原生 View，传 nil 可以解除绑定。无需为这些方法开启 trustedJava。已有的 `ui.click("increment", function() ... end)` 和 `ui.text("value", "1")` 仍然可用。

## 输入、开关和本地图片

下面的示例可以直接放入 main.lua。Input 默认单行，设置 singleLine = false 可输入多行。CheckBox 和 Switch 的 checked 表示初始状态。回调接收字符串或布尔值，程序调用 ui.text 和 ui.checked 不会再次触发对应的变化事件。重复绑定会替换旧监听器，ui.clearChange 可取消后续监听。

输入框和开关的变化回调用于同步最新状态。页面忙碌或前一次回调还在等待时，同一控件只保留最新待处理值。需要逐次响应的操作请用点击事件。解绑或重绑会拦截旧监听器尚未开始的调用，已运行的异步任务仍需自行取消。

```lua
return function()
    ui.render({"Column", padding=16, gap=8,
        {"Input", id="name", hint="输入昵称"},
        {"Switch", id="show", text="允许编辑", checked=true},
        {"Text", id="title", text="你好"}
    })
    ui.onText("name", function(value) ui.text("title", "你好 " .. value) end)
    ui.onChecked("show", function(value) ui.enabled("name", value) end)
end
```

把图片放到工程 assets 目录，在布局中加入 `{"Image", src="assets/logo.png", description="应用图标", height=96, scale="fit"}`。缩放模式支持 fit、crop、center。支持 PNG、JPEG 和 WebP，每张最多 4 MiB，每个布局最多 16 条不同路径。预览按当前工程读取图片，运行时读取打包资源。图片缺失或解码失败时显示占位图。

## 工程资源

在工程的 `res/values/` 下按需创建 UTF-8 JSON 文件。每份文件是一个只含字符串键值的对象。

strings、colors、dimens、images、themes、styles 六类文件都能按功能拆分。例如在 `res/values/strings.chat.json` 写入 `{"send":"发送"}`，仍用 `res.string.send` 或 `@string/send` 读取。英文可在 `res/values-en/strings.chat.json` 定义同一个键。分片名以小写字母开头，最多 32 位，只用小写字母、数字、下划线和连字符。同一目录同一类型的键不能重复，即使值相同。一个样式可分文件声明不同属性。

| 文件 | 文件内容示例 | Lua 读取 |
| --- | --- | --- |
| strings.json | `{"title":"我的页面"}` | `res.string.title` |
| colors.json | `{"ink":"#202124"}` | `res.color.ink` |
| dimens.json | `{"gap":"12dp","title":"20sp"}` | `res.dimen.gap` |
| images.json | `{"logo":"assets/logo.png"}` | `res.drawable.logo` |

布局文件使用带类型的引用，可以静态预览和补全。

```lua
return {"Column", padding="@dimen/gap",
    {"Text", text="@string/title", textColor="@color/ink", textSize="@dimen/title"},
    {"Image", src="@drawable/logo", height=72},
}
```

颜色为 #RRGGBB 或 #AARRGGBB。尺寸填正整数，文字大小用 sp，间距和宽高用 dp。Lua 读取尺寸会得到整数，读取图片会得到工程路径。页面逻辑可以用 `ui.text("title", res.string[key])` 动态读取。布局要显示字面文本 @string/title 时写 `@@string/title`。

每个键必须有默认值。需要英文时在 `res/values-en/strings.json` 覆盖对应键，需要深色时在 `res/values-night/colors.json` 覆盖配色。页面创建时按首选语言和当前深浅模式选择。以中文中国地区的深色页面为例，逐键依次查找 values-zh-CN-night、values-zh-CN、values-zh-night、values-zh、values-night、values。

## 布局样式与图片缩放

沿用上面定义的 ink、title 和 logo。在 `res/values/themes.json` 写入 `{"color.primary":"@color/ink"}`，在 `res/values/styles.json` 写入 `{"Heading.textColor":"?color/primary","Heading.textSize":"@dimen/title","Heading.bold":"true"}`。样式先提供默认属性，布局显式填写的同名属性优先。可以在 values-night 中覆盖某个主题引用或样式属性。主题只允许颜色和尺寸指向同类型的普通资源。

```lua
return {"Column", gap=12,
    {"Text", style="@style/Heading", text="@string/title"},
    {"PhotoView", id="photo", height=240, src="@drawable/logo"},
}
```

PhotoView 支持双指缩放、双击和拖动。页面逻辑可调用 `ui.image("photo", "assets/logo.png")` 或传入 `"@drawable/logo"`，Image 也支持换图。用 `ui.resetZoom("photo")` 恢复初始视野。同一工程快照中的页面可复用解码图片，选择器图片只在当前页使用。

## 局部更新与列表

AndroidX 和 Material 工程还可在原生布局中放入 `androidx.recyclerview.widget.RecyclerView` 并指定 ID。使用下方列表命令时，宿主会在缺省情况下安装竖排布局管理器和适配器。已有自定义适配器时不要混用列表命令。切换页面后不要继续持有旧列表。

用 `ui.update("title", {text="已加载", textColor="?color/primary", bold=true})` 一次更新已渲染控件的多个属性。支持 text、hint、enabled、checked、description、textSize、textColor、background、bold 和 padding，必须适用于该控件。ID 和层级保持不变。写回输入框或开关时不会触发变化回调。

`ui.theme("dark")`、`ui.theme("light")` 和 `ui.theme("system")` 切换当前页面使用的资源变体。system 回到页面创建时的配置。布局引用会重新解析，已有控件和输入内容保留。直接读到 Lua 变量里的值需重新读取。此接口不改变 Android 系统或窗口主题。

在布局中放入 `{"List", id="rows", height=260}`，在 ui.render 后用 `ui.row("rows", "标题", "描述", "角标", false)` 逐行暂存，最后调用 `ui.showRows("rows", 1)` 发布。通过 `ui.onItem("rows", function(index) ... end)` 处理点击，序号从 1 开始。嵌入 Column 时建议显式给出高度。

刷新列表时，可以给每行一个唯一且稳定的字符串键。下面的写法允许标题或顺序变化，尽量让用户之前看到的第一行留在原处。

```lua
return function()
    ui.render({"Column", {"List", id="rows", height=260}})
    ui.keyedRow("rows", "project-7", "星图", "上次编辑于周一", "7", false)
    ui.keyedRow("rows", "project-3", "便签", "今天 10:30", "", true)
    ui.showRows("rows", 0)
end
```

`0` 表示在当前页面保留首个可见行和像素偏移。正数会跳到指定行。键重复或该行已删除时回到原序号附近。普通 `ui.row` 只匹配内容没变且唯一的行。重新创建页面后需要由应用恢复位置。

## 页面请求

下列函数返回一次性任务，用 await 等待结果。创建任务不会立即弹出系统对话框。仍可使用 `Task.request("file.pick", "image/*")` 形式。

| 模块 | 可调用的方法 |
| --- | --- |
| permission | request(完整权限名) |
| file | pick(MIME 类型)、read(本页选取的 URI) |
| page | input()、open(路由, 可选参数)、finish(结果)、restored()、[external(intent)](#原生页面的外部-activity-结果)（仅原生页） |
| store | get(键)、put(键, 值)、remove(键) |
| asset | read(assets 内相对路径) |
| http | get(端点名)、cancel(端点名) |

在「工程设置 → 权限」按名称或常量搜索，应用后保存 nelua.json，例如 `"permissions":["android.permission.CAMERA"]`。联网权限已内置。清单支持相机、蓝牙、附近 Wi-Fi、媒体、定位和前台服务等常用权限。仅声明权限不会创建服务或自动授予访问权。运行时权限还要在页面请求，用户可以拒绝。

精确定位需要同时声明 ACCESS_FINE_LOCATION 和 ACCESS_COARSE_LOCATION，表单会联动选择。仅授权大致位置时，精确定位请求返回未授予。Android 13 起使用 READ_MEDIA_IMAGES、READ_MEDIA_VIDEO 或 READ_MEDIA_AUDIO 代替 READ_EXTERNAL_STORAGE。IDE 试运行仅能请求宿主已经声明的权限，其他权限请导出应用后测试。特殊系统授权和后台定位不在此流程内。

```lua
return function()
    local uri, reason = await file.pick("image/*")
    if uri == nil then return nil, reason end
    return uri
end
```

文件选择不需要存储权限。仅本页最近选择的 16 个不同 URI 可用，页面销毁后需重新选择。图片可交给 ui.image；文本用 `local text, reason = await file.read(uri)`，最多 256 KiB，失败返回 nil 和原因。权限请求如 `local ok, reason = await permission.request("android.permission.CAMERA")`，允许时返回 true，拒绝时返回 false 和 denied。取消、忙碌、未声明、不可用时返回 nil 和原因。子页面、文件选择与保存、权限请求和外部 Activity 共享一个等待位置。

## 数组和列表

Lua 连续序列用表表示，下标从 1 开始。需要长度时避免在序列中间留下 nil。

```lua
local values = {10, 20, 30}
values[#values + 1] = 40
print(values[1], #values)  -- 10  4
```

在已启用 trustedJava 的可信工程中，Java 数组长度固定。用元素类型加长度分配，或用元素类型的 array 方法从 Lua 序列复制。**Java 数组和 List 的方括号下标统一从 0 开始**，与 List 的 get、set 一致。构造器、方法返回值遵循同一规则。方括号越界读取返回 nil，越界写入报错。追加元素用 list.add。

遍历 Java 数组和 List 用 `pairs(values)` 或 `for i = 0, #values - 1 do`。前者返回实际 Java 下标和值，遇到 null 仍会继续。Lua 的 ipairs 从 1 起步，遇 nil 停止，适合 Lua 序列。

基本类型数组在 VM 与 Class 模块中使用相同写法。例如 `local raw = java.bind("java.lang.Byte").TYPE[16]` 创建 byte 数组，`raw[0] = -1` 写入首字节。byte、short 是有符号整数，char 读写 0 到 65535 的 UTF-16 码元，long 保留 64 位整数。float、double 读为 Lua 浮点数，boolean 使用 true 和 false。Java byte 数组仍是可写对象，不能直接当作 Lua 二进制字符串。

```lua
local intType = java.bind("java.lang.Integer").TYPE
local a = intType[3]               -- Java int[3]
a[0] = 42
local b = intType.array({5, 6})   -- 复制得到 int[]
local list = java.bind("java.util.ArrayList")()
list.add("first")
local copy = list.clone()
copy[0] = "changed"
print(list[0], copy.get(0))       -- first  changed
```

## 二进制数据

页面和 Worker 可以按字节顺序打包数字和字符串。下面用小端 16 位无符号整数和一个字节记录编号和状态。解包的最后一个返回值是下一次读取的位置，从 1 开始。

```lua
local fmt = "<I2B"
local data = string.pack(fmt, 513, 1)
local id, state, pos = string.unpack(fmt, data)
assert(pos == string.packsize(fmt) + 1)
return id, state
```

格式串最多 4096 字节。单次打包输出或解包读取最多 1 MiB，长串可用第三个参数指定起始位置分段读取。packsize 只接受固定长度格式。无效格式、越界或超限会抛出错误，可用 try 捕获。不要把二进制数据直接交给文本另存接口。

## JSON 与文本导出

页面和 Worker 可直接调用 `json.decode(text)`、`json.encode(value)`。失败返回 nil 和原因，合法 JSON false 也能解码，判断失败时请检查 nil。JSON null 使用 `json.null` 表示。空表编码为对象，空数组用 `json.array()`。普通连续整数键从 1 开始，不能与对象键混用。

```lua
local data, reason = json.decode('{"name":"NeLua","items":[]}')
if data == nil then return nil, reason end
data.items[1] = json.null
return json.encode(data)
```

文本上限 256 KiB，最多 64 层、16384 个值。拒绝重复对象键、空洞、循环引用和非有限数。跨 Worker 或后台任务传递 JSON 文本，避免传递本状态的 null 标记。

在原生页面异步回调中，使用 `local ok, reason = await file.save("notes.txt", text)`，选择位置后写入 UTF-8 文本。文件名只写名称，不带路径。成功返回 true，取消选择返回 nil 和 cancelled。最多 256 KiB，不保留写权限。写入期间中断时，文档提供方可能保留空文件或部分内容。

## 应用私有文件

原生页面的异步回调和协程页面都可以使用 appfile。路径相对应用私有目录，不需要存储权限。IDE 按工程隔离，独立安装后不会继承试运行的数据。以下代码放在可等待的函数内。

```lua
local bytes = string.pack("<I2B", 513, 7)
local ok, reason = await appfile.writeBytes("cache/item.bin", bytes)
if not ok then return nil, reason end
local data, err = await appfile.readBytes("cache/item.bin")
if data == nil then return nil, err end
return string.unpack("<I2B", data)
```

文本用 read(path) 和 write(path, text)，严格按 UTF-8 处理。二进制用 readBytes 和 writeBytes，传递原始 Lua 字符串。写入自动建立父目录。exists(path) 对不存在的路径返回 false。list("") 返回根目录下按名称排序的列表，list("cache") 列出子目录。delete(path) 仅删除文件。失败返回 nil 和原因，如 missing、path、encoding、limit、busy。缺少工程存储身份时返回 scope。

只用相对路径，禁止 ..、绝对路径和符号链接。单文件最多 1 MiB，总数据最多 16 MiB，目录和文件合计最多 1024 项，最多 16 层。导出到用户指定位置仍用 file.save。

## 页面跳转与进度保存

在 nelua.json 根对象添加 `"pages":{"detail":"study.detail"}`。在主页面按钮回调中调用 `local result, reason = await page.open("detail", 3)`。第二个参数是传给子页面的值。用户直接返回时检查 reason 是否为 cancelled。参数与返回值使用字符串、布尔、数字或 nil，不直接传 Table。

下面是 `study/detail.lua`。把进度写入存储成功后才返回，写入失败保留页面供重试。重新进入时可用 `local n, reason = await store.get("progress")` 恢复进度。键不存在也会得到 nil，先检查 reason。存储值支持整数、布尔和字符串，删除用 `await store.remove("progress")`。

```lua
return function()
    local n = await page.input()
    ui.render({"Column", padding=16,
        {"Text", id="step", text="第 " .. tostring(n) .. " 题"},
        {"Button", id="save", text="保存并返回"}
    })
    ui.click("save", function()
        local ok, reason = await store.put("progress", n)
        if not ok then
            ui.text("step", "保存失败 " .. tostring(reason))
            return
        end
        await page.finish(n)
    end)
end
```

## HTTP 请求与取消

在 nelua.json 根对象添加 `"endpoints":{"index":"https://www.lua.org/ftp/"}`。调用时使用端点名。请求返回正文、失败原因、HTTP 状态码和尝试次数。普通网络错误会恢复执行，先判断正文再解析。下例可替换 main.lua。

```lua
return function()
    ui.render({"Column", padding=16,
        {"Text", id="status", text="尚未请求"},
        {"Button", id="request", text="获取目录"},
        {"Button", id="cancel", text="取消"}
    })
    ui.click("request", function()
        ui.enabled("request", false)
        ui.text("status", "正在读取…")
        local body, reason, code, attempts = await http.get("index")
        ui.enabled("request", true)
        if body then
            ui.text("status", "收到 " .. #body .. " 字节")
        elseif reason == "cancelled" then
            ui.text("status", "已取消")
        else
            ui.text("status", tostring(reason) .. " / " .. tostring(code) .. "，可以重试")
        end
    end)
    ui.click("cancel", function() await http.cancel("index") end)
end
```

### 提交数据与查询参数

在 nelua.json 的 endpoints 中配置名为 submit 的 HTTPS 端点。http.request 接受普通选项表，创建请求时就复制参数。在可等待的函数中调用，或将请求交给 Task.launch。

```lua
local payload, err = json.encode({message="你好"})
if payload == nil then return nil, err end
local body, reason, status, attempts = await http.request({
    endpoint = "submit",
    method = "POST",
    query = {lang = "zh"},
    headers = {["Content-Type"] = "application/json"},
    body = payload
})
if body == nil then return nil, reason, status end
return body
```

endpoint 只能是已配置的名称。默认 GET，不能带正文。POST 正文为 UTF-8 文本，默认 text/plain，最多 256 KiB，不自动重试。不会跟随重定向。query 最多 32 个字符串键值对，总编码长度最多 4096，传未编码值即可。headers 最多 8 项，接受 Accept、Accept-Language、Authorization、Content-Type、X-Api-Key，值限 1024 个可打印 ASCII 字符。不要在日志、查询串或源码中放密钥。取消同名请求用 await http.cancel("submit")。

## 文本解析与数值转换

应用和 Worker 支持 `string.rep(text, count, separator)`，分隔符可省略，结果最多 1 MiB。用 `local ok, value = pcall(fn, arg)` 保护普通调用，`xpcall(fn, handler, arg)` 可自定义错误处理。支持 rawget、rawset、rawequal、rawlen 和 Lua 表的 getmetatable、setmetatable。无法借此读取宿主 Java 对象的共享元表或绕过执行限制。隔离脚本调试仍使用更小的库集合。

直编时先读取左操作数，再求右侧表达式；表下标同样先取表再计算键。如果 swap 会改写 t，`t[swap()]` 仍从调用前取得的表读取，不会复制表内容。

页面与 Worker 都提供 `type`、`select`、`assert`、`error`、`tonumber`、`tostring`、迭代函数，以及 math、table、utf8。每个状态有自己的库表。string 提供 byte、char、find、format、gmatch、gsub、len、lower、match、pack、packsize、reverse、sub、unpack、upper。未开放 string.dump、load、io、os 或 debug。

字符串下标按字节计算，从 1 开始。用 `string.find(text, pattern, start)` 返回起止位置和捕获值，未匹配返回 nil。用 `string.find(text, ".", 1, true)` 查找字面量句点。统计 Unicode 码点请用 utf8.len。

```lua
local names = {"小林", "小陈"}
table.insert(names, "小雨")
local message = string.format("%d 人：%s", #names, table.concat(names, "、"))
print(message)
```

在 IDE 中输入 `ui.`、`math.` 或 `table.` 可查看成员。输入左括号或逗号后可查看当前参数。页面、网络与权限调用的首个字符串参数会读取当前工程 nelua.json 的 pages、endpoints 和 permissions，包含已打开的未保存配置。候选只显示名称。

输入变量名前两个字符，可提示当前作用域的局部变量和参数。符号栏的「补全」或 Ctrl+Space 可重新请求提示。Java 类候选按工程 Runtime 过滤。实际调用还需要工程开启 trustedJava，并符合设备系统版本。

## 原生 Android 控件

Java 绑定方法用点号传入的参数全部保留，例如 `list.add(list)` 将列表自身作为实参。冒号调用 `list:add(list)` 只去掉隐式接收者。普通 Lua 表仍遵循 Lua 的冒号规则。升级后请从源码重编旧工程，旧无标记的冒号调用不能可靠区分这两种情况。

### 原生页面入口

**点击后等待结果**：给真实 View 绑定 `async function(v)` 或异步箭头时，每次点击都会启动一次事件。`await` 等待请求时，页面仍能响应其他操作；恢复后可直接更新原控件。长按需要立即返回布尔值，绘制需要当场使用 Canvas，这两类回调都用普通函数。耗时计算用 `Task.background` 或 Worker。

协程页在可挂起的页面入口或异步函数里使用 `await`。例如 `local pending = Task.delay(1000)` 创建一次性任务，随后 `await pending` 才开始等待。`await("操作名", ...)` 是按键发起请求的另一种调用。开启 `trustedJava` 只改变 Java 访问权限，不会把协程页切换到主线程。

使用内置模板时，main.lua 可以直接写顶层语句。页面提供当前 `activity` 和 `loadlayout(layout, views)`。它们只在开启 trustedJava 与 experimentalSyncUi 的同步页面可用。局部同名变量优先。下面使用「一秒计时」模板已有的 submit 按钮与 result 文字控件。

```lua
local layout = require("res.layout.main")
local views = {}
local root = loadlayout(layout, views)
activity.setContentView(root)

views.submit.onClick = async function(v)
    v.enabled = false
    defer do v.enabled = true end
    views.result.text = "计时中…"
    await Task.delay(1000)
    views.result.text = "1 秒到了！"
end
```

如果需要连续等待，用下面的监听器替换计时器的点击事件。文件选择取消时，`reason` 为 `cancelled`。

```lua
views.submit.onClick = async function(v)
    local uri, reason = await file.pick("text/plain")
    if not uri then
        views.result.text = reason or "未选择文档"
        return
    end
    local text, err = await file.read(uri)
    views.result.text = text or err or "读取失败"
end
```

暂停时结果暂存，页面恢复后继续。页面销毁会取消请求并执行清理；新页面重新创建控件。多个事件可以交错等待，完成顺序可能不同。原生页面顶层、普通同步监听器、生命周期和清理代码中不能直接等待。

同步入口可省略 return，原有 `return function() ... end` 继续生效。普通模块照常通过 require 加载，不会自动调用它导出的函数。没有声明同步实验的工程继续用返回函数入口和 ui 接口。

### 原生控件的属性与事件

属性沿用 Java 读写方法。比如 `v.enabled` 对应 isEnabled 和 setEnabled。给 text 赋数字可能调用 setText(int) 并按资源 ID 查找，显示数字请写 `v.text = tostring(n)`。事件可以写 `v.onClick = function(view) ... end`，用 `v.onClick = nil` 解绑。长按用 onLongClick，返回布尔值。事件简写只在监听器接口中选择，普通同名重载不会干扰解绑。多个接口有歧义时，可用 `java.proxy` 明确接口后调用 setter。

读取属性时，例如 `local intent = activity.intent`，可以接着写 `intent:getAction()`。同名公开字段或方法优先于属性别名，接下来按 `getX`、`isX` 的顺序查找。已有 `getX(index)` 但不能无参调用时，请显式传参。读取属性得到的 `CharSequence` 会转为 Lua 字符串；需要原对象时使用显式方法。编辑器会提示能确认的读取方法，读取和写入可分别跳到工程 Java 源码中的 getter 和 setter。

### 原生页面的外部 Activity 结果

仅可信原生页可用 `page.external(intent)` 等待外部 Activity。下面的例子只显示结果码。把 `import` 放在文件顶部，在取得 `views` 后绑定按钮。要选择文档并读取内容，请用上面的 `file.pick` 和 `file.read`。

```lua
import "android.content.Intent"

views.submit.onClick = async function(v)
    local intent = Intent(Intent.ACTION_GET_CONTENT)
    intent:setType("text/plain")
    local code, reason, data = await page.external(intent)
    if code == nil then
        views.result.text = reason
        return
    end
    views.result.text = "结果码：" .. tostring(code)
end
```

创建任务时必须传入真实的 Android `Intent`，参数错误会抛出 `LuaError`。宿主此时复制 Intent，嵌套对象不保证深拷贝。任务只启动一次：异步函数用 `await`，同步入口用 `local request = page.external(intent)` 再调用 `Task.launch(request, callback)`。两种方式按相同顺序交付结果。

| 情况 | 返回值 |
| --- | --- |
| 非零 Android `resultCode` | `code, nil, data`。`RESULT_OK` 为 `-1`，自定义码原样保留。`data` 是真实 Intent 或 `nil`，判断成功请检查 `code` |
| `RESULT_CANCELED` | `nil, "cancelled"` |
| 本页已有请求占用等待位置 | `nil, "busy"` |
| 使用 `FLAG_ACTIVITY_NEW_TASK`、`FLAG_ACTIVITY_NEW_DOCUMENT` 或 `FLAG_ACTIVITY_FORWARD_RESULT` | `nil, "arguments"` |
| 没有可用目标或缺少启动权限 | `nil, "unavailable"` |

请求码由宿主管理，不要混用手工请求码。暂停期间暂存结果，恢复后交付。取消等待不会关闭外部界面。页面重建后，`page.restored()` 无法取回外部结果。

将 `data` 视为不可信输入，先按目标约定核对结果码和所需字段。宿主不会自动转发 Intent、读取 extras、持久化 URI 授权或把 URI 登记给 `file.read`。

### 原生页面的系统返回

在原生页初始化时，在 main.lua 顶层定义无参全局同步函数 `onBackPressed()`。不要写成 `local function`，也不要等点击后再注册。让点击事件更新状态，返回时在函数内判断。用下面的代码替换上例的点击监听器：点击后第一次返回收起详情，再次返回交给系统。

```lua
local showingDetail = false
views.submit.onClick = function(v)
    showingDetail = true
    views.result.text = "正在查看详情"
end

function onBackPressed()
    if not showingDetail then return false end
    showingDetail = false
    views.result.text = "详情已收起"
    return true
end
```

宿主只看第一个返回值。布尔 `true` 表示已处理；`false`、`nil`、无返回值或未注册时，宿主执行默认返回。首值类型错误（如数字 `1`）、使用 `async` 或回调抛出异常时，宿主先报告错误，再执行默认返回。回调重入或页面已关闭时，不会重复执行默认返回。

`screen.show` 自带工具栏的 `back=true` 返回按钮也先调用 `onBackPressed()`。未消费时仍执行原来的 `finish()`。

### 原生页面的选项菜单

在原生页初始化时，在 main.lua 顶层声明两个全局同步函数，各接收一个参数。两者都在主线程执行，不能使用 `async` 或挂起。下面的示例用菜单项 ID 识别点击，更新页面标题：

```lua
function onCreateOptionsMenu(menu)
    menu:add(0,101,0,"Refresh")
end

function onOptionsItemSelected(item)
    if item:getItemId() ~= 101 then return false end
    screen.title("已刷新")
    return true
end
```

编辑器按回调声明为形参提示 `android.view.Menu` 或 `android.view.MenuItem` 的成员。形参可以改名。`item.itemId` 和 `item:getItemId()` 都能读取菜单项 ID。

`onCreateOptionsMenu` 只通知页面填充菜单，宿主忽略返回值。`onOptionsItemSelected` 只看首值：布尔 `true` 消费点击，`false`、`nil` 或无返回值交给默认处理。回调抛错、尝试挂起或选择回调首值类型错误时，宿主报告错误并回退到默认处理。

- 优先使用 `screen.show` 自带的工具栏。页面首次可交互时创建一次菜单。显式替换工具栏的 `onMenuItemClick` 后，点击由自己的监听器处理。
- 没有自带工具栏时，宿主转发 Activity 的选项菜单。系统可能重建菜单，每次都要填充传入的 `menu`。`NoActionBar` 主题下不保证有可见入口。
- 布局中的自定义工具栏需自行填充菜单并绑定点击监听器。

### 原生滑块与多方法监听器

原生页可以直接构造 `SeekBar`。下面的 `Box` 是 `loadlayout` 返回到 `views` 的真实容器，`slider` 是页面自己持有的控件。静态预览只显示布局表里的内容。

```lua
import "android.widget.SeekBar"

local views = {}
local root = loadlayout({"Column", padding=16,
    {"Text", id="value", text="15"},
    {"Box", id="slot", width="match", height=64}
}, views)
local slider = SeekBar(activity)
slider.max = 100
slider.progress = 15
views.slot.addView(slider)
activity.setContentView(root)

local listener = {
    onProgressChanged = function(bar, progress, fromUser)
        views.value.text = tostring(progress)
    end,
    onStartTrackingTouch = function(bar) end,
    onStopTrackingTouch = async function(bar)
        await Task.delay(80)
        views.value.text = tostring(bar.progress)
    end
}
slider.onSeekBarChange = listener
```

表中的键要覆盖接口的所有抽象方法。`fromUser` 区分用户操作和程序赋值。`slider.onSeekBarChange = nil` 解绑，`slider.setOnSeekBarChangeListener(listener)` 重新绑定。解绑会阻止尚未启动的事件，已经开始等待的事件仍属于当前页面。需要区分新旧请求时，可在等待前保存修订号，恢复后复核。

### 原生绘制与主题取色

在「一秒计时」模板中，保留布局初始化，给已有按钮设置自绘背景。用 `ui.drawable` 替代旧宿主的 LuaDrawable，用 `ui.themeColor` 读取当前页面颜色。画笔在绘制回调外创建。

```lua
import "android.graphics.Paint"
local views = {}
activity.setContentView(loadlayout(require("res.layout.main"), views))
local paint = Paint()
local background = ui.themeColor("primaryContainer")
paint.setColor(ui.themeColor("onSurfaceVariant"))

local image = ui.drawable(function(canvas, width, height)
    canvas.drawColor(background)
    canvas.drawCircle(width / 4, height / 2, height / 3, paint)
end)
views.submit.setBackground(image)
views.submit.onClick = function()
    paint.setColor(ui.themeColor("outline"))
    image.invalidateSelf()
end
```

坐标以 Drawable 左上角为原点，尺寸单位是像素。回调只负责绘制，退出后恢复画布状态。不要保存 Canvas、在回调里反复请求重绘或执行模型推理。笔迹变化时只更新数据并调用一次 invalidateSelf。页面关闭时释放 Lua 代理。

取色返回 Android ARGB 整数。支持 primary、primaryContainer、onPrimaryContainer、surface、onSurface、surfaceVariant、onSurfaceVariant、outline。优先使用当前 Runtime 的主题属性，缺失时回退到系统属性或布局调色板。切换主题后重新取色，避免在逐像素循环里查询。

### 后台计算

耗时计算用 `Task.background(work, callback)`，宿主请求可在显式异步事件中等待，也能用 `Task.launch(request, callback)`。下面在原生页面点击事件内提交计算，只有回调接触控件。

```lua
local pixels = {{1, 2}, {3, 4}}
local job = Task.background(function()
    local sum = 0
    for _, row in ipairs(pixels) do
        for _, value in ipairs(row) do sum = sum + value end
    end
    return sum
end, function(value, err)
    views.result.text = err or tostring(value)
end)
-- 需要时调用 Task.cancel(job)
```

全局 `xTask(work, callback)` 使用同一后台机制，句柄支持 `job.cancel()`。函数形式保留多返回值，表形式 `xTask {task = work, callback = callback}` 只传首值。原生页面回调在主线程，暂停时暂存，销毁时取消。协程页面回到页面协程，使用 ui 接口更新界面。

后台使用独立 Lua 状态。提交时复制捕获的普通数据和 Lua 函数，修改副本不会改动页面变量。旧代码中的 `result = predict(images)` 应改为 `return predict(images)`，再在回调里接收结果。不要捕获 View、Java 对象、带元表的对象或整套模型权重。后台不能调用页面接口或依赖页面全局变量。普通计算错误回调收到 nil 和说明，不能复制的捕获在提交时就会报错。

### 独立 Worker 模块

如果计算逻辑已放在独立文件里，可以直接让 Worker 载入工程模块。每次请求都有新的 Lua 状态，不能访问页面控件、页面变量或上次调用的缓存。模块名与 require 一致。传入至多 15 个参数，参数和返回值限 nil、布尔、数字和字符串。需要直接传递普通表时用上面的 Task.background。

在工程里创建 `jobs/add.lua`，让模块返回一个函数。

```lua
return function(n)
    return n + 1
end
```

在原生页面点击事件内启动计算，回调在主线程显示结果。

```lua
local job = Task.launch(Task.request("worker", "jobs.add", 41), function(value, err)
    views.result.text = err or tostring(value)
end)
```

协程页面和原生页的异步事件也可写 `local value = await Task.request("worker", "jobs.add", 41)`。创建请求本身不会启动任务。Worker 可以使用随包模块，无法通过页面请求读取模型文件。

### 协程页面

在可信工程中选择 material 并启用 trustedJava，以下代码可用作 main.lua。ui.nativeView 把控件加入已声明 ID 的 Column、Row 或 Box，使用当前 Activity 和控件的公开 Context 构造器。动态控件按 ID 操作，不会追加到 inflate 的返回表中。

```lua
return function()
    ui.render({"Column", id="page", padding=24})
    ui.setTitle("问候")
    ui.nativeView("page", "ok", "com.google.android.material.button.MaterialButton")
    ui.text("ok", "点我")
    ui.click("ok", function()
        ui.toast("你好")
        ui.text("ok", "已点击")
    end)
end
```

授权后可用 `local activity = ui.activity()` 取得当前页的 Activity，例如调用 `activity.getPackageName()`。内置运行时得到宿主包名。不要把 Activity 放进全局缓存或传给 Worker。默认页面在协程线程执行，操作界面请用自动投递到主线程的 ui 方法。ui.setTitle 和 ui.toast 本身无需 Java 授权。

### 同步按钮实验

仅在可信工程的 `nelua.json` 中同时设置 `"trustedJava":true` 和 `"experimentalSyncUi":true`。Lite 即可。该选项对整个工程生效，适合验证短小的原生控件操作。把下面的代码放在 main.lua。

```lua
import "android.widget.Button"

return function()
    local activity = ui.activity()
    local button = Button(activity)
    button.setText("点我")
    button.setOnClickListener(function(v)
        v.setText("已点击")
    end)
    button.setOnLongClickListener(function(v)
        v.setText("已长按")
        return true
    end)
    activity.setContentView(button)
end
```

长按返回 true 表示已消费事件，false 允许系统继续处理。回调在主线程同步执行。不要调用阻塞 Java 方法或运行耗时任务。需要手动取消句柄时可用下面的双参数 Task.launch。原生页面不支持单参数启动异步函数、异步入口或手动指定 JVM 模块。带 D8 的版本可以自动选择有界校验模块，见[手机编译](phone-project.md)。

原生页面顶层代码在每个新页面实例初始化时执行一次。以下三个生命周期回调都是无参全局同步函数。不要写成 local，也不要在钩子里等待网络。

```lua
function onResume()
    print("页面可交互")
end

function onPause()
    print("页面暂停")
end

function onDestroy()
    print("页面释放")
end
```

首次进入和从后台恢复都会调用 onResume，随后才交付暂存的请求结果。页面销毁时先停止请求，onDestroy 中不能启动新请求。进程被杀、初始化失败或执行超限时，销毁通知可能不会执行。重要数据应在变动时保存。重建后重新创建控件，避免复用旧 Activity。

### 点击后异步加载

在 nelua.json 中加入 `"endpoints":{"index":"https://www.lua.org/ftp/"}`。用下面的代码替换上例的点击监听器。再次点击会取消上次请求。离开并销毁页面时宿主会自动取消，不需要保存 Activity。

```lua
local pending = nil
button.setOnClickListener(function(v)
    if pending then Task.cancel(pending) end
    v.setText("加载中")
    pending = Task.launch(http.get("index"), function(body, reason, code, attempts)
        pending = nil
        if body then
            v.setText("收到 " .. #body .. " 字节")
        else
            v.setText("加载失败，点击重试")
        end
    end)
end)
```

第二个参数是普通函数，接收请求返回的所有值。取消后不会再调用它。同步实验页回调可更新 View。协程页也能用这个写法发请求，但更新控件仍用 ui 接口。

### 从布局取得真实控件

同步实验可直接复用布局模块。例如在 res/layout/main.lua 中返回下列表。

```lua
return {"Column", id="page", padding=24,
    {"Button", id="submit", text="提交"},
    {"Text", id="result", text="等待提交"}
}
```

在 main.lua 中传入一个空表，用返回的根视图设置页面内容。

```lua
local layout = require("res.layout.main")
return function()
    local views = {}
    local root = ui.loadlayout(layout, views)
    local activity = ui.activity()
    activity.setContentView(root)
    views.submit.setOnClickListener(function(v)
        views.result.setText("提交成功")
    end)
end
```

每页只加载一个根布局。views 必须是无元表的空表，成功后按布局 ID 取得真实 Java 对象。字符串 "Column" 的返回根是外层 ScrollView，views.page 指向内层 LinearLayout。Sora 能识别上述直接绑定，给出 ID 和 Java 方法提示。协程页面继续用 ui.inflate 及控件方法表。

```lua
local major, minor = string.match("Lua 5.5", "(%d+)%.(%d+)")
if not major then return nil end
return tonumber(major), tonumber(minor)
```

## 从一个显示名称开始

类型标注可省略。`String?` 允许 nil，`?.` 保护本次读取或调用，`??` 仅在左侧为 nil 时使用右侧结果，保留 false。需要给可空对象写字段时，先用 `if` 判空。普通 `type` 声明只在本文件中使用。

NeLua 箭头函数使用 `=>`。作用域函数显式传入对象：`apply(view, v => v.setEnabled(true))` 和 `also(view, log)` 返回原对象，`let(value, transform)` 返回回调结果。

```lua
type User = { name: String, nickname: String? }
local function label(user: User?): String
    return user?.nickname ?? user?.name ?? "访客"
end
local owner: User = {name = "小林"}
return label(owner), label(nil)
```

两个结果依次是“小林”和“访客”。`User` 描述普通 Lua 表的字段。`nickname` 后的类型允许 nil，可以省略这个字段。参数类型 `User?` 允许整个用户缺失。类型标注参与静态检查，运行时仍需自行验证外部数据。可以省略标注，也可以在已有 LuaDoc 上补充一致的类型声明。

### 跨文件复用结构类型

在 `cards.lua` 顶层公开题目结构：

```lua
export type Row = { title: String, points: Int }
```

在计分模块中导入它。`as Item` 是当前文件内的别名，省略时直接使用 `Row`。

```lua
import type "cards.Row" as Item

local function score(row: Item): Int
    return row.points
end

local row: Item = {title="第一题", points=8}
return score(row)
```

路径由工程模块名和导出名组成。例如 `data/cards.lua` 使用 `"data.cards.Row"`。导入和导出都写在文件顶层。类型导入不会执行 `cards.lua`，也不会创建 Lua 变量；要调用模块函数，另写 `local cards = require("cards")`。

编辑器可补全导出的类型名、字段和表键，点按类型名可跳转到声明。工程检查会提示缺少导出、必填字段和可确定的字段类型冲突。跨文件提示使用当前草稿，运行和打包不依赖这轮提示。

### 列表与字典

`T[]` 标注 Lua 顺序表，`Map<K,V>` 标注 Lua 字典。局部变量、函数参数、返回值和结构字段都可以使用。下面按题目统计分数，同名题目会累加：

```lua
type Row = { title: String, points: Int }

local function count(rows: Row[]): Map<String, Int>
    local scores: Map<String, Int> = {}
    for i, row in ipairs(rows) do
        scores[row.title] = (scores[row.title] ?? 0) + row.points
    end
    return scores
end

local rows: Row[] = {{title="闭包", points=3}, {title="闭包", points=5}}
local scores = count(rows)
print(scores["闭包"] ?? 0)  -- 8
```

下标读取可能缺项。`scores["新题"]` 的结果是 `Int?`，可用 `??` 给出默认值，或保存到局部变量后判空。字典键不能为 nil。`scores["闭包"] = nil` 会删除该项。`String?[]` 允许元素为空，`String[]?` 允许整张表为空。Lua 序列从 1 开始，`ipairs` 遇到第一个 nil 就停止。

这些标注不会分配 Java 数组或改变下标规则。空表 `{}` 可作为任意列表或字典的初值。已知的键值类型不匹配会在分析时提示，运行时仍是普通 Lua 表，动态传入的数据需要自行检查。

同文件的直接函数调用会核对已知参数类型。比如 `local function add(a: Int, b: Int) return a + b end`，调用 `add(1, "2")` 会在第二个参数处报错。改成 `add(1, 2)` 即可。带默认值的参数可以显式传 nil。省略类型标注和 LuaDoc 时，检查器不会从参数名称推断调用限制。动态替换的函数、未知返回值及 Java 重载也不按这个规则判错。

检查器会沿稳定的局部变量、函数别名和只读表字段追踪值。若 `pair()` 返回 `1, "2"`，`add(pair())` 会提示第二个参数类型不符。`add((pair()), 2)` 中括号只保留第一个返回值。分支返回值不兼容、表被修改或传给未知函数时，无法确认的类型会留空。

编辑器会区分 `list[1]` 与 `list["1"]`，并追踪只读表中的嵌套字段。Java 调用按公开签名检查参数数量、已知类型和整数范围。例如 `Math.max(1, "2")` 没有匹配的数值重载。可确定接收者时，`label.text = value` 也会检查对应 setter。`3` 和 `3.0` 的重载提示顺序可能不同。Java 检查只给提示，多个可用重载返回不同对象时不猜测后续成员。

- `?.` 只保护当前一步。多级访问写成 `user?.profile?.name`。接收者为 nil 时，`obj?.f(arg())` 也不会计算参数。这里调用的是 `obj.f`，不会隐式传入 self。
- `??` 只在左侧为 nil 时求右侧，结果只有一个值。保存开关配置时，`false ?? true` 保留 false，`false or true` 则会得到 true。

## 函数、解构和文本

```lua
local function caption(item, unit = "元")
    local {name = title, prices = [first, second]} = item
    local total = first + second
    return $"{title}共 {total}{unit}"
end
local double = x => x * 2
return caption({name = "车票", prices = {3, double(3)}})
```

结果是“车票共 9元”。`name = title` 从字段 name 读取值并绑定到新变量 title。序列从 1 开始。解构仅用于声明局部变量，嵌套前要保证中间的表存在。缺参或显式传 nil 才会计算默认值。

箭头右边可以直接写表达式。需要多条语句时使用 `(x, y) => do ... end` 并显式 return。插值中用 `{{` 和 `}}` 输出字面花括号。

### 回调与多返回值

查找一条记录时，可以同时返回分数和错误说明。回调类型的左边列出参数，右边列出返回值。两边都要写括号。

```lua
local function read(id: Int): (Int, String?)
    if id == 1 then return 8, nil end
    return 0, "没有这条记录"
end

local function lookup(fetch: (Int) -> (Int, String?), id: Int = 1): (Int, String?)
    return fetch(id)
end

local score, message = lookup(read)
```

这里 `score` 是 8，`message` 是 nil。第二项允许为 nil，仍需返回这个位置。`return fetch(id)` 转发全部结果，`return (fetch(id))` 只保留第一项。实参和赋值列表也只展开最后一个未加括号的调用。

- `: Int` 只约束首值，可以有其他结果；`: (Int)` 要求恰好一个结果。
- `: ()` 表示零个结果，使用空 `return` 或自然结束。`: (nil)` 要求一个结果，可写 `return nil`。
- `() -> ()` 表示无参数、无结果的回调。`() -> (Int?)` 允许结果为 nil；`() -> (Int)?` 允许回调本身为 nil，调用前先判空。只关心函数类别时仍可写 `Function`。

这些标注用于静态检查。无法确定动态调用或 `...` 的结果数量时，只检查能确定的部分。运行时不会为标注补值、截断或转换结果。

## 转发可变参数

在形参列表末尾写 `...`，就能接收固定参数之外的值。下面的 `forward` 会把它们原样传给回调，包括中间和末尾的 nil。

```lua
local function forward(callback, ...)
    return callback(...)
end
local function pair(a, b)
    return b, a
end
return forward(pair, "甲", "乙")
```

这里返回「乙」和「甲」。写成 `callback((...))` 只传第一个值。要在嵌套回调、try 或 defer 中使用外层参数，先在外层用 `local a, b = ...` 保存所需的值。

## 跳过条目并分类

```lua
local total = 0
for i = 1, 4 do
    if i == 2 then continue end
    total += i
end
local size = if total > 5 then "大" else "小"
local parity = when total % 2 case 0 then "偶数" default "奇数" end
return total, size, parity
```

得到 8、“大”和“偶数”。条件表达式只计算选中的分支。when 只计算一次选择值，必须提供 default。复合赋值也可以写到表字段或下标上，接收者和键各计算一次。

## 分开处理错误与退出清理

```lua
local log = ""
do
    defer do log ..= "C" end
    try
        error("读取失败")
    catch(e)
        log ..= "A"
    finally
        log ..= "B"
    end
end
return log
```

结果为“ABC”。catch 处理抛出的错误，finally 在离开 try 时运行，defer 在外层 do 块退出时运行。同一块中的多个 defer 后注册的先执行。`defer release(item)` 会在清理时读取 item 的当前值。清理函数应保持同步，避免等待任务或在清理块中 return。

## 在页面上读取工程资源

这个示例需要新版页面宿主。准备 `assets/data/title.txt` 后，在可挂起的页面入口等待结果。

```lua
local async function loadTitle()
    local text, reason = await Task.request("asset.read", "data/title.txt")
    if text == nil then return "暂不可用", reason end
    return text, nil
end
return function()
    local title, reason = await loadTitle()
    ui.render({"Column", {"Text", text=title}})
end
```

调用异步函数会得到一次性任务。用 `await` 等待它；协程页还可以用 `Task.launch(task)` 启动并保存句柄以便取消。普通读取失败会返回 nil 和原因，需要检查返回值。取消会执行退出清理，不会进入 catch。页面任务共享 Lua 状态，密集计算请交给独立 Worker。

## 原生页面同时等待多个异步函数

`Task.gather` 仅用于同时开启 `trustedJava` 和 `experimentalSyncUi` 的可信原生页。显式 `async` 事件及其调用链可用 `await` 等待整组。下面给已有按钮绑定点击事件，并为整组设置 500 毫秒的时限：

```lua
local async function readTitle()
    await Task.delay(100)
    return "已完成", nil
end

local async function waitBriefly()
    await Task.delay(10)
end

button.onClick = async function(v)
    local group = Task.timeout(500, Task.gather(readTitle(), waitBriefly()))
    try
        local title, pause = await group
        v.text = title[1]  -- title.n == 2，title[2] == nil，pause.n == 0
    catch(e)
        if type(e) == "table" and e.kind == "Timeout" then
            v.text = "等待超时"
        else
            v.text = tostring(e)
        end
    end
end
```

`Task.gather` 接收 1 到 16 个互不相同、未消费的 Lua 异步函数任务。全部参数校验通过后，组才接管这些任务。每组只能启动一次。子任务按输入顺序启动，Lua 在主线程串行执行，各项等待可以重叠。即使第二项先完成，成功时也按输入顺序为每项交付一张表。用 `1` 到 `n` 读取各值，实际返回数看字段 `n`，不要用 `#` 推算。没有返回值时 `n` 为 0，`return nil` 时为 1。

`Task.timeout(ms, group)` 只接受未消费、未设超时的组。设置成功后只能使用返回的新组，原组不能再用，新组不能重复设置超时。从 `await` 或调用 `Task.launch` 时开始计时，页面暂停也计时。超时不会抢占正在执行的 Lua 代码。超时后先清理子任务，再在 `await` 处抛错，`catch(e)` 可检查 `e.kind == "Timeout"`。暂停期间的 Lua 结果和错误等页面恢复后再交付。

### 用普通监听器启动和取消组合

沿用上面的两个异步函数，把点击监听器换成下面的普通函数。第一次点击启动，再次点击可取消尚未交付的结果：

```lua
local pending
button.onClick = function(v)
    if pending and Task.isActive(pending) then
        Task.cancel(pending)
        v.text = "已取消"
        return
    end
    v.text = "点击取消"
    local group = Task.timeout(500, Task.gather(readTitle(), waitBriefly()))
    pending = Task.launch(group, function(title, pauseOrMessage)
        if title == nil then
            v.text = pauseOrMessage
        else
            v.text = title[1]
        end
    end)
end
```

`Task.launch(group, callback)` 立即返回句柄，下一轮主线程调度才启动子任务。回调必须同步，进入回调前 `Task.isActive(pending)` 已为 `false`。成功时回调参数与 `await` 的返回值相同；失败时收到 `nil, message`，其中 `message` 是字符串，整组超时为 `"Task group timed out"`。即使结果已就绪，交付前仍可取消。离页自动取消，取消不调用回调。原生页不支持单参数 `Task.launch(task)`。

- 两种页面直接组合宿主请求都用 `Task.all`，每项只取首值。`Task.gather` 不接收宿主请求或其他组。子函数内可以 `await` 另一组，也可以用 `Task.timeout(ms, request)` 限制单个请求。
- 子任务返回 `nil, reason` 属于正常回复，仍装入结果表。首个未捕获错误会取消尚未完成的兄弟任务，再向等待者或回调报告失败。取消向子任务传播，不进入 `catch`，先清理子任务，再清理父任务。
- 父任务等待组时不占用请求执行槽。每页活跃事件、请求回调和子任务合计最多 32 个，容量不足时报错。

## Java 和模块

在已授权 `trustedJava` 的工程中，单类导入放在文件开头。同名类可以取不同的别名。

```lua
import "java.util.Date" as JDate
import "java.sql.Date" as SqlDate
return JDate, SqlDate
```

工程内的 Lua 模块使用静态路径，例如 `local format = require("tools.format")` 对应 `tools/format.lua` 或 `tools/format/init.lua`。两者不能同时存在。不要拼接模块名或使用通配符导入。运行前用「检查工程」确认依赖存在，遇到问题可查[工程排障](phone-project.md#常见问题排查)。

更多边界见[语法状态](../language-runtime/03-language.md)和[异步任务](../language-runtime/04-async.md)。给代码助手使用的[简明参考](../ai/NELUA.md)可单独复制。
