# 受管 Lua 任务宿主

[原生页面事件](#原生页面事件) · [Java 桥与属性](../../docs/language-runtime/10-host-interop.md#l4-与-c1-接续边界) · [协程与 Worker 调度](#调度与请求) · [Android 请求](#android-页面)

## 页面和独立 Worker

页面与 Worker 各自安装 [ApplicationText](../../runtime/core/src/main/java/org/luajvm/lib/ApplicationText.java)。可用 `tonumber`、`tostring` 及 `string.byte/char/find/match/len/lower/upper/sub`，索引按字节计算。字符串方法和本状态的 string 表共用实现。该入口不提供 dump、动态加载或系统 I/O。

| 所有者 | 生命周期和可见性 |
| --- | --- |
| [LuaRuntime](src/main/java/com/nekolaska/modules/LuaRuntime.java) | 应用级工厂，持有模块包和类加载器。创建者负责关闭每个页面和 Worker 宿主。 |
| [OwnerLuaPage](src/main/java/com/nekolaska/host/OwnerLuaPage.java) | 原生页面的同步入口与显式异步监听器共用一个 Globals。每段 Lua 在页面所属线程执行。 |
| [LuaPage](src/main/java/com/nekolaska/host/LuaPage.java) | 页面首次启动时初始化一个 Globals。每次 launch、call 或界面事件使用独立 LuaThread，同页共享闭包、Table 和已存入页面的 Java 对象包装。 |
| [LuaTaskHost](src/main/java/com/nekolaska/host/LuaTaskHost.java) | 每项独立工作新建 Globals，仅在该工作内保留状态，完成即关闭。需要后台隔离时显式提交脚本和标量数据。 |

同页任务串行进入 VM。一个任务在 await 让出后，其他任务能读写同一份状态。取消只结束该协程及请求，不撤销已发生的写入。页面需自行处理旧请求覆盖新数据的问题。启动脚本的结果回调可用于确认初始化已完成。

默认协程页的 `call` 按执行时的全局函数名调用，入参和返回值仅限标量。Java 接口回调通过 [PageJavaContext](../../runtime/core/src/main/java/com/nekolaska/runtime/PageJavaContext.java) 绑定到所属页面。外部 void 回调排队后才查找 Lua 函数及转换 Java 实参，不向调用方返回 Lua 值。参数数组仅做浅拷贝，UI 对象的操作仍需投递主线程。重复传入同一 Java 对象不保证 Lua 包装的引用相等，要共享同一包装应把它保存在页内。队列满时代理向错误处理器报告拒绝，此时错误处理器可能运行在事件提交线程。

关闭页面会先取消活动任务、释放请求和协程，再解绑 Java 代理并关闭 Globals。初始化异常时也会执行一次解绑，不隐式重试。回归见 [LuaPageTest](src/test/java/com/nekolaska/host/LuaPageTest.java)。

## 原生页面事件

[PageController](src/android/java/com/nekolaska/ui/PageController.java) 在 `OwnerLuaPage.startModule` 前启用请求。[PageSession](src/android/java/com/nekolaska/ui/PageSession.java) 关闭原生页时先让 `OwnerLuaPage` 清理任务、执行销毁钩子，再释放窗口与控件。内置支持库入口另有 Activity 转发，见[宿主路径](../../docs/language-runtime/15-android-pages.md#当前宿主路径)。

- [LuaAsync.Gather](src/main/java/com/nekolaska/host/LuaAsync.java) 接管同页 Lua 异步函数任务。`await group` 复用父事件，`Task.launch(group, callback)` 另占一个根名额，下一轮启动。两者都预留直接子任务名额，由 `OwnerRequests.drive` 迭代推进各自的 `OwnerEvent` 栈。页面最多 32 个在途名额；宿主请求批次另限 8 个活跃、24 个排队。
- [GroupDeadline](src/main/java/com/nekolaska/host/GroupDeadline.java) 从开组时计时。叶子请求向每个有时限的祖先组登记票据。计时线程只取消票据、投递通知。页面复核最外层已超时的组，先清理后代，再恢复等待者或交付同步回调。主动取消不回调。见[语义与限制](../../docs/language-runtime/04-async.md#整组超时与主动取消)、[计时反例](src/test/java/com/nekolaska/host/GroupDeadlineTest.java)和 [ProbeL5](../../tests/runtime/pipeline/ProbeL5/main.lua)。

仅可信同步页安装 [ExternalRequest](src/main/java/com/nekolaska/host/ExternalRequest.java)。`page.external(intent)` 使用请求快照和本页专属的临时结果，普通请求与 Worker 的标量边界不变。详见[外部结果归属](../../docs/language-runtime/15-android-pages.md#通用外部-activity-结果)。

[PageMenu](src/main/java/com/nekolaska/ui/PageMenu.java) 在自带工具栏和 Activity 之间选择菜单来源，创建通知与点击走同一页的同步入口。详见[菜单与工具栏事件](../../docs/language-runtime/15-android-pages.md#菜单与工具栏事件)。

原生页可在初始化时声明全局同步 `function onBackPressed()`。只有首值布尔 `true` 消费系统返回。[PageBack](src/main/java/com/nekolaska/ui/PageBack.java) 绑定一次交互期，防止重入和过期回调；[OwnerLuaPage](src/main/java/com/nekolaska/host/OwnerLuaPage.java) 负责同步执行与预算。默认动作、异常与支持库路径见[宿主转发](../../docs/language-runtime/15-android-pages.md#c1-返回与宿主转发)。

[OwnerRequests](src/main/java/com/nekolaska/host/OwnerRequests.java) 复用页面请求队列。宿主先启用请求，再安装页面代理。`post` 必须异步入队，Android 端由 `LuaUi.post` 和 `PageRequests.whenResumed` 在可交互时交付。普通监听器同步执行。显式异步的 void 监听器由页面启动；当前正在执行 Lua 时，新事件排到下一轮。需要立即返回值的长按和使用临时 Canvas 的绘制回调保持同步。已排队的事件固定触发时选中的函数，启动前复核代理是否仍有效。

[OwnerEvent](src/main/java/com/nekolaska/host/OwnerEvent.java) 持有独立的 VM 栈，不调用平台线程版 `lua_resume`。挂起时保留 VM 已记录的返回位置和结果个数，主线程回到消息循环。回复时用 `LuaCall.poscall` 交付值，再由 `LuaVM.execute` 接续；异步子函数和 `try` 的保护边界显式保存，不能跨任意 Java 调用栈挂起。关闭时先取消请求，再执行 `defer`、`finally`，最后调用页面销毁钩子并释放代理。每次进入均有指令预算，超限后只给事件清理有限的额外指令，不保证阻塞的 Java 代码能被中断。

复现见 [OwnerAsyncEventTest](../../compiler/vm/src/test/java/com/nekolaska/compiler/OwnerAsyncEventTest.java) 和 [Probe27](../../tests/runtime/pipeline/Probe27/main.lua)。

## 应用模块

在页面的异步函数中用 `local text, err = await Task.request("asset.read", "data/items.json")` 读取工程 `assets/` 下的 UTF-8 文本，最多 256 KiB。传相对路径，禁止隐藏路径、脚本、字节码和根目录的 `modules.list`、`nelua.manifest`、`nelua.json`。路径无效、读取失败、队列繁忙时 text 为 nil，err 分别为 `arguments`、`asset`、`busy`。读取按块检查取消，底层阻塞读取可能延迟退出。

[ModuleBundle](src/main/java/com/nekolaska/modules/ModuleBundle.java) 在后台一次性读取宿主列出的 UTF-8 资源。每个文件至多 128 KiB，总计 2 MiB、128 项。仅接受 ASCII 标识符分段的相对路径。`study/deck.lua` 和 `study/deck/init.lua` 都映射到 `study.deck`，同时存在时拒绝整个包。

LuaRuntime 为每页安装独立的 package.loaded。require 复用内核缓存、循环检测和失败回滚，唯一搜索器只读包内文本，不探测文件系统。模块顶层不可挂起。需要 await 的入口先返回函数，由调用者在 require 完成后执行。参见[卡片示例](../../samples/lua-cards/README.md)及[跨页面测试](src/test/java/com/nekolaska/modules/LuaRuntimeTest.java)。这里只接收受信任的应用代码，Java 反射对象不能当作安全沙箱。

## 预编译入口与控件

应用构建可用 [APPLICATION 前端](../../compiler/vm/README.md#应用模块编译) 先检查模块依赖。ModuleBundle.packaged 根据编译器生成的 modules.list 一次加载应用，校验路径、重复项、预算和 main 入口。ModuleBundle.compiled 接收与文本版一致的逻辑文件名，从受信任的应用资源读取对应 .luac，加载时仅允许二进制，不回退到文本。签名头只区分格式，不证明字节码可信。`LuaPage.startModule` 先同步 require，再把返回函数交给独立 LuaThread，因此页面初始化可以等待异步数据。不要加载下载的字节码。

[LuaUi](src/android/java/com/nekolaska/ui/LuaUi.java) 为页面提供控件命令。Lua 按名称创建容器、文字、按钮、进度条，设置尺寸、样式和布局权重，绑定 Lua 函数并挂载。控件保留在主线程。Java 代理将点击事件送回页面队列。关闭时先移除主线程消息和监听，再取消页面任务、断开外部服务。业务状态不应存放在控件适配器中。

[分页列表](../../samples/lua-cards/src/main/assets/catalog.lua) 在 list 后调用 `ui.pages(name, total, size, current, loadPage)`。当前项和点选序号从 1 开始，loadPage 接收从 0 开始的偏移。调用方先加载当前页，逐条 row 后用 commitRows(name, offset) 发布整页。失败时按原偏移重试，先验证整页再暂存行。组件按可见范围和相邻行补页，同时只等待一页，超过八页时淘汰范围外的缓存。小列表可直接 showRows。

## 可恢复 HTTP 请求

[HttpRequests](src/main/java/com/nekolaska/http/HttpRequests.java) 由页面持有，调用方提供固定的 HTTPS 地址映射。测试允许 127.0.0.1 明文。只做 GET，不跟随重定向。请求键由宿主分发，收到的文本只能作数据。

```lua
local body, reason, status, attempts = await("index")
if body then
    -- 读取内容
elseif reason == "cancelled" then
    -- 用户取消
else
    -- 保留页面状态并允许重试
end
```

- 成功返回严格 UTF-8 文本和 nil 原因。普通错误的正文为 nil，原因区分 http、network、timeout、too_large、invalid_text、busy、unknown、closed 和 cancelled。无状态码时为 0。应用可再把不合预期的内容映射为 format。
- 最多两个并发、六个排队，注册即开始 7 秒总时限。连接与读取各 2.5 秒，正文最多 256 KiB。暂时性 I/O 失败及没有 Retry-After 的 408、502、503、504 最多延迟 200 ms 后追加一次应用级尝试。TLS、协议、解码、超限和其他 HTTP 状态不主动重试。
- `cancel(key)` 结束同键的现有请求并唤醒等待者。任务清理或页面关闭则静默解除监听。到期、完成与取消只允许一个结果。流和连接在工作线程收尾，额外的断连工作在独立线程执行。关闭页面后再关闭请求服务，避免留下仍等待结果的 Lua 任务。
- 普通网络失败用 `Reply.success` 传递带原因的多返回值，`Reply.failure` 仍用于需要终止当前任务的异常。详见[回环测试](src/test/java/com/nekolaska/http/HttpRequestsTest.java)。

## 调度与请求

[LuaTaskHost](src/main/java/com/nekolaska/host/LuaTaskHost.java) 使用 [TaskScope](../../runtime/async/src/main/java/com/nekolaska/async/TaskScope.java) 控制准入、超时、取消和清理。每个页面或其他生命周期所有者创建一个宿主。`launch` 返回可取消的句柄，排队与活动容量均满时同步抛出 `RejectedExecutionException`。整体超时从提交入队开始，0 表示不设限。Lua 层的 [Task API](../../docs/language-runtime/04-async.md#页面任务和两个超时边界) 单独区分页面句柄、协程内等待和可捕获的请求超时。

独立 Worker 的每个已启动任务使用裸 Lua 状态，仅注入 `await`。请求键为一个文本字符串。以下脚本的第二次等待使用第一次的结果。

```lua
local key = await("next")
return await(key)
```

`Requests.register(key, reply)` 在协程已让出后才运行。它应立即启动非阻塞操作并返回清理动作。正常完成、失败、取消和超时均执行清理。任意线程都可以调用 `reply.success(...)` 或 `reply.failure(cause)`，只有首次回复生效。同步回复排入宿主队列，注册返回后才继续执行。任务失败直接终止并向宿主交付异常。

普通传值仅支持文本、布尔、整数、浮点和 nil。整数返回 Long，浮点返回 Double，nil 由 Object 数组中的 null 表示，尾 nil 仍占据位置。没有将表、函数、任意 Java 对象或二进制串跨线程传递的契约。

注册、清理与结果回调在宿主串行线程上执行。Android 调用方自行投递到主线程，并在更新前再次核对页面有效性。销毁时调用 `close()` 拒绝新任务并丢弃待交付结果。`close(afterCleanup)` 可在首次关闭时登记宿主清理完成回调。关闭是异步的，不能等待 UI 线程同步返回。

仅用于可信、可协作退出的任务。名额覆盖整个 Lua 协程生命周期，等待时不归还名额。不要让一个已挂起的任务只依赖同一满额宿主中排队的工作。超时从开始注册任务时起算，无法强制中断死循环或阻塞的注册函数。独立状态也不提供完整安全沙箱。

共享的 [HostProbe](src/probe/java/com/nekolaska/host/HostProbe.java) 固定样例应在非 UI 的测试线程执行。JUnit 使用同一份样例，另检验注册异常、超时、取消和结果类型边界。

## Android 页面

独立应用在清单中注册 [LuaApplication](src/android/java/com/nekolaska/ui/LuaApplication.java) 及 [LuaScreenActivity](src/android/java/com/nekolaska/ui/LuaScreenActivity.java) 子类。页面用 module 指定入口，routes 登记私有子页面，endpoints 登记请求地址。下表使用协程页的请求写法。`trustedJava` 只用于可信代码，直接 Java 调用不会自动切换线程。协程页用 `LuaUi` 投递控件更新；启用 `experimentalSyncUi` 与 `trustedJava` 的[原生页](../../docs/language-runtime/15-android-pages.md#同步页面实验)在主线程操作真实 View。

| Lua 请求 | 约定 |
| --- | --- |
| `await("page.open", route, value)` | 可省略输入。单页一次等待一个结果。子页 page.input 读取，page.finish 传回一个标量，文本最多 8192 个 UTF-16 单元。返回键产生 nil 和 cancelled。 |
| `await("page.restored")` | 重建后取走一次已到达但没有原等待者的子页结果。成功返回标量，取消或失败返回 nil 和 cancelled 或 failed。没有结果时返回 nil。不会恢复销毁前的栈。 |
| `await("http.get", name)` | 按登记名返回正文、原因、状态码和尝试次数。http.cancel 按名取消，销毁页面时关闭请求。 |
| `await Task.request("worker", module, ...)` | [独立执行工程模块](../../docs/language-runtime/04-async.md#工程-worker)，与页面只交换标量，支持取消、超时和错误回传。 |
| `await("store.put", key, value)` | 存布尔、整数或最长 65536 单元的字符串，键长 1 至 256。store.get 缺失返回 nil，store.remove 删除。写入在应用队列提交，取消不回滚已开始的提交。 |

扩展操作覆写 request，和存储共用串行后台队列。Operations 接收操作名及至多 16 个标量参数。批量结果用 [PageRows](src/main/java/com/nekolaska/host/PageRows.java) 复制独立数据，每页最多 128 行、32 个不重复的列名、总计 128 Ki 个 UTF-16 文本值单元。只有回到 Lua 所属线程才创建从 1 开始的表。普通业务错误返回 nil 和原因，页面可继续处理事件。

[ScreenTasks](src/android/java/com/nekolaska/host/ScreenTasks.java) 仅由隔离测试应用编入。在主线程随页面创建、调用 launch，并在 onDestroy 中 close。结果和错误投递到主线程，销毁时移除排队消息并拒绝迟到投递。注册、资源释放及 afterCleanup 均在后台执行，不能访问旧视图。每个页面拥有独立宿主和并发预算。
