# 从 Legacy LuaActivity 迁移到 NeLua

先在[工程副本](phone-project.md)上迁移。新版的 `activity` 是当前 Android 页面，旧宿主给 LuaActivity 添加的工具方法不会随之出现。下表按用途区分可以直接调用的 Android 方法、新版标准库、迁移适配和暂缺能力。

## 先让一个页面运行

选择任一内置模板。只有确认可信且同时启用 `trustedJava` 和 `experimentalSyncUi` 的页面才提供全局 `activity` 和 `loadlayout`。只开 Java 访问仍可能在协程页面，不能直接操作真实 View。

```lua
import "android.widget.LinearLayout"
import "android.widget.TextView"
import "android.widget.Button"

local views = {}
local root = loadlayout({
    LinearLayout, orientation="vertical", padding=16,
    {TextView, id="status", text="准备好了"},
    {Button, id="start", text="开始"}
}, views)
activity.setContentView(root)

views.start.onClick = async function(v)
    v.enabled = false
    defer do v.enabled = true end
    await Task.delay(300)
    views.status.text = "完成"
end
```

用局部表收集控件，不依赖全局 ID。点击可以等待，长按返回值和 Canvas 绘制仍要同步完成。已有协程页面可继续使用 `ui.render` 和 `ui.inflate`，后者返回操作句柄。详见[原生页面入口](language.md#原生页面入口)。

## 页面、事件与 Android 方法

| Legacy 写法 | 新版做法 | 范围 |
| --- | --- | --- |
| `activity`、`this`、`getContext()` | 原生页直接使用 `activity` 作为 Context。不提供 `this` 别名 | Android |
| `setTitle`、`setContentView(View)`、`finish()` | 直接调用同名 Android 方法。协程页用 `ui.setTitle`、`ui.render`、`ui.finish` | Android / 页面库 |
| `setContentView(table)`、旧 `loadlayout` | 按[控件属性表](layout-reference.md)改写布局，再调用 `loadlayout(layout, views)`。旧类对象、属性和 XML 不自动转换 | 新布局 |
| `getDecorView`、`getRootView`、`getWidth/Height` | `activity.getWindow().getDecorView()` 取窗口根视图。内容根保留上例的 root，布局完成后读取目标 View 的尺寸，不能把初始 0 当成屏幕宽高 | Android |
| `dpToPx`、`spToPx` | 布局优先填写带单位的尺寸。直接写 Android 代码时用 `activity.getResources().getDisplayMetrics()` 配合 `android.util.TypedValue.applyDimension` | Android |
| `showToast`、`sendMsg`、`printf` | 给用户的提示用 `ui.toast(text)`，调试用 `print(string.format(...))`。IDE 输出面板不随独立应用发布 | 页面库 |
| `onCreate`、`onResume`、`onPause`、`onDestroy` | 初始化移到原生页顶层。后三个保留为无参全局同步函数，销毁阶段不要启动任务 | 生命周期 |
| `onBackPressed`、在 `onKeyDown` 中判断返回键 | 原生页初始化时在顶层定义无参全局同步函数 `function onBackPressed()`。仅首值为布尔 `true` 时消费。自带工具栏的 `back=true` 按钮也先调用它，未消费时仍执行 `finish()` | [系统返回](language.md#原生页面的系统返回) |
| `onCreateOptionsMenu`、`onOptionsItemSelected` | 原生页初始化时在顶层定义全局同步函数 `function onCreateOptionsMenu(menu)` 和 `function onOptionsItemSelected(item)`，均不能挂起。创建时用 `menu:add(0,101,0,"Refresh")`，返回值忽略；选择时用 `item:getItemId()` 判断，首值为布尔 `true` 才消费，`false`、`nil` 或无返回值走默认处理。抛错或选择首值类型错误时上报并回退 | [选项菜单](language.md#原生页面的选项菜单) |
| `newActivity`、`result`、`onResult` | 在 `nelua.json` 声明 pages 路由。父页 `await page.open("detail", value)`，子页 `await page.input()` 和 `await page.finish(result)`。重建后查 `page.restored()` | 标准库 |
| `startActivityForResult`、`onActivityResult` | 原生页传入真实 Android Intent，用 `local code, reason, data = await page.external(intent)`，同步入口用 `Task.launch(page.external(intent), callback)`。不要混用手工请求码。外部结果不随页面重建恢复，读取文档用 `file.pick` | [外部 Activity 结果](language.md#原生页面的外部-activity-结果) |
| `checkPermission`、`permissionLauncher`、`onRequestPermissionsResult` | 工程声明后 `await permission.request("android.permission.CAMERA")`。支持项和拒绝原因见[页面请求](language.md#页面请求) | 标准库 |

页面路由只传字符串、布尔、数字或 nil，不能直接传旧参数数组、Table 或 Java 对象。表中 `await` 需放在可挂起上下文；原生页普通回调也可用 `Task.launch(request, callback)`。窗口跳转动画、`newDocument`、`finish(boolean)`、`resultLauncher` 和任意 Intent 结果没有对应路由参数。

`page.open` 只等待工程内声明的子页。同页列表切换到详情时，可在 `onBackPressed` 中恢复列表并返回 `true`。不要在回调里再次触发系统返回。首值类型错误、使用 `async` 或抛出异常时，宿主报告错误后执行默认返回；重入或页面已关闭时不会重复执行。

菜单优先使用 `screen.show` 自带工具栏，页面首次可交互时创建一次。没有自带工具栏时走 Activity 选项菜单，系统可能重建菜单，`NoActionBar` 下不保证入口可见。自定义工具栏需手动绑定；显式替换 `onMenuItemClick` 后自行处理点击。

`page.external` 的结果只交给发起请求的任务，宿主不会调用 Lua 全局函数 `onActivityResult`。**其他暂缺的宿主转发**包括全局按键与触摸、ActionMode、`onStart/onStop`、配置及夜间模式变化、版本变化、广播、`onActivityReenter` 和 `onError`。单个 View 用原生监听器，局部错误用 `try/catch/finally`。旧版 `setFragment`、Lua Service 的启动绑定、广播注册和 `regGc` 也没有同签名助手。

## 后台、网络与数据

| Legacy 写法 | 新版做法 | 范围 |
| --- | --- | --- |
| `xTask(work, callback)` | 可沿用。也支持 `xTask {task=work, callback=callback}`，表形式只传首个结果。工作函数用 return 交付，回调在原页面运行 | 迁移适配 |
| `task`、`thread`、`call` | 后台计算用 `Task.background(work, callback)`，模块计算用 `Task.request("worker", "jobs.add", 41)`。旧线程对象及跨状态全局调用需改写 | 标准库 |
| 协程页需要旧式调用形状 | `local task, xTask = Task.compat("page")`。两段都在页面协程运行，会遮蔽全局后台 xTask，不适合重计算 | 迁移适配 |
| `delay`、`timer` | `await Task.delay(ms)` 等待一次。需要重复执行时由任务控制循环，用 `Task.cancel(handle)` 取消。没有旧 Timer 对象 | 标准库 |
| `Http`、`http`、`okHttp`、`okhttp` | 在 endpoints 配置 HTTPS 地址，`local body, reason, code, attempts = await http.get("index")`。先判断 body。取消用 `http.cancel("index")` 请求 | 部分替代 |
| `getSharedData`、`setSharedData` | `await store.get(key)`、`await store.put(key, value)`、`await store.remove(key)`。写入字符串、整数或布尔值；不会接管旧应用数据 | 标准库 |
| `getGlobalData`、`getLuaState`、`runFunc`、`set` | 页内用局部变量与函数，模块用返回表。跨页用参数、结果或 store，不共享 Lua 状态 | 需改写 |
| `json.decode/encode` | 直接使用 json，空数组与 null 见[JSON 与文本导出](language.md#json-与文本导出) | 标准库 |
| `ext.pack/unpack/packsize` | 按格式改用 `string.pack`、`string.unpack`、`string.packsize`，详见[二进制数据](language.md#二进制数据)。`table.pack` 仅收集参数 | 标准库 |

[后台任务](language.md#后台计算)复制捕获的数据，不能通过修改副本更新页面，也不能捕获 View、Java 对象或带元表的表。独立 Worker 不继承页面全局。带参数 GET、POST 和指定请求头见[提交数据](language.md#提交数据与查询参数)。不接受任意 URL 或文件上传下载。

## 文件、资源和工具

| Legacy 写法 | 新版做法 | 范围 |
| --- | --- | --- |
| `getLuaDir/Path`、`findFile`、`findResource`、`checkResource` | 静态 Lua 模块用 `require("tools.format")`。随包文本放 assets，`await asset.read("help.txt")`。独立 APK 不承诺存在原工程目录 | 需改写 |
| `saf`、`file.read/readall`、存储权限助手 | `local uri, reason = await file.pick("text/plain")`，成功后 `await file.read(uri)`。只读本页选中的文档，UTF-8 文本上限 256 KiB。不要把 URI 转为磁盘路径 | 部分替代 |
| `file.write/save`、`saf.createDocument` | 用 `await file.save("notes.txt", text)` 打开系统另存位置，限 UTF-8 文本 | 部分替代 |
| 二进制读写、列目录、改名、`getLuaExtDir/Path`、`setLuaExtDir`、`getMediaDir` | [appfile](language.md#应用私有文件) 支持私有文本和二进制读写、列目录、删除。无公共路径和改名助手 | 部分替代 |
| `getUriForFile/Path`、`getPathFromUri`、`openFile`、`shareFile`、`startPackage`、`installApk` | 没有对应助手。IDE 导出和安装能力不注入用户应用 | 暂缺 |
| `R`、旧 `res`、`loadXmlView` | 新[工程资源](language.md#工程资源)支持 `res.string`、`res.color`、`res.dimen` 和 `res.drawable`。布局是 Lua 模块，旧 Android 资源 ID、字体、复数和 XML 不自动迁移 | 部分替代 |
| `getImageLoader`、`syncLoadBitmap/Drawable`、`loadBitmap`、`loadImage`、渐变换图 | 布局 Image / PhotoView 用 `ui.image(id, path)` 换图。自行创建的 ImageView 不会自动注册到布局中；无通用 Bitmap 回调替代 | 部分替代 |
| `LuaDrawable`、`themeUtil`、`dynamicColor`、`harmonizeColor`、`getFilter`、`isColorLight`、`isNightMode` | 原生页用 `ui.drawable` 和 `ui.themeColor("outline")`，见[绘制与主题](language.md#原生绘制与主题取色)。旧调色算法和滤镜没有一一对应的接口 | 部分替代 |
| `android.*` 包对象、通配符 import | 文件开头逐类导入，可用 `import "java.util.Date" as JDate`。需要 Java 授权及对应 Runtime 提供该类 | 新语法 |

`loadDex`、`getClassLoaders`、`doFile`、`dumpFile` 和动态脚本加载不属于新工程运行接口。把代码改成工程源码模块，依赖由工程编译处理。旧 `lazy`、`measureTime`、`getVersionName`、`showLogs`、`setDebug`、`sendError`、`setAllowThread` 无同名全局或助手。

核对入口见旧版 [LuaActivity](../../legacy/app/src/main/java/com/androlua/LuaActivity.kt)、新版 [LuaScreenActivity](../../runtime/host/src/android/java/com/nekolaska/ui/LuaScreenActivity.java)、[LuaUi](../../runtime/host/src/android/java/com/nekolaska/ui/LuaUi.java) 和 [TaskApi](../../language/frontend/src/main/kotlin/com/nekolaska/language/TaskApi.kt)。
