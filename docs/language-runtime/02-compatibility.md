# 候选内核、兼容性与迁移

[总览](README.md) · [第一批实验](01-first-batch.md)

## 旧核心的维护与退出条件

**迁移目标为新主线只包含 NeLua，LuaJ++ 由最后一套旧版承接。** 当前源码仍处于双路径开发期，以下为发行目标。优先保留源码可迁移性，不要求新版长期装载两套 VM。是否另发有限兼容工具取决于实际项目差异。

1. **旧版已封存。** 维护者确认 Legacy 已发布。[归档记录](legacy-freeze.md)列出两仓发布提交、三个本地安装包摘要和证书指纹。新功能只进入 NeLua 主线。
2. **迁移 IDE 自身。** 先把宿主服务从具体 Application 类拆出，迁移启动、工程管理、Sora 的 Lua 回调与表、布局、任务、Java 桥和设置。IDE 自身与用户工程分别创建状态和模块缓存。把当前 RunActivity 的快照、错误回传和页面管理复用在非导出的内部试运行入口，保留外部 Runner 做开发对照。
3. **迁移 Builder。** 将旧工程配置读取、编译器和旧底包交接从新发行变体移出。新主线复用手机编译、独立 Runtime 模板、资源合并与签名验证。对新 APK 检查旧 VM 类、旧编译器和旧底包均未混入。
4. **旧工程入口。** 新版可浏览、备份并只读检查旧源码，列出旧语法、Java 绑定、插件、动态加载和宿主 API 差异。迁移写入副本，保留原件。只有旧字节码时指向旧版工具链。禁止运行失败后自动换引擎重跑。
5. **验证后切换。** 用两仓干净检出验证旧版可重建、新版可脱离旧核心启动和打包。先评估升级与并存策略，同包名覆盖前备份工程、设置和用户签名材料。旧 APK 归档不能代替数据迁移，也不能保证原地降级。旧版保持封存，新版应用身份另行确定。逐项替换条件见[旧实现退出清单](12-ide-tools.md#旧实现退出清单)。

**信任边界。** 内置运行建议使用独立进程处理崩溃和退出。Android 的[进程配置](https://developer.android.com/guide/topics/manifest/activity-element#proc)与[应用沙箱](https://source.android.com/docs/security/app-sandbox)是两层机制。同包私有进程仍可访问本应用数据。只显式运行可信工程，不自动执行导入的代码，不把签名材料交给脚本。需要独立应用身份时可走导出安装或保留外部隔离工具。

## 为什么先评估 luajvm

2026-12-15 独立审阅上游 [5ab07663c5cec6866caf2f7fb2b5e101cd008a7d](https://github.com/zhihulite/luajvm/tree/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d)。以下是源码结论，不能据此判定旧插件可加载、Android 可用或性能更高。

| 已观察到的设计 | 对本项目的影响 |
| --- | --- |
| [项目说明](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/README.md)以 Lua 5.5.1 为基线，提供纯 Java 内核、Android 兼容制品和宿主框架。[许可文件](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/LICENSE)标明 MIT | 优先验证核心与必要兼容层。若分发衍生代码，逐项核对并保留上游、Lua 和第三方许可声明 |
| [Parser](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/luajvm-core/src/main/java/org/luajvm/compiler/Parser.java) 解析期间调用 CodeGen | 现有 IDE AST 仍有独立价值。先测试标准源码展开，后续再比较直接生成目标指令的维护成本 |
| [LuaVM](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/luajvm-core/src/main/java/org/luajvm/vm/LuaVM.java) 有循环优化，仍使用对象值。[性能文档](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/docs/performance.md)讨论 HotSpot 和 C 对照 | 上游微基准不能说明 Android ART 上比 LuaJ++ 快。重点测真实表访问、闭包、回调与分配 |
| [LuaThread](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/luajvm-core/src/main/java/org/luajvm/core/LuaThread.java) 通过线程和条件变量协调挂起与恢复 | Android 平台线程的数量、栈内存和取消后释放必须实测，参见[任务设计](04-async.md) |
| [Android 适配说明](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/docs/android-compat.md)涉及 JDK 21、字节码重写、API 24 签名检查和线程 SPI | 单拿兼容 JAR 时要补齐并验证 Android 线程提供者，检查压缩后服务注册。完整宿主还涉及定制 Material，保持现有 UI 依赖隔离 |

## Java 互操作的首要差异

以下对照描述固定上游原版。[本地内核](../../runtime/core/README.md) 已修复整数重载截断、补齐加载器快照和按 Class 身份解析。IDE 和候选 VM 共用固定与可变参数数量检查及已知整数的匹配成本。IDE 只调整签名提示顺序。实际转换与重载选择由运行时决定。已验证页面代理的外部 void 事件和状态内同步返回，旧插件和显式签名仍待验证。

建议把候选定位为可替换的编译执行后端。先复用其反射、重载和参数转换，宿主掌握类解析、对象寿命、回调调度与兼容策略。仅在下列对照失败且不能通过公开入口修正时，再估算维护上游补丁的成本。

[LuaStandard](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/luajvm-core/src/main/java/org/luajvm/LuaStandard.java) 的 `standardGlobalsWithJava()` 才安装 Java 桥。`standardGlobals()` 仍装载 IO、OS 和 Debug，不能当作沙箱。编辑分析不创建这两种环境。使用 [JavaLib](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/luajvm-core/src/main/java/org/luajvm/bind/JavaLib.java) 的 `forGlobals(g).setLuaContext(ctx)` 为每个状态显式提供 [LuaJavaContext](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/luajvm-core/src/main/java/org/luajvm/spi/LuaJavaContext.java)，避免由进程共享的 SPI 实例持有页面。上下文提供代理和方法重写能力，单独设置它无法统一所有类查找路径。

| 对照顺序 | 源码差异与要验证的行为 |
| --- | --- |
| 1. 接收者 | 本体 [JseBridgeTest](../../legacy/app/src/test/java/org/luaj/lib/jse/JseBridgeTest.java) 的 `javaMembersRequireDotCalls` 要求点调用成功、冒号调用失败。上游 [JavaApiContractTest](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/luajvm-core/src/test/java/org/luajvm/test/JavaApiContractTest.java#L337) 用冒号，[JavaMethod](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/luajvm-core/src/main/java/org/luajvm/bind/JavaMethod.java) 评分跳过首参。用同一个 StringBuilder 分别测点、冒号、取出方法再调用。优先在 Java 包装层处理绑定，不能全局替换源码中的点号。 |
| 2. 加载器 | 本体 [LuajavaLib](../../legacy/app/src/main/java/org/luaj/lib/jse/LuajavaLib.java) 发布加载器快照和代次。候选 `import` 经过 `bindClassForName`，可遍历加载器，失败回退到 `require`，只按短名写全局。`bindClass` 和 `newInstance` 默认走 `Class.forName`，包查找另有缓存。[JavaClass.forName](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/luajvm-core/src/main/java/org/luajvm/bind/JavaClass.java#L107) 在同一 Globals 内按类名缓存，键不含加载器。用两个加载器的同名类切换顺序并复测所有入口、别名及旧对象身份。首次原型固定每个状态的加载器集合，未验证热切换前不开放旧工程。 |
| 3. 参数与返回 | 对照 [MemberSupport](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/luajvm-core/src/main/java/org/luajvm/bind/MemberSupport.java) 和 [Coercion](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/luajvm-core/src/main/java/org/luajvm/bind/Coercion.java)，记录实际命中的 Java 签名与结果。覆盖超出 int 的 long、nil 与接口、数组与可变参数、Kotlin object 和 companion。候选 JavaLib 的注册表没有本体的 `luajava.method`、`constructor` 和 `iterate`，显式签名不能降级成自动评分。 |
| 4. 回调与插件 | 先用接口代理验证同步布尔返回、异常、迟到回调和注销，再评估类重写。仅跨边界传宿主拥有的数据和可失效的对象句柄。直接引用 `org.luaj.*` 的插件无法仅靠 `org.luajvm.*` 满足二进制链接，保留旧引擎入口，另测不依赖引擎类型的普通 Java 插件。 |

**已确认的迁移阻塞**　[固定夹具](../../tests/runtime/RuntimeProbe.java) 实测候选 `JavaOOMethod` 接受点调用、冒号和取出方法后调用。旧桥拒绝冒号。更严重的是 `JavaMethod.Overload` 用参数的 Java 类匹配上次命中的签名，但 `Coercion` 对 int 的评分还取决于整数范围。同一接收者先传 1、再传 4294967297，第二次仍选 int 并得到 1。仅在临时副本禁用缓存读取后恢复 long。详见[对照表](01-first-batch.md#实测结果)。下一步验证反向顺序、字符串数值、浮点和 userdata，先为依赖值的评分禁用缓存或重算，不能只把 long 边界加入键就宣称修复。旧桥的 StringBuilder 小整数也出现字符转换，需单列兼容差异。

## Android 依赖与分发检查

- 只在隔离原型验证 [luajvm-core-android](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/luajvm-core-android/build.gradle) 的重写 JAR 和 `sniffArtifact`。本体 minSdk 26，上游 API 24 签名检查仍有排除项，不能代替 D8、R8 和 ART 验证。[完整 Android 模块](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/luajvm-android/build.gradle) 还会带入 AndroidX、Glide、PhotoView、DexMaker 和[定制 Material](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/gradle/libs.versions.toml)，暂不接入。
- 单独使用 JAR 时需提供 `CoroutineThreads` 服务。上游默认实现调用 `Thread.ofVirtual()`。本地已将其移到 JVM 专用源集，Android 测试 JAR 只含平台线程提供者。在初始化 LuaThread 前完成服务打包，在压缩前后断言 `LuaThread.coroutineThreadsIsVirtual() == false` 并真实挂起、恢复。另核对 [AndroidLuaConfig](https://github.com/zhihulite/luajvm/blob/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/luajvm-android/src/main/java/org/luajvm/android/engine/AndroidLuaConfig.java) 的平台配置及显式 Java 上下文。详见[任务计划](04-async.md)。
- 上游 AndroidLuaConfig 的 `compatGlobal` 是进程级可变配置，控制 `global` 是否保留为关键字。应在每个 Globals 编译前固定工程方言，将配置纳入缓存键，避免切换工程影响已有会话。
- 固定提交根 LICENSE 为 MIT，署名 2026 zhihulite。引入分发物前记录重写 JAR 哈希、补丁和依赖清单，保留版权及许可全文。另核对移植的 Lua 源码、测试数据和实际打入包内的第三方组件各自的来源与声明。

## B 阶段 · 决定是否投入迁移

- **语义**　对比整数溢出与位运算、浮点、字符串、nil、多返回、闭包、元方法、协程和错误栈。标准模式以目标 Lua 版本为准，兼容模式以现有工程行为为准。差异分类为缺陷、规范差异、未支持或待确认。
- **宿主**　以 [JseBridgeTest](../../legacy/app/src/test/java/org/luaj/lib/jse/JseBridgeTest.java) 为起点，选一个 Java 重载、一组同名动态类、一次 UI 回调与一次销毁后迟到的回调。核对线程、异常、对象身份和释放。盘点直接引用 org.luaj 的 Java 插件，源码兼容与二进制链接分别评估。
- **性能**　同一设备、构建类型、脚本、预热和输入下，对比初始化、编译加载、运行、Java 往返、峰值内存、线程数和包体。记录样本数、中位数、波动和异常值。提前约定可接受的资源预算，不能用桌面成绩替代设备数据。
- **维护**　统计必须修改的上游文件、补丁用途和升级时需重复的操作。核实编译器、字节码、线程 SPI 和桥接层能否独立测试。用已有可用设备完成取样，无需恢复 API 26 任务。

| 观察结果 | 建议 |
| --- | --- |
| 核心可用，差异可由宿主适配解决 | 固定上游版本，维护薄适配层 |
| 核心可用，仅少量稳定修改不可避免 | 评估独立分支，记录每个补丁、回归样例和同步方式 |
| 主要困难来自方言、插件或过渡成本 | 维持 LuaJ++，继续共享前端。重写 VM 也不能直接解决这类问题 |
| 有明确无法绕开的执行模型限制 | 仅对该瓶颈做自研原型，与同一基准对照，再决定是否扩大 |

## C 阶段 · 产物与回退

同级仓库的 `../NeLuaJ+Builder/app/src/main/java/com/nekolaska/data/BuildOptions.kt` 定义 AS_IS、DEBUG、STRIPPED。保留现有值和旧布尔映射。引擎、方言、调试信息与底包分别记录。AS_IS 中也可能有旧二进制。

`utils/CompileUtil.kt` 使用 JsePlatform、Prototype、DumpState 和 TRY_LOOP_TRANSFER_ABI。新旧字节码不能假定互通。构建前核对引擎标识、格式版本、模块依赖和底包能力。未知格式或缺能力时明确失败，保留工程原件。

按[底包清单](../legacy/RUNTIME_INVENTORY.md)分别验证 IDE 和可选 Standard 的导出、回执、证书、DEX、独立启动与旧工程重建。试验工程在启动前选定同一引擎，禁止跨引擎传递函数或表。出现异常后禁止自动切换重跑，以免重复网络请求或文件写入。回退依赖保留的源码、旧配置和旧底包，仅有新字节码时无法承诺逆转换。
