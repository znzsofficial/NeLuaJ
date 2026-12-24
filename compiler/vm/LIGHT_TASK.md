# 标量轻量任务原型

[LightTask](../../runtime/light-task/src/main/kotlin/com/nekolaska/compiler/LightTask.kt) 把 APPLICATION 的受支持子集转成可按程序计数器推进的指令。每次调用 start 或 resume 都在调用线程同步执行，遇到直接 await、返回、失败或用完指令预算时交还控制。等待期间只保留请求、编译程序、剩余预算和续执行槽位，无需为每个任务维持一个阻塞线程。

```kotlin
val template = LightTask.compile("local x = 7 return x * await('number')")
val job = template.fork()
val request = job.start() as LightTask.Waiting
// 宿主异步请求完成后，回到任意可用的工作线程
val done = job.resume(request, listOf(6L)) as LightTask.Done
check(done.values == listOf(42L))
```

- 实际调度要分支处理每轮返回的 Waiting、Done 和 Failed。Waiting.state 标识编译时恢复点，循环会重复经过同一个点。宿主必须回传原请求对象，迟到、重复和跨实例回调抛出 IllegalStateException。重用程序调用 fork，不重复启动同一实例。
- [帧布局](../../compiler/application/src/main/kotlin/com/nekolaska/compiler/SuspensionLiveness.kt) 按声明身份保存仍存活的局部量，随后保存部分表达式中已求值的操作数。恢复后清空使用过的槽。返回元组单独传递，按当前调用位置丢弃、截为单值或保留原数量及尾 nil。
- 允许 nil、Long、Boolean 和字符串。普通可恢复错误可通过 resume 传入 nil 和原因，fail 终结任务。cancel 可取消尚未开始或正等待的任务。各轮串行，取消不会抢占当前轮。宿主仍负责超时、注销回调和释放外部资源。累计指令预算涵盖所有轮次。
- 整数数值 for 按顺序求值初值、终值和步长各一次。步长为零时返回 Failed，正负方向都在越界或整数回绕前退出。循环体内暂停时，每层数值 for 保存三个额外槽位。泛型迭代器仍由 VM 处理。
- if、when 表达式只计算选中的结果并保留一个值。when 在 case 标签内暂停时保留选择值，进入分支结果前释放它。
- 支持局部声明和赋值、整数加减乘、向下取整除法、取模、位运算及比较。负移位量反转方向，绝对值达到 64 时结果为零。除零返回 Failed。
- 支持 if、整数数值 for、while、repeat、break、continue、and、or、not、现代 ?? 与直接 await。repeat 内的 continue 跳到 until 条件，仍可读取本轮局部量。字符串字面量限不含转义的单行引号串。变参、函数值逃逸、表、成员访问与 require 尚不支持。编译阶段拒绝不支持的节点，运行中不切换引擎重试。
- 支持固定参数局部函数、递归和词法捕获。闭包共享捕获变量的存储，fork 各自隔离。只允许静态已知的直接调用，拒绝函数重绑定。求实参或在子函数中等待时，用显式帧保留调用者。最多 32 个调用者、4096 个调用者槽位，整条调用链共享指令预算。失败和取消会释放保留的帧。

## 调度与清理

[LightTaskRunner](../../runtime/light-task/src/main/java/com/nekolaska/compiler/LightTaskRunner.java) 接收现有 TaskScope、同一串行执行器和异常报告器。launch 为每次请求创建独立实例。排队和多次挂起共用截止时间，所有恢复共用指令预算。一个已启动任务在等待期间保留一个活动名额，因此注册函数必须非阻塞，不能等待同一已满作用域中的另一个任务。

每个挂起点提供一次性回复票据。宿主注册可以同步返回结果，也可以跨线程回传。下次恢复前或任务结束时在所属执行器注销上次资源。取消后迟到的回复无效。调用方须保持执行器运行至作用域清理完成。完整用例见[调度测试](src/test/java/com/nekolaska/compiler/LightTaskRunnerTest.java)。

[测试](src/test/kotlin/com/nekolaska/compiler/LightTaskTest.kt) 包含单线程发起 1024 个等待、退出该工作线程后逆序恢复，以及同一个请求的并发回调。

## 页面接入

[LightPageTasks](../../runtime/host/src/light/java/com/nekolaska/light/LightPageTasks.java) 是可选适配器，由宿主以名称注册已编译模板。Lua 用 `await Task.request("light", "sum", 5)` 请求，模板通过 `await("light.input")` 取得标量参数。其余等待转发给原页面提供者，禁止递归发起轻量任务。页面子作用域共享串行执行器和定时器，单独限制并发与排队，避免父任务占满活动名额后等待自己。

为程序提供源码路径时调用 `LightTask.compile(source, "jobs/fetch.lua")`。失败结果保留原始 cause，并在 trace 中记录故障点和调用者，最多 16 帧。行号在编译时计算。Runner 报告以文件和行号开头，便于 IDE 定位。未传路径时保持旧版异常行为。

[页面探针](../../runtime/host/src/lightProbe/java/com/nekolaska/host/LightPageProbe.java) 覆盖闭包挂起、重复回复、页面关闭及延迟回调。此路径保留外层 VM 协程，只有子任务使用轻量帧。
