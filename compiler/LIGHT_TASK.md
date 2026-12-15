# 标量轻量任务原型

[LightTask](src/main/kotlin/com/nekolaska/compiler/LightTask.kt) 把 APPLICATION 的受支持子集转成可按程序计数器推进的指令。每次调用 start 或 resume 都在调用线程同步执行，遇到直接 await、返回、失败或用完指令预算时交还控制。等待期间只保留请求、编译程序、剩余预算和续执行槽位，无需为每个任务维持一个阻塞线程。

```kotlin
val template = LightTask.compile("local x = 7 return x * await('number')")
val job = template.fork()
val request = job.start() as LightTask.Waiting
// 宿主异步请求完成后，回到任意可用的工作线程
val done = job.resume(request, listOf(6L)) as LightTask.Done
check(done.values == listOf(42L))
```

- 实际调度要分支处理每轮返回的 Waiting、Done 和 Failed。Waiting.state 标识编译时恢复点，循环会重复经过同一个点。宿主必须回传原请求对象，迟到、重复和跨实例回调抛出 IllegalStateException。重用程序调用 fork，不重复启动同一实例。
- [帧布局](src/main/kotlin/com/nekolaska/compiler/SuspensionLiveness.kt) 按声明身份保存仍存活的局部量，随后保存部分表达式中已求值的操作数。恢复后清空使用过的槽。返回元组单独传递，按当前调用位置丢弃、截为单值或保留原数量及尾 nil。
- 允许 nil、Long、Boolean 和字符串。普通可恢复错误可通过 resume 传入 nil 和原因，fail 终结任务。cancel 可取消尚未开始或正等待的任务。各轮串行，取消不会抢占当前轮。宿主仍负责超时、注销回调和释放外部资源。累计指令预算涵盖所有轮次。
- 支持局部声明和赋值、整数加减乘及比较、if、while、and、or、not、现代 ?? 与直接 await。字符串字面量限不含转义的单行引号串。闭包、函数调用、表、成员访问与 require 尚不支持。编译阶段拒绝不支持的节点，运行中不切换引擎重试。

[测试](src/test/kotlin/com/nekolaska/compiler/LightTaskTest.kt) 包含单线程发起 1024 个等待、退出该工作线程后逆序恢复，以及同一个请求的并发回调。正式 Android 页面仍使用原协程调度，设备线程数、PSS 与取消时延需要在接入独立宿主后对照。
