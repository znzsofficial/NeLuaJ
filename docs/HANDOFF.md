# NeLuaJ+ 开发交接

## 压缩后先读

**2026-12-24 · 下一批：[原生入口收整与 LuaDrawable](language-runtime/26-native-ui.md#原生入口收整)。** 先查[两仓状态](#先打开正确的目录)、[正式顺序](DEVELOPMENT_ROADMAP.md#当前工作顺序)和[最近验收](language-runtime/06-validation.md#当前开发检查点)。本次压缩前只调整后续设计和文档。`LuaDrawable`、`screen.state` 和 `screen.bind` 尚未在新版实现。

**开发基线。** 主仓 `527b9d6e` 已含两轮 UI、B5 第一批及文档，[CI 51566990012](https://github.com/znzsofficial/NeLuaJ/actions/runs/51566990012) 第二次通过。Builder `6470bda`。此后 B5 测点、原生手册与 Legacy 目录隔离、L4 自绘 View 原型和新排期同属一次开发检查点。以实际 HEAD 和对应 CI 为准，后续提交需新授权。模拟器已关闭。

**已验边界。** B5 [草稿恢复与冲突](language-runtime/06-validation.md#b5-设备重开与同文草稿)、[单文件重跑](language-runtime/06-validation.md#b5-单文件重跑实测)、[六本原生手册](language-runtime/06-validation.md#b5-原生手册验收)均已有定向证据。L4 [单个自绘 View](language-runtime/06-validation.md#l4-受控绘制-view)只验 Lite 内置交互、宿主模板类与导出编译。近期独立安装证据仍早于这些改动，未验 ARM64。

**接续边界。** [两轮 UI](language-runtime/14-ide-product.md#新版-ide-界面改进)和 B5 首批已在本地合稿，手册与离线帮助已同步。复测按[新菜单路径](manual/phone-project.md#文件草稿与恢复)定位；旧脚本依赖常驻底板、顶栏保存或「+」时须先修订副本。保留 [PRODUCT.md](../PRODUCT.md) 的交互约束。按[原始架构十项对照](language-runtime/24-post-a8-plan.md#原始架构十项目标对照)跟进未完成项。已验阶段按需补测，暂不重做 UI 或发行收尾。

### 本次压缩后的源码入口

1. 先看 [LuaUi](../runtime/host/src/android/java/com/nekolaska/ui/LuaUi.java) 的 `synchronousAccess`、`drawable`、`loadlayout`，以及 [PageEnvironment](../runtime/host/src/android/java/com/nekolaska/ui/PageEnvironment.java)、[PageController](../runtime/host/src/android/java/com/nekolaska/ui/PageController.java) 的注册与授权。对照[当前绘制示例](manual/language.md#原生绘制与主题取色)和 [API 契约](ai/api.json)。
2. 复用 [PageDrawable](../runtime/host/src/android/java/com/nekolaska/ui/PageDrawable.java) 的画布恢复、透明度、重入与同步代理。每实例新增独立画笔，不复用内部图层画笔。原生页 `LuaDrawable` 用 `(canvas, paint, width, height)`，兼容双参数；原 `ui.drawable` 保留 `(canvas, width, height)`。沿用 [同步代理反例](../runtime/core/src/test/java/com/nekolaska/runtime/SynchronousProxyTest.java)。不需要为 Drawable 生成 View 子类。
3. 首批可并行只读梳理 [Java 属性规则](language-runtime/26-native-ui.md#共享属性规则)，第二批再实现。之后按路线图先补 C1，再验证 [screen.state 与 screen.bind](language-runtime/26-native-ui.md#推荐的响应式写法)。不把设计样稿当作当前 API，已验单文件缓存和 L4 子类无需重做。

### B5 重跑复测入口

| 单文件重跑 | 先看代码 | 要回答的问题 |
| --- | --- | --- |
| 草稿和输入 | [EditorCommands.launch](../apps/ide/src/main/java/com/nekolaska/ide/EditorCommands.kt) → [EditorSession.snapshot](../apps/ide/src/main/java/com/nekolaska/ide/EditorSession.kt) → [NeLuaRun.prepareDirect](../ide/editor/src/android/java/com/nekolaska/editor/NeLuaRun.kt) → [NeLuaProject](../ide/editor/src/main/java/com/nekolaska/editor/NeLuaProject.kt) | 当前缓冲和另一个标签未保存的正文是否进入同一快照？记录输入、确认、取消与交接边界 |
| 运行与导出 | [RunSnapshot](../language/frontend/src/main/java/com/nekolaska/language/RunSnapshot.java) → [RunPage](../runtime/runner-shared/src/main/java/com/nekolaska/runner/RunPage.java) 的 `compileLinked` / [PhonePack](../ide/packager/src/main/java/com/nekolaska/apk/PhonePack.kt) 的 `compileExport` → [PhoneBuild](../compiler/android/src/main/java/com/nekolaska/compiler/PhoneBuild.java) | 记录 `:nelua` 与 `:builder` 的进程身份、资源处理与[用户代码摘要](../compiler/android/src/main/java/com/nekolaska/compiler/UserCodeDigest.java)。同一 APK 内的两个进程各有内存缓存 |
| 编译复用 | [BuildReport](../compiler/android/src/main/java/com/nekolaska/compiler/BuildReport.java)、[PhoneBundle](../compiler/phone/src/main/java/com/nekolaska/language/PhoneBundle.java)、[VmChunkCache](../compiler/phone/src/main/java/com/nekolaska/language/VmChunkCache.java)、[MixedPack](../compiler/jvm/src/dex/java/com/nekolaska/compiler/MixedPack.java)、[DexImageCache](../compiler/jvm/src/main/java/com/nekolaska/compiler/DexImageCache.java) | 区分省发射、省绑定、整份 D8 命中和仍要执行的工作。先读报告，再补缺少的时间点 |
| 反例与测量 | [VmChunkCacheTest](../compiler/vm/src/test/java/com/nekolaska/language/VmChunkCacheTest.java)、[DexImageCacheTest](../compiler/vm/src/test/java/com/nekolaska/compiler/DexImageCacheTest.java)、[PhoneBuildTest](../compiler/android/src/test/java/com/nekolaska/compiler/PhoneBuildTest.java)、[旧 VM 探针](../tests/runtime/art/VM.md) | 先做同包无改动对照，再核对单模块草稿、撤销、仅资源变化和依赖删除。把编译报告与首次交互分开记录 |

### 多标签恢复回归入口

按工程身份和相对路径对照，保存首次重开前的工程与私有状态副本。重开会更新导航记录。复用测试目录时另起子目录，不覆盖 A8 证据。

| B5 环节 | 源码 | 对照用例 |
| --- | --- | --- |
| 打开工程与恢复标签 | [EditorSession](../apps/ide/src/main/java/com/nekolaska/ide/EditorSession.kt) → [DocumentDeck](../apps/ide/src/main/java/com/nekolaska/ide/DocumentDeck.kt) · [DeckHistory](../apps/ide/src/main/java/com/nekolaska/ide/DeckHistory.kt) | [DeckHistoryTest](../apps/ide/src/test/java/com/nekolaska/ide/DeckHistoryTest.kt) · [DocumentDeckTest](../apps/ide/src/test/java/com/nekolaska/ide/DocumentDeckTest.kt) |
| 正文、基准版本与冲突 | [EditorDocuments](../core/workspace/src/main/java/com/nekolaska/io/EditorDocuments.kt) · [DraftJournal](../core/workspace/src/main/java/com/nekolaska/io/DraftJournal.kt) · [DraftCopies](../apps/ide/src/main/java/com/nekolaska/ide/DraftCopies.kt) | [EditorDocumentsTest](../core/workspace/src/test/java/com/nekolaska/io/EditorDocumentsTest.kt) · [DraftJournalTest](../core/workspace/src/test/java/com/nekolaska/io/DraftJournalTest.kt) |
| 活动项与选区 | [DocumentBinding](../apps/ide/src/main/java/com/nekolaska/ide/DocumentBinding.kt) · [EditorTabs](../apps/ide/src/main/java/com/nekolaska/ide/EditorTabs.kt) · [DocumentContents](../apps/ide/src/main/java/com/nekolaska/ide/DocumentContents.kt) | [DocumentContentsTest](../apps/ide/src/test/java/com/nekolaska/ide/DocumentContentsTest.kt) · [手机端恢复说明](manual/phone-project.md#文件草稿与恢复) |

先在 `:native-ide` 与 `:workspace-core` 选相关测试。对照无改写、仅改干净项、外改有草稿项。将标签恢复、正文可恢复性和磁盘是否被覆盖分开判定。若原行为符合保护规则，先补证据，不以凑齐 16 个标签为修复目标。细节见[待验场景](language-runtime/14-ide-product.md#现有反例与待验场景)。

### 最近已验的原生宿主与异步

以下只在改动涉及相应模块时查阅。C1 返回、菜单、外部结果及 L4 属性读取已分批验证；L5 的 `Task.gather` 支持原生页等待、双参数启动、整组超时和取消。`Task.all` 仍只组合宿主请求。两批 L5 的设备档位不同，三档未签名模板的 DEX 检查不代替独立安装。

| 先核对 | 实现 | 现有反例 |
| --- | --- | --- |
| 页面归属与同步回调 | [OwnerLuaPage](../runtime/host/src/main/java/com/nekolaska/host/OwnerLuaPage.java)、[PageSession](../runtime/host/src/android/java/com/nekolaska/ui/PageSession.java)、[PageController](../runtime/host/src/android/java/com/nekolaska/ui/PageController.java) | [生命周期](../runtime/host/src/test/java/com/nekolaska/host/OwnerLuaPageTest.java)、[等待与销毁](../compiler/vm/src/test/java/com/nekolaska/compiler/OwnerAsyncEventTest.java)、[请求交付](../runtime/host/src/test/java/com/nekolaska/host/OwnerRequestsTest.java) |
| 内置与独立 Activity | [LuaScreenActivity](../runtime/host/src/android/java/com/nekolaska/ui/LuaScreenActivity.java)、[RunActivity](../runtime/runner-shared/src/main/java/com/nekolaska/runner/RunActivity.java)、[SupportRunActivity](../runtime/runner/src/main/java/com/nekolaska/embedded/SupportRunActivity.java) | [ProbeL4](../tests/runtime/pipeline/ProbeL4/main.lua)、[多页样例](../samples/lua-releases/phone/main.lua)。`SupportRunActivity` 有独立转发路径 |
| 子页和系统结果 | [PageRequests](../runtime/host/src/main/java/com/nekolaska/ui/PageRequests.java)、[PageResults](../runtime/host/src/main/java/com/nekolaska/ui/PageResults.java) | [请求冲突与恢复](../runtime/host/src/test/java/com/nekolaska/ui/PageRequestsTest.java)、[请求码](../runtime/host/src/test/java/com/nekolaska/ui/PageResultsTest.java) |
| 名称、绑定和 IDE | [ApplicationNames](../language/frontend/src/main/kotlin/com/nekolaska/language/ApplicationNames.kt)、[CompilerInput](../compiler/application/src/main/kotlin/com/nekolaska/compiler/CompilerInput.kt)、[RuntimeReferences](../ide/editor/src/main/java/com/nekolaska/editor/RuntimeReferences.kt) | [工程模式](../apps/ide/src/test/java/com/nekolaska/editor/NativePageAccessTest.kt) · [属性读取](../apps/ide/src/test/java/com/nekolaska/editor/NativePropertyReadTest.kt) · [菜单形参](../apps/ide/src/test/java/com/nekolaska/editor/NativeMenuInferenceTest.kt) |
| 返回、菜单和外部 Activity | [PageBack](../runtime/host/src/main/java/com/nekolaska/ui/PageBack.java) · [PageMenu](../runtime/host/src/main/java/com/nekolaska/ui/PageMenu.java) · [ExternalRequest](../runtime/host/src/main/java/com/nekolaska/host/ExternalRequest.java) | [三条宿主路径](language-runtime/15-android-pages.md#当前宿主路径) · [ProbeL4](../tests/runtime/pipeline/README.md#原生列表与详情) |
| Lua 函数组合与取消 | [LuaAsync](../runtime/host/src/main/java/com/nekolaska/host/LuaAsync.java) · [OwnerEvent](../runtime/host/src/main/java/com/nekolaska/host/OwnerEvent.java) · [OwnerRequests](../runtime/host/src/main/java/com/nekolaska/host/OwnerRequests.java) · [GroupDeadline](../runtime/host/src/main/java/com/nekolaska/host/GroupDeadline.java) | [组合与计时](language-runtime/04-async.md#整组超时与主动取消) · [GroupDeadlineTest](../runtime/host/src/test/java/com/nekolaska/host/GroupDeadlineTest.java) · [ProbeL5](../tests/runtime/pipeline/README.md#原生异步函数组合) |

### 已验的编译器架构回归

| 前端拆分检查路径 | 实现 | 现有回归入口 |
| --- | --- | --- |
| 原始词元、类型标注与 LuaDoc | [LuaLexer](../language/frontend/src/lexer/kotlin/com/nekolaska/language/LuaLexer.kt)、[LuaTypeHints](../language/frontend/src/main/kotlin/com/nekolaska/language/LuaTypeHints.kt)、[ModernTypes.Declarations](../language/frontend/src/main/kotlin/com/nekolaska/language/ModernTypes.kt) | [LuaLexerTest](../language/frontend/src/test/kotlin/com/nekolaska/language/LuaLexerTest.kt)、[NeLuaSourceTest](../language/frontend/src/test/kotlin/com/nekolaska/language/NeLuaSourceTest.kt)、[ModernAnalysisReuseTest](../language/frontend/src/test/kotlin/com/nekolaska/language/ModernAnalysisReuseTest.kt) |
| 共享分析、预览与兼容展开 | [NeLuaSource](../language/frontend/src/main/kotlin/com/nekolaska/language/NeLuaSource.kt)、[ModernLua](../language/frontend/src/main/kotlin/com/nekolaska/language/ModernLua.kt)、[LuaLocalLowering](../compiler/application/src/main/kotlin/com/nekolaska/editor/LuaLocalLowering.kt) | [ModernLuaTest](../language/frontend/src/test/kotlin/com/nekolaska/language/ModernLuaTest.kt)、[ModernCleanupTest](../language/frontend/src/test/kotlin/com/nekolaska/language/ModernCleanupTest.kt)、[LuaLocalLoweringTest](../compiler/vm/src/test/kotlin/com/nekolaska/editor/LuaLocalLoweringTest.kt) |
| 绑定与直接执行 | [Preparation.prepare](../compiler/application/src/main/kotlin/com/nekolaska/compiler/CompilerInput.kt)、[VmEmitter](../compiler/phone/src/main/kotlin/com/nekolaska/compiler/VmEmitter.kt)、[DynamicClassEmitter](../compiler/jvm/src/main/java/com/nekolaska/compiler/DynamicClassEmitter.java) | [ModernIrTest](../compiler/vm/src/test/kotlin/com/nekolaska/compiler/ModernIrTest.kt)、[DirectVmConditionTest](../compiler/vm/src/test/java/com/nekolaska/compiler/DirectVmConditionTest.java)、[BackendParity](../compiler/vm/src/test/java/com/nekolaska/compiler/BackendParity.java) |
| 编辑与工程草稿 | [SourceSnapshot](../ide/editor/src/main/java/com/nekolaska/editor/SourceSnapshot.kt)、[ProjectAnalysis](../ide/editor/src/main/java/com/nekolaska/editor/ProjectAnalysis.kt) | [ProjectAnalysisTest](../apps/ide/src/test/java/com/nekolaska/editor/ProjectAnalysisTest.kt)、[FunctionCompletionTest](../apps/ide/src/test/java/com/nekolaska/editor/FunctionCompletionTest.kt)、[ImportedTypeProjectTest](../apps/ide/src/test/java/com/nekolaska/editor/ImportedTypeProjectTest.kt) |

第三批回归：`JavaCallPlanTest`、`JavaDispatchParityTest`、`DirectCallPlanTest`、`CleanupFlowTest`。第二批回归：`StructuredTypeTest`、`ModernStableTypesTest`、`StructuredModuleResultsTest`、`StructuredTypeConsumerTest`、`BoundTypeFactsTest`。第一批[容量与映射](language-runtime/06-validation.md#前端分析与兼容输出)已验。按[按需验证](#按需验证)串行合稿验收。

### 后续重构与回归入口

| 任务 | 先查实现 | 沿用的反例 |
| --- | --- | --- |
| L1 函数、返回与调用 | [ModuleResults.Sequence](../language/frontend/src/main/kotlin/com/nekolaska/language/ModuleResults.kt)、[ModernTypes](../language/frontend/src/main/kotlin/com/nekolaska/language/ModernTypes.kt)、[SemanticModel](../language/frontend/src/main/kotlin/com/nekolaska/language/SemanticModel.kt)、[ModuleContracts](../language/frontend/src/main/kotlin/com/nekolaska/language/ModuleContracts.kt) | [同文件参数](../language/frontend/src/test/kotlin/com/nekolaska/language/CallContractsTest.kt)、[数量检查](../language/frontend/src/test/kotlin/com/nekolaska/language/ArityChecksTest.kt)、[跨模块](../language/frontend/src/test/kotlin/com/nekolaska/language/ModuleContractsTest.kt) |
| L1 语法、位置与编辑 | [LuaAstParser](../language/frontend/src/main/kotlin/com/nekolaska/editor/LuaAstParser.kt)、[ModernLua](../language/frontend/src/main/kotlin/com/nekolaska/language/ModernLua.kt) 的 `visitAnnotationNames`、[LuaContainer](../language/frontend/src/main/kotlin/com/nekolaska/language/LuaContainer.kt) | [语法和残句](../language/frontend/src/test/kotlin/com/nekolaska/language/ContainerSyntaxTest.kt)、[读写与空值](../language/frontend/src/test/kotlin/com/nekolaska/language/ContainerTypesTest.kt)、[补全及导航](../apps/ide/src/test/java/com/nekolaska/editor/ContainerCompletionTest.kt)、[执行差分](../compiler/vm/src/test/java/com/nekolaska/compiler/ContainerAnnotationTest.java) |
| L2 清理与跳转 | [VmCleanup](../compiler/phone/src/main/kotlin/com/nekolaska/compiler/VmCleanup.kt)、[LuaControl](../runtime/host/src/main/java/com/nekolaska/host/LuaControl.java)、[FlowGraph](../compiler/application/src/main/kotlin/com/nekolaska/compiler/FlowGraph.kt)、[GenericFor](../runtime/core/src/main/java/org/luajvm/vm/GenericFor.java) | [VM 清理](../compiler/vm/src/test/java/com/nekolaska/compiler/VmCleanupTest.java)、[JVM 迭代器](../compiler/vm/src/test/java/com/nekolaska/compiler/DynamicClassIteratorTest.java)。覆盖退出、跳转、异常替换及逆序关闭，保留原生页面主线程限制 |
| L3 数值与调用 | [LeafShape](../compiler/application/src/main/kotlin/com/nekolaska/compiler/LeafShape.kt)、[PrimitiveLeaf](../compiler/jvm/src/main/java/com/nekolaska/compiler/PrimitiveLeaf.java)、[NumericReduction](../compiler/jvm/src/main/java/com/nekolaska/compiler/NumericReduction.java) | `NumericHintTest`、`MixedNumericLeafTest`、`FloatingReductionTest`、`LoopInvariantReductionTest`。常量样例反序 p95 回升留 L6 真机复核 |
| L4 原生调用 | [JavaCallPlan](../compiler/jvm/src/main/java/com/nekolaska/compiler/JavaCallPlan.java)、[JavaCallRules](../core/host-contract/src/main/java/com/nekolaska/rules/JavaCallRules.java)、[JavaObject](../runtime/core/src/main/java/org/luajvm/bind/JavaObject.java)、[CompiledJavaCall](../runtime/core/src/main/java/org/luajvm/bind/CompiledJavaCall.java) | [CompiledJavaCallTest](../compiler/vm/src/test/java/com/nekolaska/compiler/CompiledJavaCallTest.java)、[宿主调用边界](language-runtime/10-host-interop.md)。先看原生页面实际走的 VM 路径 |

模拟器已停止。已验范围和未覆盖项查[当前开发检查点](language-runtime/06-validation.md#当前开发检查点)。直接 VM 的 `repeat` 条件必须在 `OP_CLOSE` 前分支，以免清理调用改写判断结果。恢复开发后可拆分独立改动，合稿后由主会话串行构建和设备验证。

### 已完成阶段与暂缓事项

**语言和后端**：[J 与同步泛型循环](language-runtime/06-validation.md#j-收尾与-l1l2-首批) · [列表与字典](language-runtime/06-validation.md#l1-列表与字典) · [回调、多返回与 defer](language-runtime/06-validation.md#函数签名与同步清理) · [导入结构与 try](language-runtime/06-validation.md#跨文件类型与同步异常处理) · [L3 三批](language-runtime/06-validation.md#验证索引)。当前开发包的用法从[手册](manual/README.md)查，原案和外部建议另按路线图评估。

**B2.5 调试架构收尾已定向通过。** [验证范围](language-runtime/06-validation.md#b25-调试架构收尾)：62 项 JVM、双入口尾调用、连续错误定位、快速重启和工作台反复进出。短时 PSS 采样不覆盖长期泄漏。原生页面只观察，不挂起主线程。条件断点和监视表达式单独评估。

**Java 编译平台保留为后续扩展**：先看[实测与取舍](language-runtime/25-java-platform.md#实测与取舍)和[来源与许可](language-runtime/25-java-platform.md#来源和许可)。完整 SDK 仍需单独的编译专用符号。先核对可分发来源、模块覆盖和版本表，暂不切换手写默认包。复用[八题版](language-runtime/06-validation.md#b33-八题版与真实依赖)，本机 `D:/NeLuaJ-Test/preview-1218/b33deck/` 已组装。平台索引与工程 Class 分开计量。ARM64 由用户另测。

**B2 回归时查这里**：[架构审查及处理](language-runtime/24-post-a8-plan.md#b24-后架构审查)、[当前实现](language-runtime/14-ide-product.md#调试工作台现状)和[用户操作](manual/phone-project.md#调试当前脚本和工程模块)。`EditorSession` 持有输出和断点；`DebugWorkbench` 使用第二个只读 Sora 保护原稿与撤销记录；`DebugSessionState`、`DebugProtocol`、`DebugConnection` 管理状态、传输和绑定；`VmDebugger` 仅在隔离工作线程读取 VM。原生页的运行观察与脚本暂停分开。B2 后续增强和其他遗漏项见[待办归属](DEVELOPMENT_ROADMAP.md#跨阶段待办与暂缓项)。

### 目录与 Legacy

2026-12-22 盘点起点：主仓 `96725f1`、同级 Builder `cf3e54e`。本地 `legacy-77`、`legacy-1.3.4` 指向发布提交；`D:/NeLuaJ-Test/legacy-freeze/` 三个 APK 与两个 Git bundle 的 SHA-256 已对上[封存记录](language-runtime/legacy-freeze.md)。工作树另有独立快照，原 `app/` 的未提交内容随目录迁移或转入新版测试。不要按旧路径恢复覆盖。

现行入口见[目录清单](STRUCTURE.md#当前入口与验证范围)。仅旧宿主对无 `--!nelua` 标记的文件使用旧版转发推断，`LegacyModuleCompletionTest` 留在 `legacy/app`。新版 `NativeCompletionTest` 验证 NeLua 返回契约、草稿来源和模块歧义。`ref/` 仍待核实许可，不清理或分发。

2026-12-23 经授权清理 `D:/NeLuaJ-Test/temp-recovery-20261212`（6313 MiB，[已停用临时文件记录](legacy/HOME_VALIDATION.md)）与 `structure-20261222-230326/restore`（1818 MiB，试恢复副本）。两目录均已确认移除，合计文件长度约 7.94 GiB。清理前按清单复核两仓各自的 snapshot 和 restore 全部文件哈希；保留 `snapshot`、清单、两套 AVD、发布目录、Legacy 封存、工具链和测试证据。

### 日常开发边界

1. 先核对[本机两仓](#先打开正确的目录)。新版从 `apps/ide` 进入，模块见[源码地图](#源码地图)。`legacy/app` 和同级 Builder 仅用于旧版对照。
2. [路线图](DEVELOPMENT_ROADMAP.md#压缩后从这里开始)负责排期。历史 OpenChamber 计划 `b0470e8a-376c-4445-ac25-0893e17b063c` 和 C3 待办 `49fa173f-ff5a-4031-bdfd-5d3606b157e7` 仅作参考，无需恢复旧会话。旧工程只处理获授权的源码副本。
3. [验证索引](language-runtime/06-validation.md#验证索引)记录开发包路径、摘要、设备与覆盖范围。交互细节见 [B2 操作对照](language-runtime/design/b2.md#合稿后的六条路径)。复用已有证据，独立修改合稿后串行验证受影响场景。用户取消的旧联建不重启。

正式打包由用户完成。此前开发检查点和 CI 修复已获授权并完成；后续提交与推送等用户新的明确通知。改版本、正式签名和发布另需授权。候选要求见[发行清单](language-runtime/07-preview.md#发布前仍需闭环)。

**B5 前开发检查点。** 主仓和同级 Builder 分别提交到各自的 `main`。接手时核对实际 HEAD 与远端，已有检查点不重复提交。主仓推送会触发 [Android CI](../.github/workflows/android.yml)，以实际工作流结果为准。本批不创建版本标签。新版完成后再做 [JitPack 运行时与编译器依赖](language-runtime/09-project-build.md#新版完成后的-jitpack-库发布)，本轮未配置发布任务。

2026-12-24 主仓只读 `tools/runtime-audit/check_sources.py` 检查通过，候选 2555 个文件。`legacy/app` 下的 IconDrawable、luajpp_nocglib、textfield 三个 JAR 和 `luajc.zip` 对照迁移前 HEAD 逐字节一致，ARSCLib 的 SHA-256 与[依赖清单](../ide/packager/libs/README.md)相符。此检查不证明暂存区完整、分发许可或远端可构建。获准后须单独复核敏感文件、私有工程、许可和差异，暂存后再以 `--require-index` 检查主仓。

函数级 AOT、基本类型特化和受守卫的静态直调已接入。Java 开发构建已接通 java/ 快照、草稿、ECJ、统一 D8 和按清单授权的会话类加载。见[编译契约](language-runtime/16-execution.md#java-源码接入边界)。混合 IDE 内置 ECJ 和 tools/java-platform 的基础声明，不再向设备复制 SDK。离线构建使用 D:/NeLuaJ-Test/java-probe/ecj.jar。页面与 Worker 支持 JSON 和 string.pack/unpack/packsize，页面另有文本另存。验证 Java 声明时设置 ORG_GRADLE_PROJECT_neluaCheckAndroid 指向 SDK 37.2 的 android.jar，见[声明核对](../tools/java-platform/README.md#声明核对)。

## 先打开正确的目录

**B5 测量、手册与 L4 绘制检查点前的记录。** 主仓 `main@527b9d6e3cb10332085e088ee54dadf61cd61621`，同级 Builder `main@6470bda0233879d55fd803471c847892d62850d8`。两仓均一个工作树，暂存和 stash 为空，`HEAD...origin/main` 均为 `0 0`，仅代表本地跟踪引用。Builder 干净；主仓有未提交和未跟踪工作。以下计数仅供追溯，接手先实际检查。

**本次检查点包含的关键文件。** 重点核对 `tests/runtime/art/rerun/` 与 `RunBench.java`，`GuideRows.kt`、`GuideText.kt` 与六份 `apps/ide/src/main/assets/res/doc/*.json`，`legacy/app/src/main/assets/res/doc/` 的六份 HTML 和 CSS，以及 L4 的 `DrawViewContract`、Hybrid 和 VM 两种 `DrawViewEmitter`、`ViewFrame`、`ProbeDraw`、Java 对照与测试。`ide/content/src/main/assets/res/doc/` 的七个删除是迁移配套变更，勿从旧版单独还原。提交前共 44 改、7 删、35 未跟踪；七个旧版文件均为等内容迁移。已有检查点不重复提交。

**更早记录。** 两轮 UI 与 B5 首批已随 `527b9d6e` 推送，五个新增文件均已入仓。此前 `bfdd52fd`、105 改与 5 个未跟踪均属历史状态。旧授权已用完。

直接打开现有 `C:\Users\NekoLaska\AndroidStudioProjects\NeLuaJ+`。下表保留本次阶段提交之前的工作区盘点，用于追溯迁移规模。接手时以两仓实际 HEAD 和 `git status --porcelain=v1 -uall` 为准，本机外部工具与验收记录不随 Git 分发。

| 目录 | main 基线 | 2026-12-24 阶段提交前（逐文件） |
| --- | --- | --- |
| 当前主仓 | 96725f1 | 修改 111、删除 1350、未跟踪 2369；含目录迁移、Java 混编、Lua 前端、后端与测试 |
| 同级 NeLuaJ+Builder | cf3e54e | 修改 13、删除 2、未跟踪 24 |

盘点时两仓暂存区和 stash 为空，各只有一个主工作树。大量删除与新增来自路径迁移，见[迁移前后对照](STRUCTURE.md#当前入口与验证范围)。`D:/NeLuaJ-Test/structure-20261222-230326/snapshot/` 只覆盖迁移前状态，未包含后续 B2、Java 混编、L1–L5、C1 和三批架构整理的新增工作。Builder 是独立仓库，保留现有工作树。跨机器转移应在本地安全备份两个完整工作目录，包含隐藏的 .git 和未跟踪文件，勿把密钥、私有样本或本机配置上传仓库。

```powershell
git status -sb -uall
git worktree list
git -C ../NeLuaJ+Builder status -sb -uall
git -C ../NeLuaJ+Builder worktree list
```

## 12 月 18 日发行输入复核

以下是 12 月 18 日的历史清点。接手时主仓修改 208、删除 96、未跟踪 529，同级 Builder 修改 13、删除 2、未跟踪 24。两仓均只有主工作树、暂存区和 stash 为空。按 Git 已跟踪及非忽略未跟踪文件清点，未发现仅大小写不同的文件路径；源码和依赖范围的忽略项只见旧备份、缓存和构建输出。本地清点不能替代 Linux 干净检出。

**准备提交时按以下组审查，未授权前不暂存：**

- 构建入口：根 settings、`.github/workflows/android.yml`、`.github/actions/native-pair/verify_release.py`、`gradle/nelua-phone-pair.gradle.kts` 和 `tools/runtime-audit` 下的检查及其测试。历史双包工作流、签名脚本单独复核，不能作为单包发布入口。
- 源码与资产：下方源码地图中的模块、`workspace-core`、`host-contract`、`light-task`、共享源码从旧目录迁出的对应删除项、`tests/runtime/art` 及 `tests/runtime/pipeline/` 下的 Probe26、Probe27、Probe28、ProbeL4、ProbeL5。对照 `settings.gradle.kts` 和各模块源目录审查，不按 Git 跟踪状态删减。开发手册、AI 参考及 `ide-content` 生成页一起核对。
- 二进制：现路径 `ide/packager/libs` 只交付 ARSCLib，旧 apksig.jar 已退出构建并在本地忽略，见[输入摘要与剩余来源问题](../ide/packager/libs/README.md)。手机编译器输入由 `gradle/phone-r8.properties` 固定，JAR 与映射不入仓。排除本机配置、密钥、用户样本、构建输出和设备记录。旧 Builder 是独立仓库，不参与新版 IDE 构建。

## 源码地图

| 范围 | 从哪里看 |
| --- | --- |
| 工程、Sora、工作台 | `apps/ide`、`ide/workspace`、`ide/editor`、`ide/sora`、`ide/content` |
| 语言与编译 | `language/frontend` 分析源码，`compiler/application` 绑定 IR，`compiler/phone` 发射直接 VM 字节码，`compiler/jvm` 发射 Class；`compiler/vm` 提供桌面入口与差分测试。见[执行方案](language-runtime/16-execution.md) |
| Android 页面与异步 | `runtime/host`、`runtime/android`、`runtime/async`、`runtime/runner-shared` 与 `runtime/runner`，见[页面模型](language-runtime/15-android-pages.md) |
| 工程与导出 | `core/project`、`compiler/android`、`ide/packager`、`apps/runtime-template`，见[单包构建](language-runtime/09-project-build.md#新版单包) |

[工作台实现](language-runtime/14-ide-product.md#android-工作台现状)说明工程身份、撤销、草稿和布局修订。手册生成和索引规则见[文档维护](README.md#文档维护规则)。

## 本机环境

- PowerShell 7、JDK 21、Gradle wrapper。Git 在 D:\Programs\Git\cmd。Microsoft JDK 21.0.13 已验证；外部 `D:/NeLuaJ-Test/preview-1218/stageA-run.ps1` 仍写死 21.0.12，会覆盖传入的 JAVA_HOME。更新后先检查实际路径，直接使用下方入口。
- SDK 位于 D:/Programs/AndroidSDK。保留本地 SDK 和 Gradle 缓存，离线命令依赖已缓存的构建输入。
- Android 16 AVD 根目录为 D:/NeLuaJ-Test/neluaj-ui-avd-android16-20261221，Android 14 为 D:/NeLuaJ-Test/neluaj-ui-avd-20261207。两者同名 NeLuaJ_UI，指定 ANDROID_AVD_HOME 后串行只读启动，隐藏界面和控制台。复用 D 盘镜像，不向 Temp 下载镜像。独立 ADB 端口 5068、模拟器端口 5576。暂停 API 26，冲突测试前留快照。
- 证据根 `D:/NeLuaJ-Test/preview-1218/`。L4 首批：`stageA-l4bridge.log`、`stageA-l4merged.log`、`l4-bridge-cost.xml` 和 `auto-aot/l4-19c594df-89a2-4ae6-bfee-1503a6ceb753/`。本机 `l4bridge.ps1` 调用 `auto-aot/l4bridge.py`，只覆盖内置 Lite 纯 VM。旧脚本假定列表与详情同屏；现有 ProbeL4 已增加页面状态与工具栏，不可直接照搬操作。
- 复查早期标签差异才看[历史 XML 与夹具差异](language-runtime/06-validation.md#阶段-a8-materiallive)。可复用 `auto-aot/a8rest.py` 的目录结构，但先修正副本中的导入顺序和新版 APK 路径，另存脚本与证据。`structure-run.ps1` 会按首参数写入 `stageA-<名称>.log`，须用新名称。最新产物查[当前开发检查点](language-runtime/06-validation.md#当前开发检查点)。
- 三批架构证据依次见[容量与分配](language-runtime/06-validation.md#前端分析与兼容输出)、[类型与绑定](language-runtime/06-validation.md#结构化类型与绑定-ir)、[Class 与 DEX](language-runtime/06-validation.md#jvm-调用计划与发射)。
- L3 传参：`stageA-l3weight.log`、`stageA-l3weightcheck.log`、`l3weight-212049/`、`auto-aot/l3weight-214017/`；浮点循环：`stageA-l3fold.log`、`stageA-l3foldide.log`、`l3fold-2051/`、`auto-aot/l3fold-211335/`；混合签名：`stageA-l3numeric.log`、`stageA-l3verify.log`、`l3mixed-jvm.xml`、`l3art-205051/`。上述 L3 包属于历史对照；本机 Debug 路径会被后续构建改写。
- 跨文件类型与同步异常：`stageA-l1import.log`、`stageA-l1importide.log`、`stageA-l2try.log`、`stageA-l12roots.log`、`stageA-l12tryide.log`、`auto-aot/l12try-202505/`；函数与清理：`stageA-l12merge.log`、`stageA-l12final.log`、`stageA-l12close.log` 和 `auto-aot/l12-194511/`；L1 容器：`auto-aot/l1-185355/`；J 与循环：`auto-aot/jl-182130/`、`auto-aot/jl-182432/`。
- `structure-run.ps1` 是本机 Gradle 包装脚本，`auto-aot/l1tables.py` 与 `jl.py` 依赖本机工具和设备环境。B2.5 的 `stageA-b25.log`、`b25.log`、`b25cycle.log` 及更早的 `preview29c.log`、`ui29-art.log` 仅供追溯。私有迁移样本见 [C3](DEVELOPMENT_ROADMAP.md#c3-接续入口)。

## 按需验证

原生入口首批优先覆盖 `SynchronousProxyTest`、`OwnerLuaPageTest` 中受影响的回调与关页行为，连同新增绘制及补全反例集中执行。涉及 Android 时用 Lite 原生页实测，并留一份旧 `ui.drawable` 及协程页兼容证据。新旧接口均验收后再更新契约和生成资产。下面的命令按历史任务保留，不能直接当作本批验收清单。

从主仓根目录执行。按改动选择其中一组。复查 B5 重跑时按需核对 `:compiler:test` 的 `*VmChunkCacheTest`、`*DexImageCacheTest` 和 `:phone-build:test` 的 `*PhoneBuildTest`。只有改动恢复路径才用 `:workspace-core:test` 过滤 `*EditorDocumentsTest`、`*DraftJournalTest`，或 `:native-ide:testDebugUnitTest` 过滤 `*FullDeckRecoveryTest`、`*DeckHistoryTest`、`*DocumentDeckTest`。涉及文本缓存再加 `*DocumentContentsTest`。不要把下方完整候选命令当作接手前置步骤。

```powershell
$jdk = Get-ChildItem 'C:/Program Files/Microsoft' -Directory -Filter 'jdk-21.*-hotspot' | Where-Object { (Test-Path "$($_.FullName)/lib/jvm.cfg") -and (Test-Path "$($_.FullName)/bin/javac.exe") } | Sort-Object { [version]($_.Name -replace '^jdk-|-hotspot$','') } -Descending | Select-Object -First 1
if (!$jdk) { throw '未找到可用的 Microsoft JDK 21' }
$env:JAVA_HOME = $jdk.FullName
$env:ANDROID_HOME = 'D:/Programs/AndroidSDK'
# 首次或依赖更新后加 -Install，仅构建手册需要 Python 3.10+ 和固定哈希的依赖
./tools/render-nelua-help.ps1 -Check
./tests/check_documentation_inventory.ps1

# 仅做内部回归时可以省略 D8。完整候选使用以下输入。
$r8 = 'D:/NeLuaJ-Test/preview-1218/d8-audit/r8link'
$env:ORG_GRADLE_PROJECT_neluaEcj = 'D:/NeLuaJ-Test/java-probe/ecj.jar'
$env:ORG_GRADLE_PROJECT_neluaCheckAndroid = 'D:/Programs/AndroidSDK/platforms/android-37.2/android.jar'
# 编辑器与语言集成回归。仅改一个模块时缩小任务范围。
./tools/with-test-temp.ps1 ./gradlew.bat --offline --no-parallel "-PneluaNativeIde=true" "-PneluaPhoneD8=$r8/r8lib.jar" :language:test :compiler:test :native-ide:testDebugUnitTest :native-ide:assembleDebug
# 只有核对候选时才需要下面两步。
./tools/with-test-temp.ps1 ./gradlew.bat --offline --no-parallel "-PneluaNativeIde=true" "-PneluaPhoneD8=$r8/r8lib.jar" :host-contract:test :phone-build:test :native-ide:testDebugUnitTest :native-ide:assembleDebug :native-ide:assembleCandidate
$t = 'apps/runtime-template/build/outputs/apk'
python -B tools/runtime-audit/check_native.py --candidate $r8 --ide apps/ide/build/outputs/apk/release/native-ide-release-unsigned.apk --template "$t/release/runtime-template-release-unsigned.apk" --template-outputs $t
```

检查 Gradle 末尾 BUILD SUCCESSFUL 和各测试报告。两个变体共用输出路径 `apps/ide/build/outputs/apk/debug/native-ide-debug.apk`，做对照前先另存并记录哈希。
