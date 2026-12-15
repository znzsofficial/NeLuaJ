# NeLua 语言与运行时

2026-12-15 · 共享前端与独立 JVM 内核已落地 · 正式 Android 宿主仍使用 LuaJ++

**当前决定是维护一份可逐文件对照的核心源码。** [双引擎对照](01-first-batch.md#实测结果) 的上游反例仍可复现。本地内核已修复整数重载截断，并统一动态类查找。保留上游编译器、VM 和标准库，暂不接入上游 Android UI。设备成本和旧工程兼容仍待实测。

[同源工程试运行与独立打包](../../tests/runtime/pipeline/README.md)已贯通 Sora、APPLICATION、隔离 Runner、手机 Builder 和独立 Runtime，保留电脑端 Gradle 模块。正式 LuaJ++ 入口仍可用。新版计划将试运行内置到 IDE，只分发 IDE 和 Builder，旧核心由[最终旧版组合](02-compatibility.md#旧核心的维护与退出条件)承接。

## 按问题阅读

| 想了解什么 | 入口 |
| --- | --- |
| 第一次发布哪些功能，何时可以发布 | [NeLua 0.1 Preview 目标](07-preview.md) |
| 接下来按什么顺序开发 | [七条开发线与接续位置](08-framework.md) |
| 直接编写代码 | [开发者入门](../manual/language.md) · [AI 速查](../ai/NELUA.md) |
| 哪些旧版安装包已归档 | [Legacy 封存与签名记录](legacy-freeze.md) |
| 当前语法、后续语法及示例 | [方言与类型](03-language.md) |
| 老项目、旧字节码和迁移 | [LuaJ++ 维护策略](02-compatibility.md#旧核心的维护与退出条件) |
| 异步回调、挂起与取消 | [任务契约](04-async.md) |
| AST、IR、VM、Class 与 IDE 分工 | [编译器架构](05-compiler.md) |
| 测过哪些设备和产物 | [验证记录](06-validation.md) |
| 为什么选择这个内核 | [首轮对照实验归档](01-first-batch.md) |

## 已接入的模块

| 模块 | 依赖和职责 | 边界 |
| --- | --- | --- |
| [language](../../language/build.gradle.kts) | JVM 17。共享词法、AST、绑定、类型标注、现代语法和模块规则，保留原 AST 包名 | app 与 compiler 共用。快照、增量复用、项目缓存和 UI 仍属 app |
| [application-frontend](../../application-frontend/build.gradle.kts) | JVM 17。IDE 和 CLI 共用 Kotlin 的绑定与 VM 文本发射源码 | 不打入 ASM、候选 VM、桌面 CLI 或轻量任务执行器 |
| [runtime-core](../../runtime-core/README.md) | JVM 21。固定 luajvm 上游源码，保留许可和本地差异 | 无 Android 依赖，Android 适配产物供 Runner、实验 Builder 和独立 Runtime 使用。Java 桥先沿用上游 bind 层 |
| [compiler](../../compiler/README.md) | JVM 21。共享 language 与 runtime-core，提供工程快照检查、预编译和单文件 CLI | VM 字节码、整数 Class、动态 Class 和标量轻量任务。实验 Builder 已消费 [Bundle](../../compiler/README.md#现代方言与-builder-交接) |
| [runtime-async](../../runtime-async/build.gradle.kts) | JVM 17。TaskScope 管理排队、超时、取消与清理 | 无 Android、Lua 依赖 |
| [runtime-host](../../runtime-host/README.md) | JVM 21。连接任务作用域与候选内核 | 页面共享状态和独立 Worker 分开创建，Android 控件由应用管理 |

手机端由 [NeLuaProject](../../app/src/main/java/com/nekolaska/editor/NeLuaProject.kt) 检查当前缓冲、依赖和资源版本。[RunSnapshot](../../language/src/main/java/com/nekolaska/language/RunSnapshot.java) 传递兼容文本与资源。Runner 在自身进程加载，手机 Builder 使用 [PhoneBundle](../../phone-compiler/src/main/java/com/nekolaska/language/PhoneBundle.java) 编译后合并到独立模板。电脑端 Bundle 与手机快照是两种交接格式。

**长期保留两条执行路径**　VM 解释执行，以及直接生成 JVM Class 后按需交给 D8。两者共用[局部 IR](05-compiler.md#编译器与多后端)。已用[独立测试 APK](06-validation.md#2026-12-15-双后端与任务宿主) 验证 D8、R8、真实挂起与页面重建。完整 Lua 仍走 VM。禁止把桌面 JAR 直接打入 Android。

## 应用入口

[Lua 卡片](../../samples/lua-cards/README.md) 是首个独立应用。学习页和目录页各持有一个 Lua 状态，只传题号。四份 Lua 模块已由 APPLICATION 前端检查、链接和预编译。Lua 通过通用控件接口创建界面，HTTP 请求出错后页面可继续使用。应用级 LuaRuntime 持有模块包和类加载器。LuaPage 独占一个 Globals、模块缓存和代理上下文。页面任务以独立 LuaThread 保留调用栈，挂起后允许同页事件更新共享状态。独立 Worker 每项重新创建 Globals。不要将闭包、Table 或页面对象发送到 Worker。生命周期、限制与取消顺序见[宿主契约](../../runtime-host/README.md)。

## 与现有工作的衔接

按[主路线图](../DEVELOPMENT_ROADMAP.md)与[编辑器说明](../HOME.md)，开发版已有 AST、绑定、增量解析、变量分析、精确语法诊断和问题列表。保留编译器回退及插入建议验证。继续推进已有的 nil 访问、拼写和不可达分析，用它们检验共享前端能否表达不确定性。先复用既有测试，不重复做诊断 UI。

目前最有价值的拆分点是语法前端与编辑器宿主之间的依赖。把严格编译、容错编辑和静态分析分开消费同一份语法信息。编辑器只读、有界，分析期间不执行工程代码。编译器需要独立的语义检查，不能把补全候选当成类型证明。

## 目标结构

```text
工程方言 + 源码 → 共享词法、语法树、名称绑定、源码位置
                    ├─ 编辑分析 → 诊断、重构、导航、Sora
                    └─ 严格检查 → 局部 IR ┬─ 兼容源码 → VM 字节码
                                          └─ 整数与动态值子集 → JVM Class → D8 → DEX
Android 宿主 → 引擎适配接口 → 候选 JVM 内核 + Java 桥
                         └→ 现有 LuaJ++ 编译与加载路径
```

VM 后端会重新解析展开后的标准 Lua，Class 后端直接读取绑定结果。局部整数函数、递归、比较分支和循环已通过[双后端对照](06-validation.md#2026-12-15-工程编译与通用宿主)。并行推进 [IDE 工程检查与现代语法](05-compiler.md#ide-接入顺序)。
