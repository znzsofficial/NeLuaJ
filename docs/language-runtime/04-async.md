# Android 异步任务与协程

**当前边界**：原生页面支持显式 `async` 的 void 事件，普通函数和生命周期钩子仍同步。默认协程页在可挂起入口使用 `await`。两种页面保留请求回调和一次性冷任务。下面涉及原型、早期方案和旧宿主的段落只作设计依据。

[总览](README.md) · [方言设计](03-language.md) · [原生页组合](#原生页面的-taskgather) · [请求回调](#页面请求回调) · [协程页句柄](#页面任务和两个超时边界) · [工程 Worker](#工程-worker) · [历史审计](#2026-12-15-源码审计与接入顺序)

## 静态提示与后续范围

[TaskApi.check](../../language/frontend/src/main/kotlin/com/nekolaska/language/TaskApi.kt) 已能提示部分直接丢弃的冷任务，例如可确定且未重赋值的局部异步函数调用。保存任务、传给组合或由回调启动都有合法用法。暂不把所有没有 `await` 的调用报错。下一步先测别名、遮蔽、跨模块返回、已消费任务和普通值误用，明确哪些能可靠判断，再决定是否需要任务类型节点。`Task<T>` 和异步签名仍是候选语法。

原生页保留 `Task.gather` 的多返回及子先父后清理；不改变 `Task.all` 的首值契约。若扩展 `race` 或通用作用域，先定并列完成、失败优先级、取消传播与清理顺序。默认协程页的线程成本要在 Android 上单独测量，不能套用原生事件的栈模型。JVM 异步状态机和 `LightTask` 扩展后置。

## 等待与并发的边界

原生页 VM 已分两批验证：[组合与首错清理](06-validation.md#l5-原生异步函数组合)（内置 Lite、Material）和[整组超时、双参数启动与主动取消](06-validation.md#l5-整组超时与主动取消)（内置 Lite、AndroidX）。第二批独立模板仅核对三档 DEX。`Task.race`、`Task.scope`、任务类型语法和 JVM 异步状态机尚未交付。

| 场景 | 现状与下一步 |
| --- | --- |
| 同一协程依次等待 | 普通 `async` 调用先求实参，返回一次性冷任务。先创建两个任务再逐个 `await`，仍按等待顺序开始执行。`await pending` 与按键请求 `await("操作名", ...)` 有不同含义 |
| 多个宿主请求并发 | 已支持 `await Task.all(http.get("user"), http.get("posts"))`。参数是 1 至 16 个独立、未消费、未组合且未单独计时的请求。等待时并发注册，按输入顺序各取首值；不能嵌套分组。可用 `Task.timeout` 包住整个组。普通 HTTP 错误元组按正常回复处理，需完整错误信息时单独接收 |
| 原生 View 上的异步监听器 | 绑定显式 `async` 后，void 事件由页面启动，等待期间其他事件可运行，恢复时回到原页面主线程。需要立即返回值的长按、绘制回调仍然同步 |
| 原生页 Lua 异步函数组合 | `local a,b = await Task.gather(getUser(), getPosts())` 同页共享状态，各子任务独立保存进度。每项返回一张有 `n` 的结果表。`Task.all` 仍只接收宿主请求 |
| 后台计算 | `Task.background` 与 Worker 已使用独立状态。普通 `async` 不自动把阻塞代码移出主线程；请求并发也不承诺 Lua 计算多核并行。后台任务不直接操作页面 View |

**C1 实现**：选择复用 [VM 调用帧](../../runtime/host/README.md#原生页面事件)。同页事件各有独立 Lua 栈，闭包、Java 引用和尾部 nil 留在原 VM 中。只有 `await`、异步子函数及保护调用有明确的恢复协议；跨普通 Java 回调的挂起会报错。[LightTask](../../compiler/vm/LIGHT_TASK.md) 仍用于独立标量任务。

### 原生页面的 Task.gather

[用法](../manual/language.md#原生页面同时等待多个异步函数) · [ProbeL5](../../tests/runtime/pipeline/ProbeL5/main.lua) · [回归](../../compiler/vm/src/test/java/com/nekolaska/compiler/OwnerAsyncEventTest.java)。仅启用事件请求的原生页安装 `Task.gather`。显式异步事件可 `await group`，普通监听器可用 [Task.launch(group, callback)](#整组超时与主动取消)。

- **所有权。** [LuaAsync.Gather](../../runtime/host/src/main/java/com/nekolaska/host/LuaAsync.java) 接收 1 至 16 个互异的未消费 Lua 异步函数任务。先完整校验，再一次接管。子函数可以等待另一组；组不能作为直接成员或 Task.all 的输入。调用函数时求实参，等待或双参数启动时才运行函数体。
- **调度。** [OwnerRequests](../../runtime/host/src/main/java/com/nekolaska/host/OwnerRequests.java) 在页面线程迭代推进各分支，按参数顺序运行到各自的等待点。一个 Globals 一次只运行一条 Lua 栈。新组在启动前整体检查页面 32 个名额（含父级、兄弟、事件和请求回调）。等待组的父任务不占宿主请求执行槽。只有叶子请求交给 RequestBatch 与 TaskScope，最多 8 个活跃请求批次，余下排队；兄弟间不要依赖尚未注册的请求来解锁当前请求。
- **结果。** [OwnerEvent](../../runtime/host/src/main/java/com/nekolaska/host/OwnerEvent.java) 为子函数保留所有返回值，索引 1 到 `n`，尾 nil、零返回、原表和 Java 对象身份保留。组合 userdata 绑定当前 Globals，挂起时显式保留 GC 根，完成结果占用各自的输入位置。所有子任务完成后一次恢复父栈。同步完成的组合不递归增长 Java 调用栈。
- **失败与清理。** `nil, reason` 是正常返回。首个未捕获错误会先断开未完成兄弟及后代，再从内到外运行清理，父任务在等待点接收错误。取消不进入 catch。页面关闭时先停止宿主请求，丢弃待投递的数据，再清理子栈、父栈和页面。叶子仍可等待 `Task.timeout(ms, request)`。

### 整组超时与主动取消

`Task.timeout(ms, group)` 把未启动且未计时的组移交给新对象，原组失效。从 `await` 或调用双参数 `Task.launch` 起计时，包含排队和页面暂停。`await` 捕获的错误表保留 `kind = "Timeout"`；双参数启动则收到 `nil, "Task group timed out"`。启动前已超时的组不执行子函数。

[GroupDeadline](../../runtime/host/src/main/java/com/nekolaska/host/GroupDeadline.java) 跟踪本组和嵌套组的宿主票据。计时线程只取消票据并向页面投递通知，不直接触碰 Lua。页面恢复后先复核所属组与单调时钟，再决定是否恢复子栈。外层已超时时不进入内层 catch。已完成或已撤销的组解除通知引用，迟到的闹钟和结果不能再次唤醒页面。正在运行的同步代码仍受原指令预算约束，不抢占阻塞的 Java 调用。

`Task.launch(group, callback)` 要求普通同步回调。启动前为根句柄和全部直接子任务检查容量，名额不足时报错且不消费组。成功后立即返回句柄，下一轮可交互时才在主线程推进。成功回调按输入顺序接收各张结果表，失败接收 `nil, 消息字符串`。交付前先让句柄失活，并保留回调及参数的 GC 根。

`Task.cancel(handle)` 可撤销排队、挂起或已有回复尚未交付的组，取消后不回调。子函数取消自身所属组时，`Task.isActive(handle)` 立即变为 false，等当前 VM 调用返回或挂起后再清理。见[普通监听器示例](../manual/language.md#用普通监听器启动和取消组合)和 [GroupDeadlineTest](../../runtime/host/src/test/java/com/nekolaska/host/GroupDeadlineTest.java)。

## 当前可用范围

默认协程页与原生页都能创建冷任务。默认页的 Lua 函数没有主线程保证；[原生页](15-android-pages.md#同步页面实验)在异步事件恢复或同步回调中可直接更新真实 View。

[默认页与独立 Worker](../../runtime/host/README.md) 共用有界调度和取消路径。先让出协程再注册请求，同步回复也排队。页面共享闭包、表和 Java 引用；工程 Worker 只传标量。[学习卡片](../../samples/lua-cards/README.md)展示了[可恢复 HTTP](../../runtime/host/README.md#可恢复-http-请求)和本地存储。

## 页面请求回调

[外部 Activity 请求](15-android-pages.md#通用外部-activity-结果)仅在可信同步原生页面安装。异步监听器用 `local code, reason, data = await page.external(intent)`，普通回调用 `Task.launch(page.external(intent), callback)`。原生对象只在原页面交付，不能作为通用 Worker 参数或跨页恢复值。

两种页面共用 `Task.launch(request, callback)`、`Task.cancel(handle)` 和 `Task.isActive(handle)`。请求只消费一次。回调接收宿主原有返回值，包括尾部 nil。宿主异常按 nil 与消息交付，取消不调用回调。回调必须是普通同步函数，可以安排下一次请求。

- 默认协程页通过 [PageTasks](../../runtime/host/src/main/java/com/nekolaska/host/PageTasks.java) 排队，原有单参数 launch 和 await 保留。回调不能直接触碰 View。
- 原生页由 [OwnerRequests](../../runtime/host/src/main/java/com/nekolaska/host/OwnerRequests.java) 在后台注册与释放请求。页面名额与宿主执行槽[分别计数](#原生页面的-taskgather)。即时回复也排队，暂停时暂存，恢复后重新核验，销毁时取消并移除 Lua 引用。重建不迁移旧闭包。
- 两种页面都复用同一套请求、超时与 HTTP 实现。原生页面的显式异步事件仍在主线程执行 Lua，等待宿主请求会让出主线程。同步监听器必须及时返回，不等待网络、不等待其他 Lua 线程。

## 从现有回调封装得到的启发

早期纯 Lua 设想用闭包保存参数，HTTP 回调通过 resume 把结果交还给 yield。十次循环依次等待属于串行请求。这个例子只用于分析竞态。

原例也暴露了一个关键竞态。同步函数在 await 执行 yield 之前就回调，此时 resume 的目标仍在运行。忽略恢复失败后再挂起，可能永久失去唤醒机会。包装普通函数也不会自动把阻塞操作移出 UI 线程。

## 现代方言的异步任务

下面的例子假设宿主已注册 `index` 操作。具体请求名和结果取决于页面配置。

```lua
local async function load()
    return await Task.request("index")
end
local pending = load()
try
    return await pending
catch(e)
    return nil, e
end
```

调用 async 函数时先求实参，返回一次性任务。前缀 await 在当前协程执行任务，沿用页面、闭包、截止时间和取消路径，保留多值与尾部 nil。只创建不等待不会执行函数体。重复等待会产生 Lua 错误。普通 `await("index")` 仍按原宿主协议处理。

`Task.request(key, ...)` 接收字符串键和至多 16 个标量参数。注册抛错或 Reply.failure 会在等待点产生可捕获的 Lua 错误。HTTP 等主动返回的错误元组仍按正常返回值处理。取消直接关闭协程，执行清理，不进入 catch。

宿主通过 failure 回复时，[AwaitTrace](../../runtime/host/src/main/java/com/nekolaska/host/AwaitTrace.java) 在协程仍挂起时读取最多 32 个栈帧，保留至多 8 个 Lua 位置。未捕获错误优先使用已有模块行号，再附加等待点。原错误表不增加供 Lua 读取的栈字段。原生页双参数 `Task.launch` 另记启动位置，回调自身抛出 Lua 错误时可附加 `launched at`。独立任务之间尚无完整调用链。

现代文件可通过[页面请求](../manual/language.md#页面请求)直接构造任务。例如 `await store.get("name")` 等价于 `await Task.request("store.get", "name")`。同名局部绑定优先。系统对话框共享一个等待位置，不应通过 Task.all 同时打开多个对话框。

[Task.all](#等待与并发的边界) 在全部参数校验通过后才接管请求。零返回补 nil，失败或取消时释放已注册请求并忽略迟到回复。

[LuaAsync](../../runtime/host/src/main/java/com/nekolaska/host/LuaAsync.java) 管理任务值与捕获，[RequestBatch](../../runtime/host/src/main/java/com/nekolaska/host/RequestBatch.java) 合并宿主回调。`Task.all` 整批共用一个请求等待点。默认页由 [LuaTaskHost](../../runtime/host/src/main/java/com/nekolaska/host/LuaTaskHost.java) 恢复协程，原生页由 `OwnerRequests` 推进事件栈。

### 页面任务和两个超时边界

下表以默认协程页为准。单参数 `Task.launch(load())` 仅用于协程页。原生页通过 `Task.launch` 启动[宿主请求](#页面请求回调)或[异步函数组](#整组超时与主动取消)都要传回调。

| 调用 | 所有权和退出语义 |
| --- | --- |
| `local h = Task.launch(load())` | 将未消费的任务交给当前页面，作为独立的同级任务执行。调用者结束不会取消它。排队时 VM 保留任务的捕获值，队列已满时拒绝且不消费任务。结果丢弃，失败交给页面错误处理器。 |
| `Task.isActive(h)`、`Task.cancel(h)` | 只接受本页句柄。排队或运行中都可取消，首次成功取消返回 true。句柄不提供阻塞等待，避免单槽下等待自己的排队任务。 |
| `await Task.delay(ms)` | 非负整数，0 表示主动让出一次。复用宿主计时器，取消时移除等待，不在调用线程 sleep。 |
| `await Task.timeout(ms, request)` | 使用正整数毫秒，在等待时开始计时。可包装一个未设时限的请求、延时或整个 Task.all。超时释放请求，catch 收到带 kind 和 message 的表，kind 为 Timeout 或 Request。普通 HTTP 返回元组仍保持原样。 |
| `Task.ensureActive()` | 立即检查当前协程的取消信号。VM 每累计 1024 次常规取指或整数快速循环迭代也会检查。取消走协程关闭路径，跳过 catch。 |

宿主提交时的整体超时从入队开始，排队与运行共享同一期限。到期后任务状态固定为 TIMEOUT，Lua 不能用 catch 消除此状态。清理与回调要等宿主重新获得控制权。独立 Worker 不提供页面句柄 API。原生页的[组超时](#整组超时与主动取消)可以在等待点捕获。通用父子任务树和完整异步调用链定位仍待完成。

### 工程 Worker

把独立计算放在随工程一起编译的模块，例如 `jobs/add/init.lua`。

```lua
return function(n: Int): Int
    return n + 1
end
```

页面通过 `local answer = await Task.request("worker", "jobs.add", 41)` 调用。入口必须返回函数。只接受当前模块清单中的名称，最多传 15 个标量，允许返回多个标量及尾部 nil。每次启动都会创建独立 Lua 状态和模块缓存。只共享只读模块数据，不能直接访问页面对象、Java 代理或 UI。禁止再向页面发请求。需要等待时可用 Task.delay。网络与持久化仍使用对应的宿主接口。

每个 Android 页面有一个 Worker 活动名额和八个排队名额，排队时不创建 VM。单个 Worker 挂起也占用名额。取消等待者、请求超时或销毁页面会取消相关工作。需要给排队和执行合计设限时，可用 `await Task.timeout(3000, Task.request("worker", "jobs.add", 41))`。这是同进程的状态隔离，不提供进程级沙箱。

### 从 task 和 xTask 迁移页面脚本

两种页面均提供 [Task.background 和全局 xTask](../manual/language.md#后台计算)。每页按需创建一个后台执行队列，复用 LuaTaskHost、请求取消和回调交付。全局入口兼容 io 和 default 参数，两者共用计算队列。每次提交最多遍历 16384 个值，深度 32，最多 32 个函数，字符串和内部函数字节合计最多 512 KiB。结果只返回普通数据，最多 128 项。大模型应在独立 Worker 内加载，避免在主线程复制。下方的局部声明会遮蔽全局入口，仅用于显式选择协程页面内调度。

```lua
local task, xTask = Task.compat("page")
local job = task(500, "ready", function(value)
    -- 处理延迟送达的 value
end)
if job.isActive() then job.cancel() end
```

[兼容层](../../runtime/host/src/main/java/com/nekolaska/host/PageTaskCompat.java) 保留 `task(fn, ..., callback)` 的中间参数，`xTask(fn, callback)` 传递多值，`xTask {task = fn, callback = cb}` 只传首值。句柄提供 cancel、isActive、gc、isGc。取消不调用成功回调。普通工作失败时 task 回调收到 nil 和错误文本，xTask 收到 nil，失败继续上报页面。

**工作和回调都在页面任务中执行。** 接受旧参数 io 和 default 仅便于迁移，不切换调度器；旧 Kotlin 上下文参数为 nil。回调没有 Android 主线程保证。阻塞文件访问、重计算和直接操作 Android View 的旧代码必须先改用异步宿主、独立 Worker 或 UI 投递。未在旧工程或 Worker 中注入全局别名。

## 2026-12-15 源码审计与接入顺序

**历史记录。** 以下保留 2026-12-15 的 Legacy 审计、候选适配方案和原型测量。[LuaActivity](../../legacy/app/src/main/java/com/androlua/LuaActivity.kt) 注入 `xTask` 和 `okHttp`。表中的 Kotlin / OkHttp 接入设想不代表新版实现；当前入口见[迁移说明](#从-task-和-xtask-迁移页面脚本)及 [HttpRequests](../../runtime/host/README.md#可恢复-http-请求)。

| 现有实现 | 接入决策 |
| --- | --- |
| [xTask](../../legacy/app/src/main/java/org/luaj/android/xTask.kt) 在 lifecycleScope 内用 Default 或 IO 调用 Lua，回调切到 Main.immediate。函数式任务用 invoke 保留多返回，表式任务用 call 只取一个值。普通异常上报后仍可能以 nil 回调。LuaJobWrapper 可取消 Job。 | 复用生命周期管理和 Kotlin 调度设施。新任务单独区分失败和成功返回 nil，不能靠旧回调倒推。Job 取消也不证明阻塞工作或 Lua 执行已结束。 |
| [AsyncOkHttp](../../legacy/app/src/main/java/org/luaj/android/okhttp.kt) 的 `okHttp.get` 成功在 UI 线程传 `code, body, response`，网络失败只传 `e.message`。读取正文异常仅发消息，未向调用者返回 Call。小写 `okhttp` 是另一套接口。 | 在 Kotlin 侧复用 OkHttp，通过独立适配器持有 Call，取消时调用 cancel。关闭 Response 后只传状态码、正文和必要头字段。HTTP 非成功状态、传输失败和正文读取异常分别建模，保证都有终态。 |
| [LuaThread](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/luajvm-core/src/main/java/org/luajvm/core/LuaThread.java) 静态选择 ServiceLoader 的首个 CoroutineThreads 提供者，无提供者默认用 JDK 21 虚拟线程。另有需显式启用且依赖平台能力的 Continuation 分支。上游 [AndroidCoroutineThreads](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/luajvm-android/src/main/java/org/luajvm/android/runtime/AndroidCoroutineThreads.java) 启动平台守护线程。 | Android 原型独立注册唯一提供者，核验压缩后服务文件、coroutineThreadsIsVirtual() 和实际线程。线程模式首次恢复时创建承载线程，调用方等待交接。将 resume 放在主线程不能保证协程体能安全操作 UI。禁止 UI 与引擎相互同步等待。 |

**A 阶段已通过**　[固定样例](../../tests/runtime/async.lua) 在两个引擎均返回 true。只模拟串行队列，覆盖立即完成、注册抛错、排队完成、重复回调、取消前后迟到和尾部 nil。它不访问网络，也不证明跨线程安全、真实超时或生命周期释放。样例的错误标签只供断言，宿主应保留原始异常。

**B 阶段**　先用可控时钟和假请求验证宿主状态机，再接入实际网络适配器。外部事件只携带任务 ID、会话代次和普通数据。引擎串行入口持有协程引用，终态移除引用。页面销毁时先阻止新任务，取消已有任务并在引擎存活时完成清理，最后关闭引擎。主线程执行 UI 事件前再次核对页面代次。分别以 1、8、32 个挂起任务测量线程数、内存及取消后恢复到基线的时间，再决定并发上限。

**B 阶段已知成本**　[Android 14 双构建实测](06-1215.md#2026-12-15-双后端与任务宿主) 中，每个挂起的 LuaThread 仍占用一个平台线程。[独立宿主](../../runtime/host/README.md) 在首次恢复前限制活跃数，排队项不创建状态。等待时保留名额，满额时不得依赖同一队列中的子任务才能恢复。两个名额是测试配置，真机预算待测。

**轻量原型**　[ResumeFrameTest](../../runtime/async/src/test/java/com/nekolaska/async/ResumeFrameTest.java) 手工拆解两次等待。JVM 单个串行执行线程可让 1024 个显式帧同时等待，恢复时保留局部变量、零返回与尾 nil。另测重复事件、取消、异常和关闭时清理。原型在测试源集，不占用生产运行时，不代表 1024 个 LuaThread 的设备性能。

**跨挂起点分析**　[工程编译](../../compiler/vm/README.md#应用模块编译) 已按声明身份反向计算直接 await 的活跃变量，区分共享捕获单元、值和待保存的表达式中间量。分支取并集，循环回边迭代到稳定。嵌套函数独立计算，局部同名函数和表方法不计入。间接挂起、调用栈和清理顺序仍需建模。Class 与轻量协程可共享报告。ProgramMetadata 已按函数生成帧布局，每次调用复用该函数最大槽数，各恢复状态依次存局部值、捕获单元引用、暂存操作数。返回元组独立保存以保留尾 nil。标量原型已经实现进入和恢复。带捕获的函数及 VM 页面仍使用原协程。父页等待子页仍占一个活跃名额。

**轻量挂起原型**　[LightTask](../../compiler/vm/LIGHT_TASK.md) 在 JVM 上支持直接 await、循环和短路。start 或 resume 在调用线程执行至下一次挂起，Waiting 只保留请求和恢复所需的数据。原请求对象用于拒绝旧回复。JVM 与 Android 14 独立探针均已验证单线程启动 1024 个实例，结束该线程后从另一线程逆序恢复。独立 :light-task 模块已接入 TaskScope 的超时、取消和资源注销。可选页面适配器支持注册具名轻量任务，独立限制子任务并发。后续比较 Android 线程、PSS、恢复和关闭延迟。该原型尚未改变应用页的实际线程模型。

## 调度契约

以下按当前宿主归纳。上文轻量帧原型的线程数与并发测量仅供历史对照。

1. 每个引擎指定一个串行调度入口。外部线程只传递结果事件，不直接调用 Lua。UI 更新另受 Android 主线程约束，禁止在 UI 线程同步等待网络。
2. 注册前创建等待记录，终态只交付一次。区分宿主整体超时、请求或组的可捕获超时、主动取消和业务返回的错误元组。
3. 即使注册期间同步完成，也要排队交付。禁止从注册栈重入恢复正在运行的 Lua。
4. 早期纯 Lua 样例用带长度的表保留多返回。当前各入口按各自协议交付：普通等待保留元组，`Task.all` 取各首值，`Task.gather` 为每项保留 `n`。
5. owner 销毁时取消任务、解除监听和定时器、释放闭包及 UI 引用。支持取消的底层请求一并取消。无法中断的操作丢弃迟到结果。引擎已关闭时禁止再次进入 Lua。
6. 在仍可执行清理的范围内，取消沿明确的错误或取消结果路径传播。验证 finally 与 defer 只清理一次，避免直接放弃仍持有资源的协程。

## 先验证这些反例

| 输入 | 应观察到的行为 |
| --- | --- |
| 立即回调、已完成任务 | 先让出协程，注册返回后按队列恢复，禁止递归恢复正在运行的协程 |
| 回调落在注册与挂起之间 | 结果不丢失，也不重复恢复 |
| 连续两次回调、成功与超时竞争 | 只接受首次终结，清理一次 |
| 返回 nil、false、尾部 nil | 数量、顺序和值不变 |
| 注册抛错、协程内抛错 | 调用者或任务错误处理器能收到原因和源码位置 |
| 页面销毁、旋转、引擎关闭后收到结果 | 不更新失效 UI，不保留旧宿主 |
| 多个等待任务同时挂起并取消 | 记录峰值线程数、内存、释放时间及残留引用 |

## 回调边界与轻量帧

两种页面的 Java 代理都支持将异步函数或异步箭头绑定到可异步处理的 void 事件。协程页排队执行；原生页的外部点击在所属线程执行到首次挂起或结束，嵌套触发排队。需要立即返回值的 Java 方法拒绝异步实现。普通函数返回的任务不会被自动等待，仍需显式 await 或 Task.launch。独立轻量帧实验仍需处理嵌套调用、异常恢复及作用域关闭。
