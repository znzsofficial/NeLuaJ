# Android 异步任务与协程

[总览](README.md) · [方言设计](03-language.md)

## 当前可用范围

[共享页面与独立 Worker](../../runtime-host/README.md) 共用有界调度和取消路径，只运行可信、可协作退出的脚本。先让出协程再注册请求，同步回复也排队。页面任务共享闭包、表和 Java 引用，Worker 只传标量。前者见[学习卡片](../../samples/lua-cards/README.md)，后者可用 ScreenTasks 随页面关闭。样例已接入[可恢复 HTTP](../../runtime-host/README.md#可恢复-http-请求)与本地存储。以下通用 API 和网络封装仍是设计草案。

## 从现有回调封装得到的启发

用户示例用闭包保存请求参数，await 传入当前协程，HTTP 回调通过 resume 把结果交还给 yield。十次循环依次等待，属于串行请求。这个思路可以先做成纯 Lua 库，检验开发体验。

原例也暴露了一个关键竞态。同步函数在 await 执行 yield 之前就回调，此时 resume 的目标仍在运行。忽略恢复失败后再挂起，可能永久失去唤醒机会。包装普通函数也不会自动把阻塞操作移出 UI 线程。

## 现代方言的异步任务

下面的例子假设宿主已注册 `index` 操作。具体请求名和结果取决于页面配置。

```lua
--!nelua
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

`local a,b = await Task.all(Task.request("a"), Task.request("b"))` 一次接收 1 到 16 个互不重复的单请求任务。校验全部通过后由组合任务接管，等待时并发注册。按输入顺序取每个响应的首值，零返回补 nil。任一失败或取消时释放已注册请求，忽略迟到回复。不支持嵌套组合或并行执行任意 Lua 闭包。

[LuaAsync](../../runtime-host/src/main/java/com/nekolaska/host/LuaAsync.java) 管理 VM 内的任务值和捕获，[RequestBatch](../../runtime-host/src/main/java/com/nekolaska/host/RequestBatch.java) 合并宿主回调。[LuaTaskHost](../../runtime-host/src/main/java/com/nekolaska/host/LuaTaskHost.java) 继续独占协程恢复与请求释放。组合不占用新的调度槽。

### 页面任务和两个超时边界

| 调用 | 所有权和退出语义 |
| --- | --- |
| `local h = Task.launch(load())` | 将未消费的任务交给当前页面，作为独立的同级任务执行。调用者结束不会取消它。排队时 VM 保留任务的捕获值，队列已满时拒绝且不消费任务。结果丢弃，失败交给页面错误处理器。 |
| `Task.isActive(h)`、`Task.cancel(h)` | 只接受本页句柄。排队或运行中都可取消，首次成功取消返回 true。句柄不提供阻塞等待，避免单槽下等待自己的排队任务。 |
| `await Task.delay(ms)` | 非负整数，0 表示主动让出一次。复用宿主计时器，取消时移除等待，不在调用线程 sleep。 |
| `await Task.timeout(ms, request)` | 使用正整数毫秒，在等待时开始计时。可包装一个未设时限的请求、延时或整个 Task.all。超时释放请求，catch 收到带 kind 和 message 的表，kind 为 Timeout 或 Request。普通 HTTP 返回元组仍保持原样。 |
| `Task.ensureActive()` | 立即检查当前协程的取消信号。VM 每累计 1024 次常规取指或整数快速循环迭代也会检查。取消走协程关闭路径，跳过 catch。 |

宿主提交时的整体超时从入队开始，排队与运行共享同一期限。到期后任务状态固定为 TIMEOUT，Lua 不能用 catch 消除此状态。清理与回调要等宿主重新获得控制权，阻塞 Java 调用、耗时的清理代码仍需自行支持取消。独立 Worker 不提供页面句柄 API。通用父子任务树、任意异步闭包并发和异步调用链定位仍待完成。

### 工程 Worker

把独立计算放在随工程一起编译的模块，例如 `jobs/add/init.lua`。

```lua
--!nelua
return function(n: Int): Int
    return n + 1
end
```

页面通过 `local answer = await Task.request("worker", "jobs.add", 41)` 调用。入口必须返回函数。只接受当前模块清单中的名称，最多传 15 个标量，允许返回多个标量及尾部 nil。每次启动都会创建独立 Lua 状态和模块缓存。只共享只读模块数据，不能直接访问页面对象、Java 代理或 UI。禁止再向页面发请求。需要等待时可用 Task.delay。网络与持久化仍使用对应的宿主接口。

每个 Android 页面有一个 Worker 活动名额和八个排队名额，排队时不创建 VM。单个 Worker 挂起也占用名额。取消等待者、请求超时或销毁页面会取消相关工作。需要给排队和执行合计设限时，可用 `await Task.timeout(3000, Task.request("worker", "jobs.add", 41))`。这是同进程的状态隔离，不提供进程级沙箱。

### 从 task 和 xTask 迁移页面脚本

显式选择页面调度后，旧的调用形式可以分批替换。适用于可挂起请求、短计算和延时回调。

```lua
--!nelua
local task, xTask = Task.compat("page")
local job = task(500, "ready", function(value)
    -- 处理延迟送达的 value
end)
if job.isActive() then job.cancel() end
```

[兼容层](../../runtime-host/src/main/java/com/nekolaska/host/PageTaskCompat.java) 保留 `task(fn, ..., callback)` 的中间参数，`xTask(fn, callback)` 传递多值，`xTask {task = fn, callback = cb}` 只传首值。句柄提供 cancel、isActive、gc、isGc。取消不调用成功回调。普通工作失败时 task 回调收到 nil 和错误文本，xTask 收到 nil，失败继续上报页面。

**工作和回调都在页面任务中执行。** 接受旧参数 io 和 default 仅便于迁移，不切换调度器；旧 Kotlin 上下文参数为 nil。回调没有 Android 主线程保证。阻塞文件访问、重计算和直接操作 Android View 的旧代码必须先改用异步宿主、独立 Worker 或 UI 投递。未在旧工程或 Worker 中注入全局别名。

## 2026-12-15 源码审计与接入顺序

[LuaActivity](../../app/src/main/java/com/androlua/LuaActivity.kt) 注入 `xTask` 和 `okHttp`。保留这两个入口及参数约定。候选引擎先用隔离宿主，新任务适配器不得与旧入口并发访问同一份引擎状态。

| 现有实现 | 接入决策 |
| --- | --- |
| [xTask](../../app/src/main/java/org/luaj/android/xTask.kt) 在 lifecycleScope 内用 Default 或 IO 调用 Lua，回调切到 Main.immediate。函数式任务用 invoke 保留多返回，表式任务用 call 只取一个值。普通异常上报后仍可能以 nil 回调。LuaJobWrapper 可取消 Job。 | 复用生命周期管理和 Kotlin 调度设施。新任务单独区分失败和成功返回 nil，不能靠旧回调倒推。Job 取消也不证明阻塞工作或 Lua 执行已结束。 |
| [AsyncOkHttp](../../app/src/main/java/org/luaj/android/okhttp.kt) 的 `okHttp.get` 成功在 UI 线程传 `code, body, response`，网络失败只传 `e.message`。读取正文异常仅发消息，未向调用者返回 Call。小写 `okhttp` 是另一套接口。 | 在 Kotlin 侧复用 OkHttp，通过独立适配器持有 Call，取消时调用 cancel。关闭 Response 后只传状态码、正文和必要头字段。HTTP 非成功状态、传输失败和正文读取异常分别建模，保证都有终态。 |
| [LuaThread](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/luajvm-core/src/main/java/org/luajvm/core/LuaThread.java) 静态选择 ServiceLoader 的首个 CoroutineThreads 提供者，无提供者默认用 JDK 21 虚拟线程。另有需显式启用且依赖平台能力的 Continuation 分支。上游 [AndroidCoroutineThreads](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/luajvm-android/src/main/java/org/luajvm/android/runtime/AndroidCoroutineThreads.java) 启动平台守护线程。 | Android 原型独立注册唯一提供者，核验压缩后服务文件、coroutineThreadsIsVirtual() 和实际线程。线程模式首次恢复时创建承载线程，调用方等待交接。将 resume 放在主线程不能保证协程体能安全操作 UI。禁止 UI 与引擎相互同步等待。 |

**A 阶段已通过**　[固定样例](../../tests/runtime/async.lua) 在两个引擎均返回 true。只模拟串行队列，覆盖立即完成、注册抛错、排队完成、重复回调、取消前后迟到和尾部 nil。它不访问网络，也不证明跨线程安全、真实超时或生命周期释放。样例的错误标签只供断言，宿主应保留原始异常。

**B 阶段**　先用可控时钟和假请求验证宿主状态机，再接入实际网络适配器。外部事件只携带任务 ID、会话代次和普通数据。引擎串行入口持有协程引用，终态移除引用。页面销毁时先阻止新任务，取消已有任务并在引擎存活时完成清理，最后关闭引擎。主线程执行 UI 事件前再次核对页面代次。分别以 1、8、32 个挂起任务测量线程数、内存及取消后恢复到基线的时间，再决定并发上限。

**B 阶段已知成本**　[Android 14 双构建实测](06-validation.md#2026-12-15-双后端与任务宿主) 中，每个挂起的 LuaThread 仍占用一个平台线程。[独立宿主](../../runtime-host/README.md) 在首次恢复前限制活跃数，排队项不创建状态。等待时保留名额，满额时不得依赖同一队列中的子任务才能恢复。两个名额是测试配置，真机预算待测。

**轻量原型**　[ResumeFrameTest](../../runtime-async/src/test/java/com/nekolaska/async/ResumeFrameTest.java) 手工拆解两次等待。JVM 单个串行执行线程可让 1024 个显式帧同时等待，恢复时保留局部变量、零返回与尾 nil。另测重复事件、取消、异常和关闭时清理。原型在测试源集，不占用生产运行时，不代表 1024 个 LuaThread 的设备性能。

**跨挂起点分析**　[工程编译](../../compiler/README.md#应用模块编译) 已按声明身份反向计算直接 await 的活跃变量，区分共享捕获单元、值和待保存的表达式中间量。分支取并集，循环回边迭代到稳定。嵌套函数独立计算，局部同名函数和表方法不计入。间接挂起、调用栈和清理顺序仍需建模。Class 与轻量协程可共享报告。ProgramMetadata 已按函数生成帧布局，每次调用复用该函数最大槽数，各恢复状态依次存局部值、捕获单元引用、暂存操作数。返回元组独立保存以保留尾 nil。标量原型已经实现进入和恢复。带捕获的函数及 VM 页面仍使用原协程。父页等待子页仍占一个活跃名额。

**轻量挂起原型**　[LightTask](../../compiler/LIGHT_TASK.md) 在 JVM 上支持直接 await、循环和短路。start 或 resume 在调用线程执行至下一次挂起，Waiting 只保留请求和恢复所需的数据。原请求对象用于拒绝旧回复。JVM 与 Android 14 独立探针均已验证单线程启动 1024 个实例，结束该线程后从另一线程逆序恢复。下一步接入 TaskScope 的超时、资源注销与页面取消，再比较 Android 线程、PSS、恢复和关闭延迟。该原型尚未改变应用页的实际线程模型。

## 调度契约

1. 每个引擎指定一个串行调度入口。外部线程只传递结果事件，不直接调用 Lua。UI 更新另受 Android 主线程约束，禁止在 UI 线程同步等待网络。
2. 注册前创建等待记录。任务状态从等待变为成功、失败或取消，只允许一次终结。超时作为带原因的取消。终结和等待者登记必须串行化，避免检查状态和挂起之间丢失通知。
3. 注册期间同步完成时保存结果，注册返回后直接取出。延迟完成时由调度器确认协程已让出，再投递恢复操作。调度器不得在当前调用栈内重入恢复。若底层无法保证延迟投递，需显式排队。
4. 用 table.pack 和带长度的 table.unpack 保存多返回。检查每次 resume 的成功标志，把启动异常、回调失败、恢复失败和协程内部异常分别记录。await 只允许在可挂起的受管上下文调用。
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

页面 Java 代理的 void 事件可以直接绑定异步函数或异步箭头。事件进入页面队列后在已有任务中执行函数体，即使从同页同步触发也会排队。需要立即返回值的 Java 方法拒绝异步实现。普通函数返回的任务不会被自动等待，仍需显式 await 或 Task.launch。独立轻量帧实验仍需处理嵌套调用、异常恢复及作用域关闭。
