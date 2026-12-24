# NeLua 语言与运行时

**当前接续 [原生开发入口与 LuaDrawable](26-native-ui.md#原生入口收整)。** [开发交接](../HANDOFF.md#压缩后先读) · [原始架构十项对照](24-post-a8-plan.md#原始架构十项目标对照) · [最新产物与分批覆盖](06-validation.md#当前开发检查点) · [已验的草稿修复](06-validation.md#b5-设备重开与同文草稿)。[分析与兼容展开](05-compiler.md#分析与兼容展开)、[结构化类型与绑定 IR](05-compiler.md#结构化类型与绑定-ir)、[JVM 调用计划与发射](05-compiler.md#jvm-调用计划与发射)已有定向回归。

已交付的语言与后端能力见[函数签名](03-language.md#函数签名与返回元组)、[跨文件类型](03-language.md#跨文件类型)、[同步 try](16-execution.md#同步-try)和[数值循环累加](16-execution.md#数值循环累加)。验证范围见[分批记录](06-validation.md#验证索引)。

Java 混编已进入维护。按需查[平台设计与实验](25-java-platform.md)、[八题版与真实依赖](06-validation.md#b33-八题版与真实依赖)、[现行编译边界](16-execution.md#java-源码接入边界)和[容量边界](23-product-review.md#project-limits)。早期批次与[A8 后架构复盘](24-post-a8-plan.md)用于追溯决策和验证条件。

原生页面：[控件与菜单参数](10-host-interop.md#原生属性读取与菜单形参) · [系统返回](15-android-pages.md#c1-返回与宿主转发) · [工具栏](15-android-pages.md#菜单与工具栏事件) · [外部结果](15-android-pages.md#通用外部-activity-结果) · [异步函数组合](04-async.md#原生页面的-taskgather) · [超时和取消](04-async.md#整组超时与主动取消)。

原生 IDE 使用 Sora 和 NeLua，内置打包器及 Lite、AndroidX、Material 三档模板。[第十九批](06-1216-ide.md#2026-12-16-第十九批三档-runtime)已在 Android 14 验证三档独立安装。旧 `:app` 仍依赖 LuaJ++，由[封存版本](legacy-freeze.md)承接旧工程。

本地维护可对照上游的内核源码，保留前端、VM 和标准库。早期[双引擎对照](01-first-batch.md#实测结果)记录的整数重载截断已在本地修复。

## 按问题阅读

| 想了解什么 | 入口 |
| --- | --- |
| 第一次发布哪些功能，何时可以发布 | [NeLua 0.1 Preview 目标](07-preview.md) |
| 从哪里接手、接下来做什么 | [开发交接](../HANDOFF.md#压缩后先读) · [工作顺序](../DEVELOPMENT_ROADMAP.md#当前工作顺序) · [历史批次](08-framework.md#接续位置) |
| Legacy 功能保留哪些，新界面先做什么 | [差距清单](13-ide-inventory.md) · [IDE 产品设计与重构顺序](14-ide-product.md) |
| 工程配置、Builder、Runtime 版本和手机 D8 | [工程与构建](09-project-build.md) |
| 原生开发入口、兼容 ui、共享属性、响应式原型 | [原生页面入口与响应式布局](26-native-ui.md)（设计稿） · [当前可用的绘制接口](../manual/language.md#原生绘制与主题取色) |
| 页面、任务、数据服务、接口实现和 override | [应用宿主与 Java 桥](10-host-interop.md) |
| 布局助手、资源、主题和 API 参考 | [布局与资源](11-layout-resources.md) |
| IDE 迁移、旧实现清理、调试和插件 | [IDE 与开发工具](12-ide-tools.md) |
| 直接编写代码 | [开发者入门](../manual/language.md) · [AI 速查](../ai/NELUA.md) |
| 哪些旧版安装包已归档 | [Legacy 封存与签名记录](legacy-freeze.md) |
| 原始规划还差什么、首发范围和语法示例 | [原始规划对照](03-language.md#原始规划对照) · [首发清单](03-language.md#现代语法的实施顺序) |
| 老项目、旧字节码和迁移 | [LuaJ++ 维护策略](02-compatibility.md#旧核心的维护与退出条件) |
| `await` 在哪里可用、哪些任务能并发 | [等待与并发的边界](04-async.md#等待与并发的边界) · [原生异步事件验收](15-android-pages.md#原生异步事件的验收约定) |
| AST、IR、VM、Class 与 IDE 分工 | [编译器架构](05-compiler.md) |
| 为什么保留 VM、哪些模块编进 DEX、如何保证试运行与安装一致 | [运行与打包决策](16-execution.md) |
| 何时值得编译、如何测量跨端调用与控制手机构建成本 | [AOT 性能设计](20-aot-performance.md) |
| 当前评审取舍与早期优化依据 | [当前排期](../DEVELOPMENT_ROADMAP.md#当前工作顺序) · [底层优化路线与早期方案复核](21-runtime-optimization.md) |
| LuaJC 的调用约定、闭包捕获与控制流如何借鉴 | [LuaJC 源码对照](17-luajc.md) |
| 第二十五批后还有哪些首版差距 | [首版差距复盘](18-first-preview-review.md) · [第二十六批](08-framework.md#第二十六批) |
| 如何核对手机端 D8 来源和许可文件 | [离线工具链](19-d8-toolchain.md) |
| Sora 源码、替换构建与各 Runtime 随包声明 | [编辑器和运行时分发材料](22-platform-notices.md) |
| 测过哪些设备和产物 | [验证记录](06-validation.md) |
| 为什么选择这个内核 | [首轮对照实验归档](01-first-batch.md) |

## 历史验证

- [12 月 17 日：原生页面、迁移与发行演练](06-1217.md)
- [12 月 16 日：工作台、单包迁移与三档 Runtime](06-1216-ide.md)
- [12 月 16 日：语言、宿主与编译实验](06-1216-runtime.md)
- [12 月 15 日：双后端与早期应用](06-1215.md)

## 已接入的模块

| 模块 | 依赖和职责 | 边界 |
| --- | --- | --- |
| [language](../../language/frontend/build.gradle.kts) | JVM 17。共享词法、AST、类型标注、现代语法、语义事实和模块规则 | 工程快照与跨文件缓存由 IDE 消费，Android 界面独立维护 |
| [application-frontend](../../compiler/application/build.gradle.kts) | JVM 17。IDE 与 CLI 共用绑定 IR、控制流和编译准备；[phone-compiler](../../compiler/phone/build.gradle.kts) 负责直接 VM 发射 | 兼容文本按需展开，直接路径不依赖生成的 Lua 文本 |
| [runtime-core](../../runtime/core/README.md) | JVM 21。维护 Lua VM、值模型、Java 动态桥与上游差异 | 无 Android 依赖。Android 适配产物供内置运行及独立模板使用 |
| [compiler](../../compiler/vm/README.md) | JVM 21。提供桌面 CLI、编译与后端差分测试，复用共享前端 | [class-compiler](../../compiler/jvm/build.gradle.kts) 直接发射 JVM Class，经 D8 进入 DEX。实验 Builder 的 Bundle 交接保留作历史对照 |
| [runtime-async](../../runtime/async/build.gradle.kts) | JVM 17。TaskScope 管理排队、超时、取消与清理 | 无 Android、Lua 依赖 |
| [runtime-host](../../runtime/host/README.md) | JVM 21。连接任务调度与 Lua 状态，另有 Android 宿主源码集 | 协程页面、主线程原生页面和独立 Worker 分开管理 |

手机端由 [NeLuaProject](../../ide/editor/src/main/java/com/nekolaska/editor/NeLuaProject.kt) 检查当前缓冲、依赖和资源版本。[RunSnapshot](../../language/frontend/src/main/java/com/nekolaska/language/RunSnapshot.java) 传递工程源码和资源。新版 `native-ide` 内置 `embedded-runner` 和 `pack-ui`，独立应用来自 `runtime-template`，详见[新版单包](09-project-build.md#新版单包)。历史独立 Runner、Builder 和电脑端 Bundle 只在对应记录中使用。

**当前执行方式。** [按模块自动选择](16-execution.md)保留 VM 回退。用户可选纯 VM，协程页还支持显式模块清单。工程 Java 与外部库仍需 D8。无 D8 构建用于内部回归。桌面 JAR 不直接打入 Android，早期[独立测试 APK](06-1215.md#2026-12-15-双后端与任务宿主)仅证明当时的样例。

## 应用入口

[Lua 卡片](../../samples/lua-cards/README.md) 是首个独立应用。学习页和目录页各持有一个 Lua 状态，只传题号。四份 Lua 模块已由 APPLICATION 前端检查、链接和预编译。Lua 通过通用控件接口创建界面，HTTP 请求出错后页面可继续使用。应用级 LuaRuntime 持有模块包和类加载器。LuaPage 独占一个 Globals、模块缓存和代理上下文。页面任务以独立 LuaThread 保留调用栈，挂起后允许同页事件更新共享状态。独立 Worker 每项重新创建 Globals。不要将闭包、Table 或页面对象发送到 Worker。生命周期、限制与取消顺序见[宿主契约](../../runtime/host/README.md)。

## 与现有工作的衔接

新版编辑器的实现见[工作台现状](14-ide-product.md#android-工作台现状)，交互改进按[高频操作复验](14-ide-product.md#高频操作复验)记录操作成本。旧版[编辑器说明](../legacy/HOME.md)只作 Legacy 对照。

目前最有价值的拆分点是语法前端与编辑器宿主之间的依赖。把严格编译、容错编辑和静态分析分开消费同一份语法信息。编辑器只读、有界，分析期间不执行工程代码。编译器需要独立的语义检查，不能把补全候选当成类型证明。

## 目标结构

```text
工程方言 + 源码 → 共享词法、语法树、名称绑定、源码位置
                    ├─ 编辑分析 → 诊断、重构、导航、Sora
                    └─ 严格检查 → 局部 IR ┬─ 直接发射 VM 字节码
                                          └─ 整数与动态值子集 → JVM Class → D8 → DEX
Android 宿主 → NeLua Runtime → 页面状态、任务与 Java 桥
Legacy 归档 → LuaJ++ 编译与加载路径
```

手机工程主路径从绑定结果直接发射 VM 字节码，保留源码展开作兼容对照。Class 后端复用绑定结果。局部整数函数、递归、比较分支和循环已通过[双后端对照](06-1215.md#2026-12-15-工程编译与通用宿主)。
