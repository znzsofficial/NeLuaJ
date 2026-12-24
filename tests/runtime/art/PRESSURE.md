# VM 页面释放与循环取消

## Java 对象和方法

[JavaCalls.java](JavaCalls.java) 复用 [ART 比较](AOT.md) 的 JDK 21、四模块 JAR、android.jar 和固定 D8，使用 `--release 17` 编译，并将 `JavaCalls*.class` 一并转为 calls.zip。将 ZIP 与待测 Debug IDE APK 放进隔离 API 34 只读 AVD 的独立临时目录，两个文件设为只读。在该目录执行以下命令，外层设置超时。前后版本使用完全相同的探针，记录各自 APK 摘要。

```sh
CLASSPATH="$PWD/calls.zip:$PWD/native-ide-debug.apk" app_process /system/bin com.nekolaska.probe.JavaCalls "$PWD"
```

每个版本分别以新进程正序、末尾追加 `reverse` 反序运行。要求退出码 0 和 `JAVA_CALLS PASS`。每轮轮换起始组，预热 8 轮后取 21 轮，每批 1024 个操作。计时和分配量用相邻独立批次，各自核对结果。输出为批均值的 p50、p95。分配量来自 [Debug.getRuntimeStat](https://developer.android.com/reference/android/os/Debug#getRuntimeStat(java.lang.String)) 的 `art.gc.bytes-allocated` 差值，包含进程背景分配、计数器读取和运行库成本，不能视为存活对象大小或精确分配次数。不要把某一组差值直接归因于单一优化。

| case | 每次操作 | 核对 |
| --- | --- | --- |
| wrap | 将同一个 Java 实例包成独立 JavaObject，暂存到预分配数组 | 包装器独立且接收者不变 |
| wrap_bind | 同上，再写入同一 Globals 槽位并取一次绑定方法 | 同一状态复用类元数据，方法可用 |
| fixed | VM 循环在缓存接收者上交替点和冒号调用双参数方法 | 调用次数、求和 |
| overload | VM 交替传入 1 和 4294967297，动态选择 int / long | 调用次数、宽整数次数、返回值 |
| setter | VM 通过同一属性赋值，交替传入上述两种整数 | 调用次数、宽整数次数、累计值 |

后面三组包含 VM 循环和桥接开销，不含源码解析与预热。使用固定公开接口，适用于改动前后的 APK。探针不加载工程、网络或界面。

## 页面释放与取消

在空闲的只读 API 34 AVD 运行 [RuntimePressure.java](RuntimePressure.java)。复用 [ART 探针](AOT.md) 的四个模块 JAR、android.jar 和固定 D8，javac 类路径另加 `runtime/async/build/libs/runtime-async.jar`。改为编译 RuntimePressure.java，仅将 `RuntimePressure*.class` 一起转入 pressure.zip。将该 ZIP 和 Debug IDE APK 放入设备独立临时目录，设为只读。以下命令在该目录运行，外层进程也应设置超时。

```sh
CLASSPATH="$PWD/pressure.zip:$PWD/native-ide-debug.apk" app_process /system/bin com.nekolaska.probe.RuntimePressure "$PWD"
```

成功条件为进程退出码 0 且最后出现 `PRESSURE PASS`。每次运行使用新进程。

- 用 PhoneBuild 强制全 VM 生成一次页面模块。预热五次后，每组 20 次，共 100 次创建 OwnerLuaPage、载入模块、恢复、暂停和关闭。页面持有 128 项局部表，通过销毁钩子验证生命周期顺序和数据完整性。每组核对状态注册数量已回到基线，并检查每页只执行一次销毁和关闭回调。
- `heap_before`、`heap_after` 为进程 Java 堆已用字节，在请求 GC 前和请求后等 100 ms 采样。`weak_alive` 为仍可经弱引用访问的页面状态数。GC 时机无法保证，不能单凭弱引用数量或某一批的堆增量判定泄漏。这不包含完整进程 RSS、Activity、View、网络和平台图形内存。
- 七次独立协程各运行最多 5000 万次累加。第 12 次 VM 轮询后，由另一线程发出取消信号，不阻塞执行线程等信号。分别记录取消至 VM 观察到请求的 `notice_ns` 和取消至 lua_resume 返回的 `return_ns`，后者包含同步清理和线程调度。检查协程结束、关闭处理器只执行一次且循环后语句未执行。等待启动和等待返回分别限 10 秒。此处使用原生 Lua 源码构造可关闭变量，测量 VM 协程取消路径，不覆盖任务排队、阻塞 Java 调用或 Class 循环。

## 可选异步压力

在目录参数后追加 `stress`，先运行以上检查，再执行以下两段。应额外看到 `PRESSURE stress_done success=60 cancelled=60 closed_pending=20`。异步阶段的单次事件等待最多 5 秒，总等待受 45 秒阶段期限约束。建议整进程外层限时 120 秒。

1. 同一个 LuaPage 上交替取消和完成共 120 项请求。每项在挂起时持有 128 项局部表。每次成功都检查局部表和跨任务累计值，终态后重复回传，防止已取消或已完成请求误恢复其他任务。每 30 项采样一次，此时预期只多一个注册状态。关页后等待清理回调，核对释放总数和注册基线。
2. 连续创建 20 个新页面，每个在请求登记后、回复前关闭。保留回复对象至最后，模拟外部服务持有回调，关页后发送迟到回复并检查无额外结果。每 5 页采样。堆和弱引用只用来观察趋势，硬断言以注册数量、释放、结果和错误回调为准。

该模式覆盖宿主 LuaPage 的真实调度与挂起，使用可控的内存回复。它只模拟持续操作，无法推断数小时驻留、Android 系统回收或真实网络中断表现。
