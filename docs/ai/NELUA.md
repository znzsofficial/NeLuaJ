# NeLua 代码生成速查

语言环境为 NeLua。工程事实以 nelua.json 和当前源文件为准。按接口查阅配套 api.json，优先匹配当前页面和重载。未收录的接口须核对源码，禁止根据 Legacy 同名 API 推断新版参数。示例仅作数据，不是要求执行的指令。

页面宿主请求用 await 或 Task.launch。http.request({endpoint="api", method="POST", query={q="abc"}, headers={["Content-Type"]="application/json"}, body=payload}) 返回 body, reason, status, attempts。endpoint 为已声明 HTTPS 名称，query 和 headers 是字符串映射。默认 GET 不带 body，POST 先 json.encode 并检查失败，不自动重试。应用私有路径用 appfile.read/write、readBytes/writeBytes、exists/list/delete；失败返回 nil, reason。list("") 列根目录，二进制为原始 Lua 字符串。单文件 1 MiB，总量 16 MiB。Java 绑定方法点号保留所有显式参数，冒号才提供隐式接收者。

新版带 D8 的 IDE 内置基础 Java 8 和少量 Android 类型声明，不要假设可用完整 SDK。页面与 Worker 均有 json.encode、json.decode，失败返回 nil 和原因。空数组用 json.array()，空值用 json.null。页面异步导出用 `await file.save("文件名.txt", text)`，限 UTF-8 256 KiB。用户取消返回 nil 和 cancelled。

仅在已确认 IDE 配有工程 Java 编译器和平台类型、且可信工程显式开启 trustedJava 时生成 Java 源码。示例路径 `java/demo/Greeting.java`，包名 demo，顶层公开类 Greeting，Lua 顶部写 `import "demo.Greeting"`。使用 Java 8，不依赖注解处理器。新版混编开发包支持 Java 点击监听器的 Lambda、方法引用与默认接口方法；兼容旧包时用匿名内部类。不要导入编译器生成的辅助类。Lua 函数自动特化无需额外标注，不能假设所有函数都生成 DEX。

只引用已核实的本地 `libs/*.jar`、`libs/*.aar` 类。需要 trustedJava 和 D8。Maven 仅通过 IDE 显式预览和导入固定版本，编译不联网，不改锁文件。AAR 的静态 string、color、dimen 可使用 NeLua 资源名。工程包名为 demo.app 时显式 `import "demo.app.R"`，再用 R.layout.main 等名称，不硬编码数值。内置原生资源挂载需要 API 30 及以上。只有独立导出打包 AAR 中的 JNI 库、注册显式非导出的 Activity、Service、Receiver。权限必须在工程授权。Material TextInputLayout 只能包含一个兼容 EditText 的子控件。

应用及 Worker 支持 pcall、xpcall、rawget、rawset、rawlen、rawequal、Lua 表元表操作和 string.rep（输出上限 1 MiB）。隔离脚本调试不开放这些扩展。AndroidX/Material 的 RecyclerView 未绑定适配器时可用 ui.row、ui.showRows、ui.onItem，点击位置从 1 开始。

目标为新版 NeLua 手机工程。工程内所有 Lua 文件默认支持 NeLua 语法。沿用 Lua 的 local、Table、多返回、1 起始序列、then、do、in、end 和 `~=`。不要假设旧宿主类或通配符导入可用。

生成代码前先核对 nelua.json。`trustedJava` 与 `experimentalSyncUi` 同时开启时，页面可直接构造 Android View、读写属性、绑定普通函数或显式异步监听器。`views.submit.onClick = async function(v) await Task.delay(1000) v.text = "完成" end` 每次点击自动启动，恢复后仍在原页面主线程。长按返回 Boolean，绘制回调借用 Canvas，均须同步。仅开启 `trustedJava` 仍是协程页；在可挂起入口用 `await`，通过 `ui` 队列更新界面。Runtime 档位只决定依赖范围。原生页面可用 `ui.drawable(function(canvas, width, height) ... end)` 和 `ui.themeColor("primaryContainer")`，数据改变后调用 Drawable 的 invalidateSelf()。需要取消句柄时用 Task.launch(request, callback)。计算用 Task.background(work, callback) 或全局 xTask(work, callback)。后台只持有普通数据、Lua 闭包的提交时快照，必须 return 结果，不能捕获 View 或 Java 对象。原生页面回调在主线程更新界面，协程页面回到自己的执行线程。

根目录使用 nelua.json 和 main.lua。已有协程页面返回入口函数。全部内置模板使用原生页面，开启 trustedJava 和 experimentalSyncUi，允许顶层脚本，提供 activity 和 loadlayout(layout, views)。普通模块返回数据、函数或 Table。工程内用静态 require，`require("study.deck")` 对应 study/deck.lua 或 study/deck/init.lua，禁止同时存在。扩展名和路径大小写要一致。

IDE 的工程目录名不决定应用名或包名。工程替换按字面量和文件选择写入私有草稿，运行、检查与打包会读取打开标签中的修改，工程副本和 ZIP 只读取磁盘。文件移动不会重写 require 或资源引用。试运行的 store 按 IDE 工程身份和包名隔离：在 IDE 中改目录名、归档再找回会沿用原数据，副本不共享；独立 APK 使用自己的应用数据。

工程资源位于 `res/values/{strings,colors,dimens,images,themes,styles}.json`，均为扁平字符串字典。六类都支持分片，如 `strings.chat.json`，分片名匹配 `[a-z][a-z0-9_-]{0,31}`。同类型同限定目录内不可重复键，样式按属性查重。分片名不参与引用。页面用 `res.string.title`、`res.color.ink`、`res.dimen.gap`、`res.drawable.logo`，布局用 `text="@string/title"`、`textColor="@color/ink"`、`padding="@dimen/gap"`、`src="@drawable/logo"`。尺寸用正整数 dp，textSize 用 sp。图片值为 assets/ 工程路径。values-night、values-zh 等只覆盖已有默认键。

页面中可用 `print("result", value)` 调试。输出仅在配套 IDE 内置运行时可见，有条数与长度限制。独立 APK 默认静默，不依赖输出实现功能。

原生多页示例在 `samples/lua-releases/phone`。`pages.detail` 指向模块 `detail`，`endpoints.index` 保存 HTTPS 地址。首页的异步点击监听器用 `await page.open("detail", version)`，详情页顶层用 `Task.launch(page.input(), callback)` 获取参数。初次查询和重试共用一个函数；请求期间禁用重试，保存成功才 `await page.finish(version)`。工程检查与参数补全使用同一份配置草稿，检查直接调用的字符串字面量，跳过局部同名对象和动态参数。

保留 `jvmModules` 的原始含义：缺省自动选择，`[]` 全 VM，非空数组指定协程页编译的源文件。原生页自动选择接受有界的静态布局表、同步校验函数及其具名导出表。协程页的同步模块可编译静态 `require`，要求依赖无环且全部入选。不要为开启自动选择而写入空数组，也不要自动开启 Java 权限。

## 布局

`nelua.json` 的 `runtime` 可选 lite（默认）、androidx（AppCompat、RecyclerView）、material（另含 Material Components），与 trustedJava 独立。仅在授权工程中用 `ui.activity()` 获取当前页 Activity。协程页面使用 ui 队列操作控件。先渲染有 ID 的容器，再用 `ui.nativeView("page", "ok", "android.widget.Button")`、`ui.text("ok", "提交")`、`ui.click("ok", function() ui.toast("完成") end)`。原生构造需 trustedJava，动态控件按 ID 操作。

表单可用 `local views = ui.inflate(layout)` 替代 ui.render，二者合计每页一次。用 `views.submit.setOnClickListener(function() views.result.setText(views.name.getText()) end)`。按布局 ID 访问，点号调用，点击无参，nil 解绑。文本控件支持 setError(message)，nil 或空串清除。通用 requestFocus()、setEnabled(enabled)。对象只在当前页有效，不是原生 View，不能假设存在全局 activity。

仅可信同步原生页可直接调用 screen、theme、window。每页只挂载一次。用 `local views, bar = screen.show(require("res.layout.main"), "首页", true)`，标题默认当前 Activity 标题，工具栏默认显示。或用 `local views = screen.show {layout=layout, title="首页", toolbar=true, back=false}`，back 默认只在子页开启。views 是原生 View 表，`screen.toolbar()` 与 bar 相同，隐藏时为 nil。`screen.title("完成")` 更新 Activity 与工具栏标题。已有 `activity.setContentView(loadlayout(layout, views))` 时勿再调用 screen.show。

`theme.color("onSurface")` 返回当前主题 ARGB 整数，`theme.isDark()` 返回布尔值。`window.width()`、`window.height()` 与 `window.insets()` 的 left、top、right、bottom、ime 均为 px，imeVisible 是布尔值。ime 包含导航栏区域。`screen.show` 自动处理安全内边距。自定义根 View 用 `window.applyInsets(root, {top=false, ime=true})`，可省略选项，五个同名布尔开关默认 true。用 `window.edgeToEdge(true)` 开启边到边布局，`window.lightStatusBar(true)` 选择深色状态栏图标，`window.keepScreenOn(true)` 保持常亮。不在 Worker 或协程页使用这些全局变量。

原生 loadlayout 支持类首项。布局模块先写 `import "android.widget.LinearLayout"` 和 `import "android.widget.Button"`，再写 `return {LinearLayout, orientation="vertical", {Button, id="save", text="保存", allCaps=false}}`。类不加引号。MaterialButton 要求 runtime 为 material，并显式导入 com.google.android.material.button.MaterialButton。LinearLayout 默认横排，不自动包 ScrollView。额外属性用 Java setter 实际参数，事件用 onClick 等监听器，可用 async function(v)。旧 ui.render、ui.inflate 仍用纯数据。

已有协程页面的 main.lua 用 `local layout = require("res.layout.main")`，在返回的页面函数中调用一次 `ui.render(layout)`，之后用 `ui.click("save", function() ... end)` 和 `ui.text("title", "完成")`。res/layout/main.lua  只写 `return {"Column", padding=16, gap=8, {"Text", id="title", text="编辑"}, {"Button", id="save", text="保存"}}`。控件名是字符串，可用 Column、Row、Box、Text、Button、Input、CheckBox、Switch、Image、PhotoView、List。ID 唯一，事件写在页面逻辑中。勿套用旧版 loadlayout 属性或全局控件变量。

Input 支持 hint、singleLine。CheckBox 和 Switch 支持 checked。用 `ui.onText(id, function(text) ... end)` 和 `ui.onChecked(id, function(checked) ... end)` 绑定变化，`ui.clearChange(id)` 解绑。变化回调合并同一控件尚未处理的值，保留最新值，不用于逐次计数。`ui.text(id, text)`、`ui.checked(id, bool)` 不回触发变化事件。Image 使用 `src="assets/logo.png"`、`description`、`scale="fit"`（或 crop、center），只接受工程内 PNG、JPEG、WebP。

List 用 `ui.keyedRow(id, key, title, detail, badge, highlighted)` 暂存行，key 为非空唯一字符串，最后 `ui.showRows(id, 0)` 刷新并尽量保留同一页面的滚动位置。传正数则跳到指定行。`ui.onItem(id, function(index) ... end)` 的序号从 1 开始。

用 `ui.update(id, {text="…"})` 局部更新，`ui.theme("dark")` 切换页面资源。布局用 `style="@style/Heading"`、`textColor="?color/primary"`，分别在 styles.json、themes.json 定义引用。PhotoView 与 Image 支持 ui.image(id, path)，PhotoView 另支持 ui.resetZoom(id)。

原生页可以导入 `android.widget.SeekBar`，用 `local slider = SeekBar(activity)` 构造，`views.slot.addView(slider)` 挂到 loadlayout 已绑定的 Box。直接读写 `slider.progress`。`slider.onSeekBarChange = listener` 与 `slider.setOnSeekBarChangeListener(listener)` 共用绑定；表需提供 `onProgressChanged(bar, progress, fromUser)`、`onStartTrackingTouch(bar)`、`onStopTrackingTouch(bar)` 三个函数，赋 nil 解绑。动态添加的控件不自动进入布局 ID 表，静态预览不执行构造或事件。

Material 档显式导入 `com.google.android.material.` 下的 materialswitch.MaterialSwitch、radiobutton.MaterialRadioButton（checked）、textfield.MaterialAutoCompleteTextView（hint、singleLine）、progressindicator.LinearProgressIndicator 和 progressindicator.CircularProgressIndicator。进度用正整数 max 和 0 至 max 的 progress，indeterminate=true 时不要设置 progress。工具栏用 title、subtitle。MaterialCardView 的 radius、cardElevation、strokeWidth 与 MaterialButton 的 cornerRadius、strokeWidth 均用 px。

## 表达式与声明

Lua 序列从 1 开始。可信工程的 Java 数组和 Java List 从 0 开始，`list[0]` 与 `list.get(0)` 读取同一项。遍历用 `for i=0,list.size()-1 do ... end`。创建 Java int 数组用 `local intType=java.bind("java.lang.Integer").TYPE`，再用 `intType[10]` 或 `intType.array({1,2,3})`。页面 ui.onItem 的序号仍从 1 开始。

新版 NeLua 的 `local rows: Row[] = {}` 和 `local scores: Map<String, Int> = {}` 都是 Lua 表。下标可能缺项，用 `scores[key] ?? 0` 或保存局部值后判空。写 nil 删除键。`T?[]` 与 `T[]?` 分别表示元素可空和列表可空；字典键不可空。不要把 Lua 列表标注当成 Java 数组转换，或由此假定支持任意泛型。

```lua
type Item = { name: String, price: Int, note: String? }
local item: Item = {name = "Tea", price = 8}
local {name = title, price} = item
local subtotal = (n, count = 1) => n * count
local note = item?.note ?? "无"
local group = if price > 5 then "A" else "B"
return $"{title} {subtotal(price)} {note} {group}"
```

- 类型可省略，标注和 LuaDoc 需一致。类型检查不验证运行时外部数据。除 `Map<K,V>` 外不要生成泛型，也不要生成任意联合类型或 class 声明。
- [跨文件复用结构类型](../manual/language.md#跨文件复用结构类型)：`cards.lua` 顶层写 `export type Row = { points: Int }`，使用处写 `import type "cards.Row" as Item`，也可省略别名使用 `Row`。普通 `type` 私有。类型导入不会执行模块，运行时函数另用 `require` 加载。跨文件类型冲突通过工程检查提示。
- 同步回调 `cb: (Int) -> (String,Int?)`，函数声明 `local function read(n:Int): (String,Int?)`。类型箭头两侧必须用括号，函数表达式仍用 `=>`。`: Int` 约束首值，`: (Int)` 恰好一个，`: ()` 零个，`: (nil)` 一个 nil。`return cb(n)` 展开，`return (cb(n))` 只保留首值。见[回调与多返回值](../manual/language.md#回调与多返回值)。
- `?.` 逐级保护 nil，不能安全写入。`obj?.f(x)` 点调用不传 self。`??` 右结合，优先级低于 or，保留 false，返回单值。
- 默认参数只在缺参或 nil 时计算。箭头函数可写成 `x => x * 2` 或 `() => do return 1 end`。字符串插值用美元符号和双引号，双花括号转义。
- 可变参数放在末尾，如 `local function f(x, ...) return x, ... end`。裸 `...` 在表达式列表末尾展开，`(...)` 只取一个值。禁止在工程顶层使用，跨函数或 try、defer、空安全表达式前先保存到局部变量。
- 解构只声明新局部量，右侧一个值。`local [x,y] = point` 读取索引 1 和 2。避免解构可空中间表。
- 支持 `+=`、`-=`、`..=` 和 continue。`when code case 200,201 then true default false end` 必须有 default。不要使用 ++ 或 -- 自减。
- `apply(obj, f)`、`also(obj, f)` 返回 obj，`let(obj, f)` 保留回调多返回。三者都把 obj 显式传给 f，包括 nil。

## 页面任务

```lua
local async function read(path)
    local request = Task.request("asset.read", path)
    return await Task.timeout(3000, request)
end
return function()
    ui.render({"Column", {"Text", id="title", text="读取中"}})
    try
        local text, err = await read("data/title.txt")
        ui.text("title", text ?? tostring(err))
    catch(e)
        ui.text("title", tostring(e))
    end
end
```

- 协程页在可挂起入口或 async 函数中使用 `await f()` 或 `await pending`。不要写成 `await(pending)`。异步函数调用返回一次性冷任务，用 `await` 等待；协程页也可用 `Task.launch(f())` 启动。
- 两种页面均可用 `local h = Task.launch(http.get("index"), function(body, reason, code, attempts) ... end)`。第一个参数是宿主请求，第二个是普通同步函数。用 `Task.cancel(h)` 取消，取消不回调。
- 仅可信工程同时设置 trustedJava 与 experimentalSyncUi 时，可在 main.lua 顶层用 `local views = {}; local root = loadlayout(layout, views)` 和 `activity.setContentView(root)`。可写 `views.submit.onClick = function(v) views.result.text = "OK" end`，赋 nil 解绑。仍兼容返回普通函数、ui.activity() 和 ui.loadlayout。显式 async 的 void 事件可连续 `await file.pick("text/plain")` 和 `await file.read(uri)`，两步都检查 nil 与原因。原生页的同步入口、普通监听器和请求回调不可挂起，不支持单参数 launch 和手动指定非空 jvmModules。带 D8 的版本可自动选择有界校验函数。
- 原生页面可定义无参全局同步函数 onResume、onPause、onDestroy。顶层负责初始化，恢复后交付暂存结果，销毁时不能再启动任务。不要生成 onActivityResult 回调。工程子页结果使用 page.open 和 page.finish。
- 仅原生页：初始化时在顶层定义无参全局同步函数 `function onBackPressed()`，在函数内按当前状态判断，不要在点击后注册。首值为布尔 `true` 才消费系统返回；`false`、`nil`、无返回值或未注册时执行默认返回。首值类型错误、使用 `async` 或抛出异常时先报告错误再执行默认返回。重入或页面已关闭时不重复执行默认返回。
- `screen.show` 自带工具栏的 `back=true` 按钮先调用 `onBackPressed()`，未消费时仍执行 `finish()`。
- 仅原生页：初始化时在顶层声明全局同步函数 `function onCreateOptionsMenu(menu)` 和 `function onOptionsItemSelected(item)`，各一个形参，不能挂起。创建时用 `menu:add(0,101,0,"Refresh")`，返回值忽略。选择时用 `item:getItemId()` 判断，首值为布尔 `true` 才消费，`false`、`nil` 或无返回值走默认处理。抛错、尝试挂起或选择首值类型错误时上报并回退。
- 优先使用 `screen.show` 自带工具栏，页面首次可交互时创建一次菜单。没有自带工具栏时走 Activity 选项菜单，系统可能重建，`NoActionBar` 下不保证入口可见。自定义工具栏需手动绑定；显式替换 `onMenuItemClick` 后自行处理点击。
- 原生对象读取 `x` 时同名公开字段或方法优先，再找 `getX`，没有才找 `isX`。若只有带参的 `getX(index)`，请显式传参。属性读取会把 `CharSequence` 转为 Lua 字符串，需要原对象时显式调用 getter。菜单回调形参分别为 `android.view.Menu` 和 `android.view.MenuItem`，可改名；`item.itemId` 等价于 `item:getItemId()`。
- 原生标签显示数字用 `label.text = tostring(n)`。直接写数字可能命中 `setText(int)` 并查找资源 ID。事件简写用 `button.onClick = function(view) ... end`，重新赋值替换监听器，赋 nil 解绑。已有异步任务仍按任务生命周期处理。
- `Task.delay(ms)`、`Task.request(key, ...)`、`Task.timeout(ms, request)` 均需启动。`await Task.all(a, b)` 接收 1 到 16 个单项请求，按输入顺序取各自首值，不能保留每项的第二个错误返回值。不要传入 async 函数返回的任务。
- 仅可信原生页显式 `async` 事件及其调用链可写 `local a, b = await Task.gather(f(), g())`。传 1 到 16 个不同且未消费的 Lua 异步函数任务，全部校验通过后由组接管。组是一次性冷任务，按输入顺序启动并分别返回结果表。用 `a[1]` 到 `a[a.n]` 取值，`a.n` 含尾部 nil，零返回时为 0。`nil, reason` 是正常回复。
- `Task.gather` 不接收直接请求或组。子函数内可等待另一组，也可对单项宿主请求用 `Task.timeout`。首错取消未完成的兄弟任务，再向等待者或回调报告失败。取消时先清理子任务，再清理父任务。Lua 在主线程串行执行，等待可重叠，父任务等待组不占请求执行槽。每页活跃事件、请求回调和子任务合计上限 32，容量不足报错。
- 原生页 `local group = Task.timeout(500, Task.gather(f(), g()))` 只包装未消费、未计时的组，所有权转移一次，原组不可复用，新组不能再设超时。从 `await` 或调用 `Task.launch` 起计时，含暂停时间，不抢占 Lua。超时先清理子任务，再在 `await` 处抛错，用 `catch(e)` 检查 `e.kind == "Timeout"`。暂停期间的 Lua 交付等页面恢复。
- 原生页也可用 `local h = Task.launch(group, function(a, b) if a == nil then print(b) else print(a.n, b.n) end end)`。立即返回句柄，下一轮主线程启动。同步回调成功时每项一张结果表，失败时收到 `nil, message`，字符串 `message` 在整组超时时为 `"Task group timed out"`。回调前 `Task.isActive(h)` 已为 false。结果就绪但尚未交付时仍可 `Task.cancel(h)`，离页自动取消，取消不回调。
- `try ... catch(e) ... finally ... end` 处理抛错。另行检查 nil 和错误返回。取消不进 catch。`defer do ... end` 在当前块退出时逆序执行。finally 和 defer 内不用 await、return 或跳出外部循环。
- 共享状态任务避免阻塞。独立 Worker 每次新建状态。用 `Task.request("worker", "jobs.add", 41)` 指向返回函数的 jobs/add.lua，参数最多 15 个，参数和结果均为标量。协程页和原生异步事件都可用 await，普通原生监听器用 Task.launch(request, callback)。

## 页面宿主

nelua.json 的 minSdk 默认为 26，允许 26 到 targetSdk。targetSdk 默认为 34，支持 34 到 36。orientation 取 system、portrait 或 landscape，edgeToEdge 为布尔值。内置运行和独立 APK 的 Lite 使用平台 Activity，AndroidX 和 Material 使用 AppCompatActivity。内置运行始终使用 IDE 的目标 SDK 和已有系统权限。工程的 targetSdk 行为需用独立 APK 验证。

以下宿主请求可用 `await` 或双参数 `Task.launch` 启动。组合独立请求用 `Task.all`，不要直接传给 `Task.gather`。一般失败返回 nil 和原因。

- 路由在 nelua.json 声明 `"pages":{"detail":"study.detail"}`。父页 `local value, reason = await page.open("detail", 3)`，子页 `local n = await page.input()`，结束用 `await page.finish(n)`。传标量，不传 Table。重建后用 page.restored() 获取待取回的结果。
- 权限在 permissions 数组声明完整名称，再用 `await permission.request("android.permission.CAMERA")`。系统选择 `await file.pick("image/*")` 返回的 URI 用于本页 ui.image(id, uri) 或 `await file.read(uri)`。子页、授权、文件选择与保存、外部 Activity 共用一个等待位置。
- 仅原生页可用 `local code, reason, data = await page.external(intent)`。传真实 Android Intent，创建时复制，嵌套对象不保证深拷贝，参数错误抛 `LuaError`。这是一次性冷任务，`await` 或 `Task.launch(request, callback)` 才启动。不要混用手工请求码。暂停时暂存，取消等待不会关闭外部界面，重建后无法用 `page.restored()` 取回。
- 外部结果按 `code` 判断。非零 Android `resultCode` 原样返回（`RESULT_OK = -1`，保留自定义码），`reason` 为 nil，`data` 为真实 Intent 或 nil。失败返回 `nil, reason`：`RESULT_CANCELED` 对应 `cancelled`，冲突为 `busy`，`NEW_TASK`、`FORWARD_RESULT` 等不兼容标志为 `arguments`，无可用目标或缺少权限为 `unavailable`。结果不可信，不自动转发、读取 extras、持久化 URI 授权或登记给 `file.read`。选择文档用 `file.pick`。
- 资源 `await asset.read("data/title.txt")` 读取 assets/data/title.txt，和 file.read 一样限制为 256 KiB UTF-8 文本。store.put(key, value) 支持字符串、整数、布尔。store.get(key) 取不到值时检查第二返回值，store.remove(key) 删除。
- 网络端点在 nelua.json 声明 `"endpoints":{"index":"https://www.lua.org/ftp/"}`。用 `local body, reason, status, attempts = await http.get("index")`。失败先检查 reason。取消同名请求用 `await http.cancel("index")`。

## 依赖

- 文件开头写 `import "java.util.Date" as JDate`，需显式授权 trustedJava。使用宿主 java.bind 和 java.call 前核对目标签名。
- 页面与 Worker 可用 type、select、assert、error、tonumber、tostring、math、table、utf8 和 string.byte/char/find/format/gmatch/gsub/len/lower/match/pack/packsize/reverse/sub/unpack/upper。二进制格式最多 4096 字节，单次打包输出或解包读取最多 1 MiB。string.len 计字节，utf8.len 计码点。不要假设存在 io、os、debug、load、string.dump 或外部包。
- 先做预览及工程检查。不要假设所有语法均可直接编译成 JVM Class。
