# NeLua 的 Android 页面开发方式

[研发索引](README.md) · [开发顺序](../DEVELOPMENT_ROADMAP.md#当前工作顺序) · [首版条件](07-preview.md) · [当前可运行写法](../manual/language.md#原生-android-控件)

**原生页面使用同步入口和可挂起事件。** 以熟悉 AndroLua 的开发者能否沿用 Android 知识为标准。用户应能查 Android 文档、构造控件、持有真实对象、绑定事件，并在等待网络时继续操作界面。保留 NeLua 前端、VM、现代语法、单包 IDE 和三档 Runtime。Legacy 77 继续封存。

新建工程先读[原生页面入口](../manual/language.md#原生页面入口)。维护宿主时按场景查[系统返回](#注册与消费)、[菜单](#菜单与工具栏事件)、[外部结果](#通用外部-activity-结果)、[L4 属性与监听器](10-host-interop.md#l4-与-c1-接续边界)、[L5 组合与取消](04-async.md#原生页面的-taskgather)。

**设计与现状分开。** [原生开发入口收整](26-native-ui.md)保留本页已交付接口。`LuaDrawable`、`screen.state`、`screen.bind` 仍为计划。静态布局预览不运行用户代码。

## C1 返回与宿主转发

**2026-12-24 原生页返回。** [ProbeL4](../../tests/runtime/pipeline/ProbeL4/main.lua) 选择行后隐藏列表，第一次返回清除选择和旧监听器，再次返回执行宿主默认行为。列表和详情共用一个 Activity。工程子页 `page.open` 的结果协议独立。见[用户写法](../manual/language.md#原生页面的系统返回)和[验证范围](06-validation.md#c1-原生页返回)。

### 当前宿主路径

三档内置运行已定向验收[返回](06-validation.md#c1-原生页返回)、[菜单](06-validation.md#c1-菜单与工具栏)和[外部结果](06-validation.md#c1-外部-activity-结果)。这三项的独立模板只验构建与 DEX；下表列出源码入口。

| 场景 | Activity 与控制器 | 接入时要核对 |
| --- | --- | --- |
| IDE 内置 Lite | [RunActivity](../../runtime/runner-shared/src/main/java/com/nekolaska/runner/RunActivity.java) 继承 [LuaScreenActivity](../../runtime/host/src/android/java/com/nekolaska/ui/LuaScreenActivity.java)，根页使用 [RunPage](../../runtime/runner-shared/src/main/java/com/nekolaska/runner/RunPage.java) | 保留 IDE 的启动、输出、错误回传和运行会话释放；子页走 [ProjectPageActivity](../../runtime/host/src/android/java/com/nekolaska/ui/ProjectPageActivity.java) |
| IDE 内置 AndroidX / Material | [SupportRunActivity](../../runtime/runner/src/main/java/com/nekolaska/embedded/SupportRunActivity.java) 独立转发生命周期，按会话选择根页或子页控制器 | 只改 `LuaScreenActivity` 会漏掉此入口。核对主题、子页及系统默认返回 |
| 独立应用 | `LuaScreenActivity` 使用 [平台基类](../../runtime/host/src/android/java/com/nekolaska/platform/PageActivityBase.java) 或 [支持库基类](../../apps/runtime-template/src/support/java/com/nekolaska/platform/PageActivityBase.java) | 保留 Lite 与支持库的依赖边界；独立包启动时不依赖 IDE 进程 |

共同入口是 [PageController](../../runtime/host/src/android/java/com/nekolaska/ui/PageController.java)。[PageSession](../../runtime/host/src/android/java/com/nekolaska/ui/PageSession.java) 管理一次 Activity 的资源和关闭顺序。原生页由 [OwnerLuaPage](../../runtime/host/src/main/java/com/nekolaska/host/OwnerLuaPage.java) 在所属线程进入同一个 Globals，嵌套调用共享指令预算。`hook` 取首值，生命周期通知仍丢弃结果。

### 注册与消费

1. **注册。** [PageController](../../runtime/host/src/android/java/com/nekolaska/ui/PageController.java) 在同步入口完成且页面恢复交互后检查全局 `onBackPressed`。启动未完成、协程页、未注册的原生页沿用原宿主路径。初始化时定义函数，点击只改变状态。每次分派重新读当前全局，首次注册检查以后才赋值的函数不能保证立即生效。
2. **分派。** 每个交互期创建独立的 [PageBack](../../runtime/host/src/main/java/com/nekolaska/ui/PageBack.java)。Lite 在 API 33 起接系统 dispatcher，旧入口和显式返回调用共用同一分派。支持库两条路径共用 [SupportPageBack](../../runtime/host/src/androidx/java/com/nekolaska/platform/SupportPageBack.java)，回退期间暂时禁用自己的回调并继续原分派链。保留宿主默认栈行为，不强制用 `finish` 替代。
3. **结果。** 无参同步调用只接受首值布尔 `true` 消费。`false`、nil、无值或解绑交还宿主。非法首值、运行时异步处理器和抛错由页面报告后回退。直接声明带参数或异步的全局回调会在编译时提示。已有局部函数、表成员不会被注册。
4. **隔离。** 重入不再交付。回调结束后重新检查 Activity 和注册身份；关闭或脱离交互时不再执行默认返回。暂停和销毁时移除注册，恢复时重新检查，旧回调不能作用于新页面。返回不占用请求槽，也不等待异步任务。指令预算沿用同步入口，阻塞 Java 调用仍不能被抢占。

### 菜单与工具栏事件

[PageMenu](../../runtime/host/src/main/java/com/nekolaska/ui/PageMenu.java) 为一页选择一个菜单来源。初始化时定义同步全局 `onCreateOptionsMenu(menu)` 和 `onOptionsItemSelected(item)`，各一个固定参数，名称自选。创建通知只填充传入的对象；选择事件按首值布尔 `true` 消费，错误由当前页面报告。两者都沿用 `OwnerLuaPage.enter` 的线程、Globals 和预算，创建和选择期间的嵌套菜单事件不会重入。见[用户示例](../manual/language.md#原生页面的选项菜单)。

- **页面工具栏。** [PageEnvironment](../../runtime/host/src/android/java/com/nekolaska/ui/PageEnvironment.java) 在把 `screen.show` 的工具栏交给 Lua 之前设置默认菜单监听器。首次交互时填充一次，暂停恢复不重复追加。显式赋值 `bar.onMenuItemClick` 可以替换监听器。Lite 使用平台 Toolbar；[支持库适配器](../../runtime/host/src/androidx/java/com/nekolaska/ui/SupportToolbarMenu.java) 同时处理 AppCompat 和 Material。没有将内容工具栏注册为 Activity ActionBar。
- **导航。** `back=true` 的导航按钮通过本页 `PageBack` 调用 `onBackPressed()`，未消费时继续原来的 `finish()`。系统返回的默认动作仍由系统决定。布局中自行创建的工具栏保留原生监听器写法。
- **Activity 菜单。** 没有自带工具栏时，首次交互请求刷新选项菜单；在暂停时错过创建通知，恢复后重新请求。`LuaScreenActivity` 和 `SupportRunActivity` 都先保留父类创建结果，未消费的选择继续交给父类处理。系统重建时重新填充传入的菜单，不跨页面缓存 Menu 或 MenuItem。无操作栏主题下不能保证有可见入口。

### 通用外部 Activity 结果

[用户示例](../manual/language.md#原生页面的外部-activity-结果)使用 `page.external(intent)`。仅可信同步 Android 页安装 [ExternalRequest](../../runtime/host/src/main/java/com/nekolaska/host/ExternalRequest.java)，复用已有 `page` 表。创建冷任务时用 `Intent` 复制构造器取得启动参数，嵌套对象不承诺深拷贝。请求带当前页令牌，普通字符串键请求不能构造这个载荷。`await` 与 `Task.launch(request, callback)` 使用同一套调度、取消与交付。无需用户分配请求码，也不安装全局 `onActivityResult`。

[PageRequests](../../runtime/host/src/main/java/com/nekolaska/ui/PageRequests.java) 按页管理子页、文档、权限、导出和外部 Activity 共用的一个结果槽，[PageResults](../../runtime/host/src/main/java/com/nekolaska/ui/PageResults.java) 分配递增请求码。主线程启动失败释放槽位。`PageController.onActivityResult` 先核对请求类型与编号，取消时丢弃返回数据；非零结果原样交付 `code, nil, data`。暂停期间只暂存在本页，恢复交互再交付。结果包装器通过弱引用核对原 Globals，不能在新页面解包。关闭、取消和超时会断开原等待，不主动结束外部应用。

外部 Intent 只在有效页面中交给可信 Lua，宿主不解析 extras、转发 Intent、持久化 URI 权限或扩展 `file.read` 的选择记录。重建只延续请求码游标及原有子页标量协议，不恢复外部结果、URI、回调或执行栈。`file.pick` 与 `file.save` 的专用授权流程不变。

## 原生异步事件的验收约定

**已有原生异步事件。** 熟悉 Android 的开发者直接持有 View、绑定事件、等待结果、更新同一对象。普通函数和显式异步函数可以在同一页面共存。无返回值的原生点击事件可挂起。长按、绘制和任意 Java 同步调用栈不能挂起。

```lua
-- 原生页面，button 为当前页真实控件
button.onClick = async function(v)
    v.text = "等待中"
    await Task.delay(1000)
    v.text = "完成"
end
```

| 决策 | 验收要求 |
| --- | --- |
| 事件负责启动 | 显式 `async` 绑定到受支持的 `void` 监听器时，每次触发由页面启动一次任务。普通函数返回任务不自动等待。需要立即返回布尔值的长按保留同步，绑定异步实现时给出清晰错误 |
| 等待释放主线程 | 等待期间另一按钮可以响应。记录挂起前、恢复后及实际 View 写入的线程和对象身份。禁止主线程等待 Lua 工作线程，再由工作线程等主线程 |
| 结果只交付一次 | 覆盖即时回复、排队回复、重复回复、嵌套触发、超时和取消。即时回复不能在原 Java 调用栈中重入 Lua；宿主异常能定位等待行，普通错误返回值保留原约定 |
| 生命周期归页面 | 暂停时暂存结果，恢复交互后交付；销毁时取消、释放监听器和捕获引用。旋转、新页面和进程重建不能复用旧闭包。区分可恢复的输入或结果与不可恢复的执行栈 |
| 保持任务语义 | 普通 `async` 调用仍创建冷的一次性任务，`await` 保留多返回值及尾部 nil。验证异常与 `try/catch/finally`、`defer` 的清理顺序，取消沿用关闭语义。后台计算仍走 `Task.background` 或 Worker |

**实现路径。** [Java 事件桥](../../runtime/core/src/main/java/com/nekolaska/runtime/PageJavaContext.java) 只在启用请求的原生页接入异步分派。每次点击由 [OwnerEvent](../../runtime/host/src/main/java/com/nekolaska/host/OwnerEvent.java) 保存 Lua 调用栈。请求由 [OwnerRequests](../../runtime/host/src/main/java/com/nekolaska/host/OwnerRequests.java) 在后台注册，恢复时沿用页面消息队列和生命周期检查。原生页用到的 VM 栈不启动协程线程，不复制 Activity 或 View。

**复现。** [Probe27](../../tests/runtime/pipeline/Probe27/main.lua) 连续触发两次延时，中间点击 Ping，再长按 Ping。延时期间打开文档选择器，取消后再选一份 UTF-8 文本。分别检查选择和读取、正常旋转及导致 Activity 实际重建的配置变化。内置运行和独立 APK 用同一工程；日志标签 `NeLuaC1` 只记录事件、字节数、主线程和对象身份。

## 原生开发的边界

- `trustedJava` 管理工程信任，`experimentalSyncUi` 描述现有主线程入口。统一开发写法的目标不授予新权限。Lite、AndroidX、Material 决定依赖范围，编译后端独立选择。
- 新控件优先用原生构造器、属性、方法和监听器。[SeekBar](../../tests/runtime/pipeline/Probe28/main.lua) 已在内置运行与独立 APK 上验证。多方法接口按抽象方法名填写监听器表。原生页的 `slider.onSeekBarChange = listener`、显式 setter 和赋 nil 解绑共用代理所有权。
- `loadlayout` 接受[显式导入的控件类](../manual/language.md#用原生控件类声明布局)，按 ID 返回真实 View。字符串布局保留旧行为。动态添加的对象不自动加入 ID 表，未知类或动态表达式保留源码和定位入口。
- 基础库按迁移样例中的实际缺口核对 [应用库](../../runtime/core/src/main/java/org/luajvm/lib/ApplicationLibraries.java)、[名称表](../../language/frontend/src/main/kotlin/com/nekolaska/language/ApplicationNames.kt)、[编译器绑定](../../compiler/application/src/main/kotlin/com/nekolaska/compiler/CompilerInput.kt)和补全。先验证文本处理、错误处理、元表等需求，不从完整 VM 的符号表推断应用能力。

## Class 布局的维护边界

第六批已将五种新建模板及详情页全部切换至 Class 表首。三档共享模板按词法位置替换控件导入和表首，不改写应用名或字符串内容。原布局工具代码与共享类型统一位于 `com.nekolaska.layout`，Legacy 外部入口 `com.androlua.LuaLayout` 名称不变。Sora 和布局助手的扩展成员建议共用 [LayoutMembers](../../ide/editor/src/main/java/com/nekolaska/editor/LayoutMembers.kt)，不对要求同步布尔返回的监听器插入异步实现。

1. [LayoutClass](../../core/host-contract/src/main/java/com/nekolaska/layout/LayoutClass.java) 记录二进制类名与基础控件类别，供校验、预览和提示使用。类别只表示属性和子项规则。布局参数属于父容器，LinearLayout 的方向不改变类身份。
2. [NativeLayout](../../runtime/host/src/main/java/com/nekolaska/ui/NativeLayout.java) 在同步页面内核对权限、加载器、继承关系与构造器，生成实际 View。布局状态不持有 Lua 回调，事件索引只用于本次构建。先完成视图树和普通属性，再安装事件。异步事件沿用 OwnerEvent。
3. [LayoutImports](../../ide/editor/src/main/java/com/nekolaska/editor/LayoutImports.kt) 只解析可以确定的导入和别名。预览按工程草稿选择主题，仅可从 IDE 自有类加载器构造已知控件，不执行扩展 setter 或事件。可导入的 Java 类、可运行的布局类、可静态预览的类范围不同。
4. 补充已知控件时，核对 RuntimeProfile、LayoutClass、渲染器与 Sora 的一致性。测试至少包含低档位拒绝、别名、真实 Java 类型、原字符串布局和事件不执行。计数器新建路径覆盖三档，改底包不自动改写已存在的源码。

## 同一个按钮，两种写法

第十九批已验证的写法。可信工程启用 `trustedJava`，Lite 即可运行。

```lua
return function()
    ui.render({"Column", id="page"})
    ui.nativeView("page", "ok", "android.widget.Button")
    ui.text("ok", "确定")
    ui.click("ok", function() ui.text("ok", "已点击") end)
end
```

原生 Android 模板使用同步页面。这里的 `activity` 表示当前页面的宿主，`button` 与点击参数 `v` 指向同一个 Android 对象。

```lua
import "android.widget.Button"

local button = Button(activity)
button.text = "确定"
button.onClick = function(v) v.text = "已点击" end
activity.setContentView(button)
```

控件 ID 只写入传给 loadlayout 的页面表。单类导入与别名延续现有规则，局部同名变量优先。原生页也可以使用标准构造器、显式 setter 和 `setOnClickListener`。

## 页面宿主与窗口

Lite 使用平台 Activity。AndroidX 和 Material 在创建页之前由清单选择对应的 DayNight 无操作栏主题，主页面和子页面都使用 AppCompatActivity。独立应用按构建档位选择基类，IDE 按本次运行快照选择未导出的入口，子页面沿用原档位。生命周期、编译和回传共用 PageController。旧伴随 Runner 保持平台 Activity。

Android 15 及以上系统运行 targetSdk 至少为 35 的应用时，宿主按强制边到边处理。系统栏图标根据页面背景调整，显式调用 window.lightStatusBar 优先。系统强制策略取决于已安装 APK 的目标版本。若工程目标版本更高，内置预览会主动开启相应的边到边布局，其他系统行为仍遵从 IDE 自身目标版本。

每个 Activity 持有一个 [PageSession](../../runtime/host/src/android/java/com/nekolaska/ui/PageSession.java)。销毁时先执行页面回调，再释放窗口监听和控件。可信同步页可用下列写法。

```lua
local layout = require("res.layout.main")
local views, bar = screen.show(layout)
screen.title("资料")
views.name.setTextColor(theme.color("onSurface"))
```

示例要求布局声明名为 name 的文本控件。工具栏是页面内容的一部分，子页默认有返回按钮，需交付结果时调用 page.finish。自带工具栏的页面用 `screen.show { layout = layout, toolbar = false }`，或保留手动 loadlayout 和 setContentView，在根控件上调用 `window.applyInsets(root)`。每页只选一次挂载方式。安全区域按物理像素计算，避免重复叠加父层和系统已留出的空白。API 26 至 29 的键盘可见性由底部差值估算。

工程设置写入 nelua.json。minSdk 默认 26，范围从 26 到 targetSdk。targetSdk 默认 34，可选 34 到 36。orientation 可取 system、portrait、landscape，默认 system。edgeToEdge 默认 false，系统仍可能强制边到边。打包器修改两个页面的方向及应用 SDK，回读清单和权限。窗口策略由宿主读取工程配置。内置运行受 IDE 自身目标 SDK 与已声明权限限制，不随工程切换进程的目标 SDK，也不会为工程自动扩张 IDE 权限。

## 同步页面实验

工程显式开启 `experimentalSyncUi` 与 `trustedJava` 时，Activity 在主线程创建独立的 [OwnerLuaPage](../../runtime/host/src/main/java/com/nekolaska/host/OwnerLuaPage.java)。页面入口通过 require 初始化。无返回、nil 与 true 都表示顶层初始化完毕。返回普通函数则按旧约定调用一次。其他值作为入口会报错。普通模块的 require 行为不变。默认协程页继续使用异步任务宿主。

- 页面独占状态。外部回调只在所属线程进入，同页嵌套调用共用指令预算。跨页或跨线程调用拒绝执行，不阻塞等待。销毁后释放代理，迟到的 UI void 事件忽略，boolean 返回 false。
- 嵌套异常向调用方传播。最外层 UI void 和 boolean 回调出错时向宿主报告，boolean 返回 false。严格代理仍抛出异常。Java 对象用底层引用匹配 Lua 表键。
- 页面入口、生命周期钩子、返回、菜单和双参数 `Task.launch` 的回调均同步。普通监听器可启动[宿主请求](04-async.md#页面请求回调)或[异步函数组](04-async.md#整组超时与主动取消)，回调在页面可交互时进入主线程。`await` 只用于可恢复的异步事件、组内子函数及其异步调用链。
- 原生页拒绝非空 `jvmModules`，自动编译仅接受[有界子集](16-execution.md#当前差距)。最外层执行约 104 万条 VM 指令的预算用于防止死循环，不能保证帧耗时，也无法中断阻塞 Java 调用。

## 哪些能力还缺失

| 任务 | 当前能力 | 剩余工作 |
| --- | --- | --- |
| 打开页面 | 同步页面支持顶层脚本和返回函数两种入口，普通 require 不调用导出函数 | 已有 [onResume、onPause、onDestroy](../manual/language.md#原生页面入口)，需复核旋转和进程重建 |
| 使用 Activity | 同步页面有 activity，默认协程页授权后可用 ui.activity() | 不能在切页后复用旧 Activity。关闭后已传出的 Java 引用无法撤回 |
| 创建控件 | 同步页面可直接构造控件，默认页保留 ui.nativeView | 扩大真实工程中的类与方法可用性验证 |
| 加载布局 | loadlayout 返回真实根，ui.inflate 保持原方法表和快照语义 | 验证复杂布局、动态资源与主题重建 |
| 原生绘制 | 现有 `ui.drawable`；[单一 onDraw 实验](10-host-interop.md#受控子类首个验证场景)已做内置对照 | 先补兼容绘制入口；通用继承和独立安装另验 |
| 处理事件 | 原生页支持同步长按、异步点击、按接口方法名绑定的事件表及属性提示 | 继续核对其他接口的默认方法与返回值约束 |
| 等待结果 | 两种页面用 `Task.all` 合并宿主请求。原生页另有 `Task.gather`、整组超时与句柄取消 | 进程死亡后的业务恢复、通用任务作用域尚未交付 |
| 系统交互 | 已接入返回、菜单与外部 Activity 结果 | 文件分享、跨应用授权和更完整的生命周期转发见 [C1 剩余项](../DEVELOPMENT_ROADMAP.md#原生应用接续与暂缓项) |
| 编辑与迁移 | 可提示 Java 方法、布局 ID 和常见属性，按工程配置区分入口；中文输入法已由用户验证 | 补真实工程的迁移报告、配置纠错、运行和打包记录 |

## 先证明代码在哪里执行

现有 [LuaPage](../../runtime/host/src/main/java/com/nekolaska/host/LuaPage.java) 管理页面状态和任务。[LuaThread](../../runtime/core/src/main/java/org/luajvm/core/LuaThread.java) 在挂起和恢复之间有条件等待，[Android 线程实现](../../runtime/android/src/main/java/org/luajvm/android/runtime/AndroidCoroutineThreads.java) 会启动平台线程。把任务提交或 resume 移到主线程，不能据此推断 Lua 函数体、Java setter 和回调也在主线程运行。

原生事件直接进入 VM，挂起时返回 Java，不把 UI 线程交给 `lua_resume`。事件、回调请求、组根和子任务共享[页面名额](04-async.md#原生页面的-taskgather)。等待中的父栈仍占页面名额，只有实际宿主请求占执行槽。

| 验证场景 | 需要观察的结果 |
| --- | --- |
| 启动、点击、长按、嵌套 Java 调用 | 分别记录 Lua 函数体、构造器、回调和实际 View 操作的线程。对象身份一致，长按的 true 与 false 均准确返回，异常能定位源码 |
| 请求挂起、即时回复、失败、取消 | 等待期间第二次点击仍有响应。恢复回到原页面，捕获变量、Table、Java 引用和多返回值不丢失。同一请求只交付一次 |
| 切页、旋转、销毁、系统重建 | 旧监听器解绑，迟到结果不能触达新页面。独立 Worker 仍不接收 View、闭包或页面状态 |
| 慢脚本与阻塞 Java | 对照记录首帧、输入响应、最长主线程占用、活跃线程、峰值内存和取消延迟。区分可中断 Lua 与无法抢占的 Java 调用，网络、文件和重计算留在后台 |

## 如何判断方向正确

先复用 Legacy 表单完成取值、校验、聚焦和提交，再用联网列表检验加载、取消和重试。对照[旧版开发流程](13-ide-inventory.md#第十七批后复核)记录需要重写的调用、额外配置以及用户查找 API 的次数。内置运行和导出应用都要能复现。通过按钮样例只代表该调用路径成立，不能据此宣称旧工程可直接运行。

继续维护现有 `ui.*` 和返回函数入口。旧项目只能在副本上迁移，不自动开启 Java 权限，不以加载旧 VM 兜底。任意类重写、全量旧语法兼容、第三方 AAR 解析、Agent/MCP、完整 JVM 静态编译不阻塞本次执行模型验证。
