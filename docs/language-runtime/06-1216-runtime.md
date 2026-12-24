# 验证存档 · 12 月 16 日：语言、宿主与编译实验

[返回验证索引](06-validation.md) · 2026 年历史记录。每项结论限定于当时的构建、设备和工程。

## 2026-12-16 限内存负载和异步定位

- JDK 21 离线串行，compiler 232、runtime-core 16、runtime-async 12、runtime-host 88、native-ide 27，共 375 项，无失败或跳过，含 Gradle 复用。IDE、混合 Builder 和 Runtime 模板通过 check_native.py。此次设备仅安装三个探针。
- [复现步骤](../../tests/README.md#双后端与任务宿主)。Android 14 x86_64 同一只读 NeLuaJ_UI，两次安装前无同名探针，核对安装后哈希。模拟器自动提高 RAM，首轮 MemTotal 为 2534552 KiB。第二轮追加内核限制，MemTotal 为 1247552 KiB，memory.txt 记录的 MemAvailable 为 331216 KiB。两轮 lowRam=false，应用堆等级 192 MiB。此处验证受限物理内存，未覆盖 Android Go 策略或低堆上限真机。
- 两轮 Debug 和 R8 均通过真实回环 HTTP。LuaPage 调用 4 个轻量任务，HTTP 使用 2 条 I/O 线程。503 重试、404、两次读超时和断连后仍能完成下一次请求。服务端屏障确认请求在途后关页，共释放 9 个监听器。限内存轮 Debug / R8 首批分别 237 / 235 ms，关页 559 / 302 µs，PSS（前、在途、关页后，KiB）为 36440/38436/20765 和 21112/22887/22767。反向映射已清理。未测公网和 TLS。
- 两轮 phone 均从 128 个模块、2 MiB 源码生成 112 个 VM 模块和 16 个 Class（选中源码 512 KiB），单 DEX 10852 B。注释补足字节预算，四种上限分别超一均拒绝，再编译小工程成功。对照 / 限内存单次耗时 1523 / 1310 ms，Java 堆采样最大值 53315704 / 65841864 B。限内存编译前后 PSS 为 53578 / 102623 KiB，活动退出后 dumpsys 读到 41298 KiB。采样受 GC 时机影响，不能据此推断峰值或速度差异。
- 命名轻量任务接收主线程异步失败，保留 fetch.lua 第 2、4 行及外层 VM 的 view.lua 第 2、5 行。独立 launch 创建栈和跨页面栈尚未串联。
- 证据分别在 `D:/NeLuaJ-Test/runtimeFramework/native/smoke/lowMemory-1797413041269`、`D:/NeLuaJ-Test/runtimeFramework/native/smoke/lowMemory-1797413122605`，含 installed.log、memory.txt、分版日志及服务端请求。配套 SHA-256，IDE `607298a119d087f5efe8dcddd9e57b281f99d6dadd82d2a814d49ac8405fa1a3`，Builder `a15575f613ecf01e1edcbd2cfa7172394bc4d29d0145ccd16f9e6901032431db`，模板 `851f6421de8de27bae6abaad6a52bfd42573b4f4bc3243bfa460c8f86f685ef6`。

## 2026-12-16 混合编译取消与页面负载

- JDK 21 离线串行，compiler 228、runtime-core 16、runtime-async 12、runtime-host 85、native-ide 27，含 Gradle 复用结果，368 项无失败或跳过。覆盖预算边界、取消、嵌套闭包行号及二元运算的元方法。原发射器可能把算术未命中的内部 null 传给调用者，已修正。
- Android 14 x86_64 只读 NeLuaJ_UI。phone 探针由运行中的 D8 首次轮询触发取消，随后同进程重编译并加载。逃逸闭包运算失败保留 counter.lua 第 3 行。独立验证 Builder 取消按钮，16 个选中模块，状态为打包已取消，缓存无新增 APK，工作目录为空。另将 counter.lua 第 3 行改成 Class 不支持的 require，打包失败，返回 IDE 点定位后为 counter.lua 第 3 行第 1 列。
- 真实 LuaPage 宿主，合成请求，每版 12 轮 × 8 个轻量任务，逆序及重复回复。96 个恢复、关页取消 8 个、资源释放 200 次，迟到回调无效。回复到再次等待 P50/P95 为 Debug 400/774 µs、R8 3/10 µs，关页 519/260 µs。进程 Java 堆（前/挂起/关闭后）为 Debug 2513/2531/2511 KiB、R8 2309/2347/2281 KiB。进程内名为 LuaCoroutine 的线程分别为 0/1/0 和 1/1/0，受前序探针影响。单次观测不能推断稳定加速比。未测真实网络和低内存设备 PSS。
- IDE、Builder、模板及 Mixed5 导出 APK 通过 check_native.py，安装后 SHA-256 一致，点击后 Mixed 39 变为 Mixed 42。日志和探针哈希见 `D:/NeLuaJ-Test/runtimeFramework/native/smoke/fifth-1797412104006` 的 installed.log、分版日志和界面记录。
- SHA-256，IDE `5e6d20cbc204c97fa95eaf29a6c6c7c564fdedb8874e66c93df6f7f126e01c8e`，Builder `95e4db879ba495a36080d65dc1848982eec975751d457f0e00ea3b9174e81e9d`，模板 `ecc61bc8e375092cbe51182f17f24887a68ec0eae783425ecad7a6a3cd3adb1a`，导出 APK `61f1230171b24a466a56353c3b919e0a76994de7ecc757882e2763086fece1cb`。

## 2026-12-16 手机混合编译和取消开销

- JDK 21 离线串行，compiler 220、runtime-core 16、runtime-async 12、runtime-host 85、native-ide 27，含 Gradle 复用结果，共 360 项，无失败或跳过。[构建步骤](../../tests/runtime/pipeline/README.md#原生双包历史)。使用上节同版本 Build Tools 34.0.0 D8（8.2.2-dev）。
- Android 14 x86_64 只读 NeLuaJ_UI。独立 phone 探针从三份源码生成两个 Class 和一个 VM 模块，D8 输出 2264 B，连同前端及 VM 发射单次 1612 ms，加载后闭包返回 39、42。仅测启动前取消。
- 同一设备新建独立测试目录 Mixed4，IDE 打包交给 Builder，模板 7 个 DEX 逐字节保持，classes8.dex 仅包含 counter 和 step 两个生成类。main.lua 走 VM，APK 安装后 SHA-256 一致，启动显示 Mixed 39，点击 Increment 后为 Mixed 42。check_native.py 四包通过。使用实验签名。
- 轻量任务每版预热 32 个，随后每轮 256 个，共三轮。Debug 的进程 Java 堆中位数（基线、活动、挂起、取消后）为 2444、2554、2546、2444 KiB，R8 为 2271、2381、2371、2270 KiB。取消到完成回调 P50/P95/P99 分别为 Debug 4282/6849/7058 µs、R8 2885/3451/3534 µs。两版各释放 768 次。采样请求 GC，取消计时窗口内不主动请求。结果仅描述该模拟器上的标量任务，不代表 PSS、单任务固定成本或与平台协程的性能对比。
- 证据目录 `D:/NeLuaJ-Test/runtimeFramework/native/smoke/dexMixed-1797411442683`。IDE `1526365345c965efbecea3c73963cdc5589fc11f9bf6e3e3bfb9070e2fa86375`，Builder `b1f09055676a868db2a1da456c8eaa5d933e79bcc43473108e5dd9531068cdcf`，模板 `a65efa6f0e2d108ce73702d999879a5879626a3ba0840003251bacc18f76e0c1`，导出 APK `edf5372653b3992f1144b4c1e8edb1bbeacd17adfd2b6297b89eeb3e0567912f`。三份探针哈希见 installed.log。

## 2026-12-16 调用、页面与手机 D8

- 离线串行，JDK 21，启用 neluaDirectCards。compiler 215、runtime-core 16、runtime-async 12、runtime-host 85，共 328 项，含 Gradle 复用结果，无失败或跳过。涉及可调用对象、共享捕获、跨挂起点写入、异常恢复及页面子作用域。
- Android 14 x86_64 只读 NeLuaJ_UI，安装前无探针包，安装后核对 SHA-256。[复现步骤](../../tests/README.md#双后端与任务宿主)。Debug 和 R8 均通过 LIGHT_PAGE_OK、SCHEDULED_FLOW_OK、DYNAMIC_DEX_OK 及页面重建检查。单槽 LuaPage 运行预注册程序，局部闭包等待外部回复后回写，返回 42、false、nil。第二次挂起时关页，两个请求各清理一次，晚到回复无效。
- 独立 phone 变体使用 Build Tools 34.0.0 的 D8 8.2.2-dev，JAR SHA-256 `d43c8a94c9b1f1da1a7cc49c32b81e8cee1708b37ee8b530a81a0688222b42c0`。桌面发射单个 Class（2359 B），设备在内存中生成 DEX（2288 B），校验加载器归属及闭包连续返回 39、42。单次模拟器编译 338 ms，仅作记录。已测启动前取消，未测运行中取消、内存峰值、多文件及手机端源码转 Class。
- 证据目录 `D:/NeLuaJ-Test/runtimeFramework/native/smoke/phoneDex-1797410985980`。Debug `12ed15aa12d1c7edbe1b627feca6f1e0c6a574d28a9b5d44bcfdcfd140a751d2`，R8 `9beb052b214f19957b11ba22eca58dc2be3c987cbc5a0a77af0068b0c3d06145`，phone `bec73ac162192e343526b07f03478c797ed287f32cc894b41c68fa8cad3f116c`。
- 另行构建 Debug 并通过 check_native.py，未重新安装产品包。IDE `ea848da7bba8ee4ae1d3dd96c579c9beeebc403e95aa6e6cc80e5e2334364dff`，Builder `c975858008e952e463dc2f3b8fa7d288cd5cd25e34567434bba850a0b8e67009`，模板 `c08ff861c50b949a3d48984d1d94bde5681e56a2646b2ec042b9d56b075e3775`。

## 2026-12-16 共享控制流与轻量任务调度

- JDK 21 启动离线串行构建，启用 `neluaDirectCards=true`。compiler 209 项通过，runtime-core 16、runtime-async 12、runtime-host 82 项复用 Gradle 最新成功结果，合计 319 项，无跳过。差分测试覆盖共同子集，通用迭代器仍不在动态 Class 支持范围。
- [Android 探针步骤](../../tests/README.md#双后端与任务宿主)使用仓库内 nelua-host.jar。Android 14 x86_64 只读 NeLuaJ_UI，安装前无探针包，安装后核对 SHA-256。Debug 和 R8 均通过 DYNAMIC_DEX_OK（含数值 for、continue、break）、LIGHT_TASK_OK（挂起 1024、恢复 1023、取消 1）、SCHEDULED_FLOW_OK（跨线程回复，释放 4 次），另有 Java、VM、压力及页面重建标记。日志目录 `D:/NeLuaJ-Test/runtimeFramework/native/smoke/flowProbe-1797410564731`。
- 探针 Debug `550170774e15c34c56484e0e0182d7cfe1ab28fb47538c09c59c02d1884c3368`，R8 `02d9b4cd76748af8f7452bdd1f4a2f95361fe9667a00f59690b032c576ac73a8`。
- 配套 Debug 重新构建并通过 check_native.py。IDE `641756384f17892f8a7a7e269163bfbbec120226c526632d8a7ea50ca3e5cec7`，Builder `ca2f07647eb0752cbd2fb141c5b0b501fc59e704fe6eb262f201c0c1ed51822d`，模板 `d6bd5e313262f553af0e6a3d3556378b4605c0fc668201b79feec94f37e80da7`。本轮仅安装探针，Class 由桌面生成并转 DEX，未测手机端 D8，也未切换默认页面调度器。

## 2026-12-16 共享编译器与跨包错误定位

JDK 21、SDK 37.2 离线串行。language 99、compiler 191、native-ide 27、本体 NeLuaRunTest 与 NeLuaProjectTest 29 项通过。runtime-host 82 项输入未变，复用此前结果。覆盖模块别名与 init 排序、诊断字段及过期修订、跨模块返回类型、4096 层变参尾递归、清理边界，以及动态 Class 嵌套解构、循环与槽复用。移动源码后强制重编译 Kotlin 任务，排除旧增量缓存。Builder 使用配套产物构建通过，指定迁移前手机编译器 JAR 时 verifyNeLuaPhonePair 按预期拒绝。

Android 14 API 34 x86_64，NeLuaJ_UI 只读启动。BatchError 从 main.lua 引用 feature，feature/init.lua 第 4 行使用 128 个插值孔触发寄存器上限。Builder 显示文件与行号，返回原生 IDE 后点定位，标题显示 init.lua 与 4:1。另一工程 DirectPhone16 在内置进程和独立冷启动后均从 DIRECT 6 点击至 DIRECT 7。独立启动前强停 IDE 和 Builder。四包 check_native 通过，Runtime 模板与独立包均为 7 个 DEX、1536 个类。使用 Debug 实验签名，未验升级、真机、完整多页恢复或手机 Class 编译。

| 产物 | SHA-256 |
| --- | --- |
| Native IDE Debug | `1cf8c6bd82b257ffcf082b7016a053d88039f3dac9b6d1b4546b4b6200e08b3b` |
| Builder Debug | `743e19b5b1cbdbebec05d6a1c0e47b336f681102e9e4fbd4f9d5ee3f61956148` |
| Runtime 模板 | `b8347926b5424fdb8811f95f36ac5d5decf91fe00272277db593af68a66a2be5` |
| DirectPhone16 APK | `d6729617e9e232f328ce376c46e7efe2670642c757c5399fb4d6d57e6c294af0` |

## 2026-12-16 手机原文快照与独立安装

JDK 21、SDK 37.2，按[双包流程](../../tests/runtime/pipeline/README.md#原生双包历史)串行构建。language 89、compiler 185、native-ide 27、本体 NeLuaRunTest 与 NeLuaProjectTest 28，共 329 项通过，无跳过。含原始缓冲、协议错配和直接编译失败不回退。

Android 14 API 34 x86_64，NeLuaJ_UI 只读启动。新建独立测试目录 DirectPhone16，两模块使用类型标注、箭头函数、泛型循环、continue、复合赋值、try/finally、插值和布局。内置运行显示 DIRECT 6，点击变为 DIRECT 7。经 IDE 打包按钮交给 Builder，取回实验签名 APK，设备与本地哈希一致，apksigner 验证 v2/v3。安装后强停 IDE 和 Builder，独立冷启动和点击结果一致。check_native 核对四包通过，模板与成品均为 7 个 DEX、1536 个类，未带手机编译器。main.luac、panel.luac、modules.list 与桌面 project --direct 逐项 SHA-256 一致，probe.txt 与输入一致。

| 产物 | SHA-256 |
| --- | --- |
| Native IDE Debug | `16fc36a91a1cffb3dbd860587e999cb27ad426ff79b70328202653b02e239fc5` |
| Builder Debug | `7f197b3d8a317fe308d151c173edb5de94545c2a5e62ece4ebe17ab96ed3d282` |
| Runtime 模板 | `b8347926b5424fdb8811f95f36ac5d5decf91fe00272277db593af68a66a2be5` |
| DirectPhone16 APK | `0f6fe53f3b9daf14a0763e3203f52c9679fe55bd8f807b54b006c3a3a1fee1ff` |

仅测配套 Debug 版本。未验证发行签名、旧发行包升级、实体设备或 API 26。源码输入为 nelua-2，宿主标记保持 nelua-1。

## 2026-12-16 直接字节码工程与宿主

JDK 21 离线串行，启用 `-PneluaDirectCards=true`。编译器 183 项、runtime-host 82 项通过，无跳过。首次集成暴露单参数箭头函数误捕获自身参数，修正共享绑定边界并增加嵌套闭包回归。复跑编译器和 application-frontend 编译，宿主输入未变，复用前次通过结果。

覆盖泛型迭代关闭、异常和延迟清理、开放结果空安全调用、插值、模块缺失拒绝发布与错误行号。CLI 对卡片工程分别执行带 `--direct` 的 check、project、bundle，再执行 verify。逐一核对四个模块在工程输出、Bundle、Gradle 卡片输出及宿主测试资源的 SHA-256，均一致。StudyFlowTest 在 JVM 使用实际页面和模块加载器，模拟 Android 控件、存储与页面结果，覆盖目录选题及保存失败。未更改手机默认路径，未做设备或 APK 验证。

## 2026-12-16 直接字节码的模块与任务

JDK 21 离线串行执行 `:compiler:test :compiler:installDist`，编译器 166 项通过，无跳过。其中 DirectVmTest 15 项覆盖闭包共享及关闭、表批量写入、嵌套解构、调用参数与结果调整等。AsyncApplicationTest 使用 LuaPage 单槽执行直接生成的 async 函数，验证冷启动、请求暂停、恢复及 nil 多返回值。

用 vm-direct 单独编译 samples/lua-cards 的 main、ui、study/deck、catalog。在裸 VM 中以二进制模式加载四个产物，临时驱动提供模拟 UI、模块表、卡片和存储响应。首页、翻面、下一张、标记掌握依次得到 `Q1,A1,Q2,true`。未执行目录页，未验证真实网络、工程打包或 Android 安装。

## 2026-12-16 直接生成 Lua 字节码

JDK 21 离线串行。语言 89、编译器 157、原生 IDE 27、本体筛选 LuaAst、LuaSyntax、NeLua 相关测试 27，共 300 项通过，无跳过。按最终测试集计数。覆盖跨模块字符串键、动态 Class 共享捕获与递归、LightTask 局部函数嵌套等待与取消。新增 [DirectVmTest](../../compiler/vm/src/test/java/com/nekolaska/compiler/DirectVmTest.java) 7 项，用独立裸状态以二进制模式加载，核对数值边界、赋值、循环、短路、行号和拒绝行为。CLI 验证 vm-direct 产物及拒绝覆盖。扩展数值 for、拼接和 when 后重跑语言与编译器并重建原生 IDE。

原生 IDE Debug SHA-256 `c5a5320c4e8cc933f224adcc9f9541e993ed534d776ce7b4b6e292d55195c1cc`。复用前次 Builder 与模板通过三包检查。本轮未做设备或 D8 验证，手机尚未接入 vm-direct。

## 2026-12-16 嵌套字段与循环恢复

JDK 21 离线串行。语言 87、编译器 145、原生 IDE 27、本体筛选 LuaAst、LuaSyntax、NeLua 相关测试 27，共 286 项通过，无跳过。覆盖嵌套字段失效、显式可空变量赋值、循环控制变量只读、动态 Class 嵌套循环和轻量任务整数 for 的挂起恢复及溢出。补入 if、when 表达式后重跑编译器，计数按最终测试集统计。

原生 IDE Debug SHA-256 `d78009bef52d8b38e4ebbd09dbf3350dcc721dde94367030fb65cfa627b95f44`。复用原 Builder 和模板通过三包检查。仅 JVM 验证动态 Class 与轻量任务，未复测 Android。

## 2026-12-16 表字段、分支收窄与位运算

JDK 21 离线串行。语言 82、编译器 139、原生 IDE 27、本体筛选 LuaAst、LuaSyntax、NeLua 相关测试 27，共 275 项通过，无跳过。覆盖跨模块表字段交集和失效、稳定局部量的复合判空、位非独立 IR 和 VM 元方法、动态 Class 的方法调用与空安全，以及 LightTask 嵌套循环暂停恢复、整数移位边界与除零。

原生 IDE Debug SHA-256 `c978ab0aec7d410666038162568208da08430ac00fdee310aeb99bedee36122c`。复用前次 Builder 和模板通过 check_native.py 三包检查，未重建 Builder。动态 Class、LightTask 仅在 JVM 验证，手机仍走 VM。设备待办沿用[框架接续位置](08-framework.md#接续位置)。

## 2026-12-16 可变参数与动态表尾

JDK 21，离线串行。语言 76、编译器 132、原生 IDE 27、本体筛选 LuaAst、LuaSyntax、NeLua 相关测试 27，共 262 项通过，无跳过。覆盖固定参数检查、跨模块末尾调用展开、变参作用域与挂起活跃性。JVM 上用 PhoneBundle 编译带默认参数及方法转发的展开源码，与桌面编译字节码逐字节一致，并执行该模块验证尾 nil。动态 Class 与 VM 对照空元组、括号截断和表内 nil 间隔。帮助重新生成并通过检查。

原生 IDE Debug SHA-256 `515e460af7ea47a27f28be09b35dd4256fbf7543c8858fba21804f79d277cf89`，与前次 Builder 和模板通过三包 check_native.py。未重建 Builder，未上机验证 ART 或重新打包安装。

## 2026-12-16 工作区身份与返回值转发

JDK 21 离线串行构建原生 IDE Debug，SHA-256 `534359cf6ed00081e6bf24591417fa6e21ef23e766aeb8adf0e4919303df238e`。与上一条原生安装记录中的 Builder 和空白模板通过三包 check_native.py，协议 `nelua-1`。本轮未重建 Builder，未进行设备复测。

JVM 共 246 项通过，无跳过。语言 74、编译器 130、原生 IDE 27、本体仅 LegacyProjectCopyTest 与 NeLuaTemplateTest 15。覆盖跨模块转发、括号截断、循环依赖与失效，十六进制整数回绕、浮点指数和实际 VM 返回值，以及替换同名工作区后的 ZIP 导入与迁移拒绝、取消新建、图片后缀统一。系统选择器与实际图片解码仍待集中设备验证。

## 2026-12-16 原生编辑器与独立安装

Android 14 AVD，原生 Debug 双包，仅使用本机私有测试工程 NvCase。首次新建后编辑器在构造工具栏时提前访问查找面板而崩溃，工程已写入。修复后覆盖安装并重新打开，查找可用。将计数初值改成 70 并保存，内置运行与手机 Builder 导出的 `com.example.counter` 首次点击都显示 71。模板首屏文本独立设为 0。系统提示需授予未知来源安装权限，保留原设置，按 Builder 显示的 SHA-256 核对原包后用 ADB 安装。未验证系统安装确认流程。

冲突前快照 `D:/NeLuaJ-Test/runtimeFramework/native/smoke/NvCase-conflict.lua` 与磁盘 SHA-256 一致（`7d528adf7be6e5fccf543e54893f876e144956ff7808b26dc3fa4f32473b0f0e`）。缓冲输入 709，外部追加 `--88`。保存提示版本冲突，磁盘哈希未变。确认重新读取后查找 88 命中第 12 行。无效包名定位到 nelua.json 第 3 行，已恢复原配置并核对哈希。标题栏行号滞后，后改用光标事件，已构建，待下次设备核对。

JDK 21 离线 JVM 测试通过，语言 72、编译器 129、原生 IDE 25，无跳过。包含预声明函数相互递归、捕获和跨模块多结果实参检查。光标修正后重跑原生 IDE 单测和 Debug 组装。两次四包 check_native.py 均通过，协议 `nelua-1`。

| 产物 | SHA-256 |
| --- | --- |
| IDE 设备验证 | `ad78c9c434f00ee5a79f363615d26cdf45362853134debcc7feb11ba1a74c793` |
| IDE 光标修正后 | `954e855ee7afbd46bf863ffaffea89bfc01b17b267d5e7a9f501b3dbf6f5a159` |
| Builder | `c91352dd24186756c40a08d5f315b3612ceb9ec79394ef65fe7a67d82e15f999` |
| 空白模板 | `5af41668169159926f274220bde25405bb2c560b6452309e1f932c574c08426b` |
| NvCase | `ffe6102716c05c99d2775fd7b8ce4168f1c03b9b046cd659df932cb420d3d9e2` |

## 2026-12-16 原生 IDE 与空白模板

基于本体 `96725f1` 和 Builder `cf3e54e` 的未提交工作区。Windows、JDK 21、SDK 37.2，离线串行构建。[原生双包](../../tests/runtime/pipeline/README.md#原生双包历史)使用仓库内 `:runtime-android:jar`，本体本轮同时启用 `neluaEmbedded` 对照。原生 IDE 和旧宿主 Debug 组装、Standard Kotlin 编译、Builder Debug 组装通过。语言 71、编译器 126、宿主 82、原生 IDE 25、本体 845 项 JVM 测试通过，无跳过。Lua 70 套通过，帮助目录修改后重跑 TestHomeShell 通过。帮助生成及文档清单通过。

发现旧模板目录残留桌面样例字节码，新增构建校验已拒绝该旧输入。模板和混合构建现已分目录。新版三项产物通过 check_native.py 检查，协议 `nelua-1`，Builder 内嵌模板与本次空白模板一致。apksigner 验证三者调试证书 SHA-256 均为 `7cb152cda58b2a29922ab2e7762e134065189f0b183b65eb28cc0fbdcee704f7`。

| Debug 产物 | SHA-256 |
| --- | --- |
| native-ide-debug.apk | `3890c44cf0eb8c8b86ff6d1db050a1d8afd41c683ee228061a3809295b61cfbd` |
| Builder-2026-12-16_13_31_58-1.3.4.APK | `c91352dd24186756c40a08d5f315b3612ceb9ec79394ef65fe7a67d82e15f999` |
| bundle-runtime-debug.apk | `5af41668169159926f274220bde25405bb2c560b6452309e1f932c574c08426b` |

本轮未启动设备，未做发布签名或远端 CI。下一轮从[接续位置](08-framework.md#接续位置)集中联验，不沿用旧宿主的设备结论。

## 2026-12-16 双包协议与主题

工作区基线本体 96725f1、Builder cf3e54e。D:/NeLuaJ-Test/runtimeFramework/gate，内置运行 Debug，Android 14 NeLuaJ_UI。离线串行构建。语言 7、编译器 126、宿主 71、核心 6、异步 12、应用 67 项 JVM 测试通过，语言、核心和应用为定向集。另通过 TestHomeProjects、TestHomeConversations。未保存文本、跨模块 UTF-16 错误位置与过期版本拒绝由 JVM 覆盖，未实点错误跳转。

1. [配套检查脚本](../../tests/runtime/pipeline/check-pair.ps1)核对三份 APK 的 nelua-1 标记和模板字节摘要，替换为上一批 Builder 后按预期失败。IDE 与 Builder 的 Debug 证书摘要相同。
2. 设备先仅更新 IDE，从首页继续 AAFlow。旧 Debug Builder（99ef8514 开头）被拦截，提示需更新至配套协议。覆盖安装本批 Builder 后，内置运行切换深色，输入框、列表、按钮可读。手机打包结果摘要与取回文件一致。通过 adb install -r 覆盖安装，桌面启动 com.neluaj.flowcheck，深色结果一致。main.lua 复测前后摘要相同。截图见 smoke/old、night、packed、standalone.png。
3. 仅测同调试签名和样例的实验签名。未测外置 Runner、发行升级、系统安装界面或持久数据迁移。

| 文件 | SHA-256 |
| --- | --- |
| ide.apk | ced3f160da3aaf4accf38609b824d68e6bb02815149ddf6c9e7a9ee300f32170 |
| builder.apk | 18830ce40f2beec55c274ff4e74dee1d887e77beb80ce7da89891b9430136163 |
| 内置模板 | ee297c078bcf68e6fafc218cbbe7dd147e94d19bdda746aaa486d2dbb5601a03 |
| smoke/AAFlow.apk | 876971adaccb9258c7bec841ddf04b4ce8bea61ee4247fee914746433dd0418f |

## 2026-12-16 跨模块分析与页面状态

证据目录 `D:/NeLuaJ-Test/runtimeFramework/flow/`。283 项 JVM 测试通过，含 compiler 全部 125、runtime-host 70、runtime-async 12、runtime-core 6、language 7、IDE 63。另通过 TestHomeProjects、TestHomeConversations。IDE 和 Builder Debug 签名一致，内嵌模板与独立构建逐字节一致。IDE 和模板 DEX 均含 PageDocuments、LayoutState 和文件读取请求。

| 文件 | SHA-256 |
| --- | --- |
| ide.apk | `b69cb121d325091f0de43a7c34b05fea66176858f8cb1ce86b73e52057492a48` |
| builder.apk | `99ef8514077c54feadd49e7dca55992d4ab507a73070ee7125c53861f9f4eddc` |
| assets/nelua-template.apk | `1b3d6298ff481bcaf6b4f272b5202eb692e940c2dc4e900754b2b84063fa7168` |
| smoke/AAFlow.apk | `9a453458791f87f813a70173f92a00f0427a31dfde37b84582317ab460ebf90d` |

Android 14 AVD。写入夹具前保留工程与安装包清单，确认测试文档无同名冲突。原生工程扫描显示 AAFlow，内置运行选择列表第 2 项，标题显示 Row 2。输入框追加数字 74 后切换资源主题，显示 Night 和 Kept74。用系统选择器读取自建 16 字节文本，显示 Flow document OK。手机 Builder 生成独立包，摘要与页面一致，aapt 只列出 INTERNET。独立包同样读取成功，滚动到第 3–5 项，点击第 4 项后切换主题仍保留滚动位置。截图见 smoke 下 home、row、night、document、packed 和 standalone 系列。

实测限制：未指定 textColor 的 Input 仍用浅色窗口的黑色文字，深背景下对比度不足。列表行仍用内置颜色。ui.theme 只解析资源变体，不能替代系统控件着色。新增动态 Class 指令只做 JVM 对照，未在 ART 复测。临时选取图片、跨页缓存命中和大图片内存压力未实测。

## 2026-12-16 控件与页面请求

证据目录 `D:/NeLuaJ-Test/runtimeFramework/widgets/`。JVM 定向 167 项通过，含 language 1、compiler 19、runtime-host 66、runtime-core 6、runtime-async 12 和 IDE 63。TestModuleCompletion 通过。两份最终 Debug 包签名一致，Builder 内嵌模板与独立构建逐字节一致，IDE 与模板 DEX 均包含 PhotoView 和 PageRequests。

| 文件 | SHA-256 |
| --- | --- |
| ide.apk | `c12b6a5fd109972580d7431a2f8f06971e2d5a460d4debc8c9c7e073713cfcab` |
| builder.apk | `496b5fe91e0d9aa4a7269f43e4979f5c3539c365dd3ab2e1c245d916d7c54075` |
| assets/nelua-template.apk | `c8aa0203215f77562b4e042ee907c9370cefe974e171d31689a4698f3a1909b4` |
| before-zoom/ide.apk | `790101ff25d0464c339a94d4004c38a319bdaa702ea3ccf2b810c18cf2766e0f` |
| before-zoom/builder.apk | `b3f8b11279a817e0cac01a450808b937e45ed1f976711def1658139f3e32e0f1` |
| smoke/AAWidget.apk | `8937867b8e1067a682da2e58a750fa071714dce9380169b6a92e020cfdc89d09` |

Android 14 AVD，预先记录同名目录和应用检查。用 before-zoom 双包从手机 IDE 打开独立夹具 AAWidget，Builder 生成独立包，SHA-256 与界面一致。aapt 只列出 INTERNET 和工程配置的 CAMERA。独立应用显示带主题的绿色加粗标题、尺寸和图片。动态换图成功，系统文件选择返回 cancelled，随后拒绝相机权限返回 denied，页面仍能交互。未授予相机权限，未读取个人文件。

初测发现系统动画倍率为 0 时双击无缩放，临时启用动画后可放大，已恢复 AVD 原设定。最终双包重建后用内置运行复测，动画倍率为 0 时双击放大、再双击复位通过，见 smoke/initial、disabled-zoom、disabled-reset。未用最终模板重打夹具，未实测双指手势、选择文件成功分支、同意授权和重建回调。高分辨率分块、持久 URI 授权和运行中切换主题未实现。

## 2026-12-16 工程资源贯通

证据目录 `D:/NeLuaJ-Test/runtimeFramework/resources/`。109 项 JVM 测试通过，含 runtime-host 54、runtime-async 12、PageJavaContextTest 6、LayoutTemplateTest 2、IDE 资源与布局等 5 个测试类 35 项。另通过 TestModuleCompletion。两份 Debug 包签名一致，Builder 内嵌模板与独立构建逐字节一致，IDE 和模板 DEX 均含 ResourceArchive、LayoutConfiguration 和 LuaResources。

| 文件 | SHA-256 |
| --- | --- |
| ide.apk | `43089ad0e7122b6a092a232fae7b6c646f52d86d42240adb91d81cac12414fc1` |
| builder.apk | `55f30e48f46b441cb7782b2bd6c4f1fd97833474df14aaacdf4e3a44718e418d` |
| assets/nelua-template.apk | `9b501be4242021ed415ac47fdcf804067538b076c22110aaa5f54080750f7e12` |
| smoke/AResSmoke.apk | `9a5045ffda4513bdfb3fef1933124dd035dbc3793c0ec05c9edef42733492d14` |

Android 14 AVD，英文环境。预先记录同名工程与包名检查，推入独立夹具 `smoke/AResSmoke`。从首页打开 main.lua，内置运行和手机 Builder 输出的独立安装包均显示英文覆盖标题、默认状态文本、蓝色文字、尺寸和图片；切换开关后显示 Changed OK。独立包摘要与 Builder 页面一致，前台包名为 com.neluaj.ressmoke。布局助手从 res/layout/main.lua 正确预览资源并保留 pending 初值。截图见 smoke 下 preview、runtime、event、pack、independent、independent-event。未在设备上切换夜间模式、验证资源补全点选或复测上一批的页面重建与同包名存储。

## 2026-12-16 回调与试运行隔离

证据目录 `D:/NeLuaJ-Test/runtimeFramework/hardening/`。JVM 共 79 项通过，含 runtime-host 49、runtime-async 12、PageJavaContextTest 6、NeLuaRunTest 与 NeLuaProjectTest 合计 12。覆盖满队列和挂起期间连续 1,000 次输入只保留最新待处理值、点击顺序、异常后继续交付、解绑与重绑、子页面请求归属及工程路径标识。

IDE 与 Builder Debug 签名一致。Builder 内嵌模板与单独构建的模板逐字节一致，IDE 和模板 DEX 均含 PageChanges、PageResults 与 bindLatest。IDE 两份内置语言帮助与生成文件一致。

| 文件 | SHA-256 |
| --- | --- |
| ide.apk | `4302b72c0a8dd1162b4a3de6832ce4e554373ab677c81c14dea81d85e2a69f87` |
| builder.apk | `5d9af10356968df68d9aad509488bd44e58ecfe3bd19de18ae69a99859c41a4d` |
| assets/nelua-template.apk | `0c297c0ed86aae0db1961d839c510b9f0876bb5a9715f1e4fae4006a2b41be1f` |

本批未重装设备。待集中验证快速输入后解绑、回调报错后继续操作、页面重建与迟到结果、同包名工程存储隔离。重建只保留请求标识和可交付的标量结果，不恢复旧 Lua 闭包。旧版按包名保存的试运行数据保留，不自动迁移。

## 2026-12-16 表单事件与工程图片

证据目录 `D:/NeLuaJ-Test/runtimeFramework/forms/`。JVM 定向 28 项通过，覆盖页面代理、二进制资源边界、布局快照、属性与渲染规则、预览路径及模板。Debug 双包签名一致，Builder 内嵌模板与独立构建逐字节相同。IDE 和模板 DEX 均包含 LayoutImages、ImageAsset 和 FormEvents。

| 文件 | SHA-256 |
| --- | --- |
| ide.apk | `84af20a7919fe595130407e723829b46f2054adf55a44245273219905b91ad35` |
| builder.apk | `6a3ed748156101e4a22d40c989b1cbc3d94889a48ac3e9795354b5c8f47da509` |
| assets/nelua-template.apk | `86a8a7e79f4ec58f027dbcdd949aa38214b873f0f379d92826b1b66cf91a63a1` |
| smoke/FormSmoke.apk | `fca69e1513eb39a5a46aa8e79bc12e10f0066a73f26ac75c8c3ab482bd9e5eaf` |

只读 NeLuaJ_UI，Android 14 x86_64。先记录 pre-files.txt，使用临时工程 smoke/FormSmoke。IDE 内置运行显示本地 PNG，输入 729 后标题同步。关闭开关会禁用输入框、取消复选框并显示 OFF。手机 Builder 实验签名导出并经系统安装，安装包摘要与 Builder 一致。停止 IDE 和 Builder 后，独立应用输入 814 与切换开关结果一致。程序回写未触发 echo，手动勾选才显示 echo。两次离页均记录 Page released。见 smoke/event.png、standalone.png、manual.png 和 screen.log。

未做 JPEG/WebP 的设备解码、旋转和解码期间离页竞态、输入法组合文本压力或静态预览弹窗的图片设备验证。未包含普通类 override、主题资源限定符或动态图片重绑。

## 2026-12-16 计数器从新建到独立安装

Android 14 x86_64 只读 NeLuaJ_UI，使用[两份内置运行 Debug](../legacy/HOME_VALIDATION.md#2026-12-16-android-14-长列表与图片回归)及下节 builder.apk。新建 demo3，仅有 nelua.json 配置。首份 IDE 信任运行后点击计数从 0 到 1。移出临时补全与图片夹具后，用修复版 IDE 调起 Builder，首次授权安装来源后经系统安装器安装。打开后停止 IDE 和 Builder，前台为 com.neluaj.demo3/com.nekolaska.ui.LuaScreenActivity，两次点击计数到 2。安装后的 base.apk 与 Builder 报告的 SHA-256 一致，均为 `ff000969bb48909dad90b7edc35344933e9172b126b2e3bb3d265ef53e5bbc75`。实验签名，非发行包。

证据在 `D:/NeLuaJ-Test/runtimeFramework/bridgeLayout/smoke/`，含 pristine、built.png、standalone.png、demo3.apk。此次未测配置修复、布局属性补全、双配置迁移或页面退出竞态。

## 2026-12-16 页面接口代理和布局属性

JVM 选测 52 项通过（runtime-core 9、runtime-host 9、compiler 6、app 28）。覆盖多方法表与缺失方法、同步布尔和整数、对象身份、异步返回拒绝、共享闭包分别解除、排队后解除、关页失效。布局覆盖五种控件与可用父项、属性候选和运行时规则对照、中文及 emoji 前缀下的键名修复、重复 ID、动态输入和诊断设置。

产物保存在 `D:/NeLuaJ-Test/runtimeFramework/bridgeLayout/`。内置运行 IDE 与 Builder 的 Debug 签名验证通过且证书一致。Builder 内嵌模板与单独构建逐字节一致。IDE 和模板 DEX 均含 PageJavaContext.Event、releaseProxy 和 LayoutSpec.Property。以下为 SHA-256。

| 产物 | SHA-256 |
| --- | --- |
| ide.apk | `3c7db296e4a043245ee1bfae7556769cc23460e69834ad3d8d0104c0aa5c7953` |
| builder.apk | `96ceedbbe7f686f554be79e621200b508fe95d8c3c7ba191348cad7c960d252b` |
| Builder 内 assets/nelua-template.apk | `46cc18a004ea3f8b11c3d65f913933222a2e0f8bb4dc71070c05dda2fe8a15f0` |

本轮没有安装或运行 Android 应用。待真机核对中文输入法、点按修复与撤销、旋转和退出时的迟到事件，以及手机导出 APK 的独立运行。默认接口方法调用和普通类 override 仍未开放。

## 2026-12-16 单配置工程

[工程配置](09-project-build.md#工程配置)的 JVM 选测 25 项通过，覆盖配置解析、静态旧字段、工程快照、运行交接和编辑器 JSON 检查。Lua 行为套件 70 组分批通过，包含新模板只写 JSON、旧模板、双配置差异和新工程入口。首次全套测试发现模拟环境缺少新读取器，补齐后最后单跑 TestHomeConversations 通过。

内置运行 IDE、Builder 和独立模板 Debug 构建成功。三份 DEX 均检出 ProjectConfig，双包证书一致，Builder 内嵌 APK 与独立模板逐字节一致。下表为 `D:/NeLuaJ-Test/runtimeFramework/config/` 对应产物的 SHA-256。

| 产物 | SHA-256 |
| --- | --- |
| ide.apk | `5819ac0e648657e1d3ef33d14349f87383923611b0f80f0809b9d58fa347d285` |
| builder.apk | `2922f033a360e4ebea0d07948bbdada5d248e6125e90c8e2c70a4a2d938826c2` |
| Builder 内 assets/nelua-template.apk | `8b18fda329be863056aa7def1965541a50af38159e59595b9620e4fd7468d11e` |

未连接设备。待验证 Android 实际创建、配置修复、双配置详情、内置运行、导出安装及旧工程入口。设备复测先保留冲突前快照。
