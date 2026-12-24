# NeLuaJ+ 测试方法说明

[语言前端与候选内核 JVM 对照](../docs/language-runtime/01-first-batch.md#复现) 需要单独的固定提交检出目录，仅在运行时选型时显式执行。普通单测与 APK 构建不下载候选引擎。

[独立应用构建与交互回归](../samples/lua-cards/README.md) 使用 HostBundle，仅包含候选内核和宿主，不打包下节的测试夹具。

## 新版定向验证入口

- [B5 多标签恢复](../docs/language-runtime/14-ide-product.md#b5-多标签草稿恢复)：先查 `DeckHistoryTest`、`DocumentDeckTest` 与 `EditorDocumentsTest`、`DraftJournalTest`，区分导航状态、私有草稿与磁盘内容。
- [ProbeL4](runtime/pipeline/README.md#原生列表与详情) 覆盖列表、属性、返回、菜单和外部结果。[ProbeL5](runtime/pipeline/README.md#原生异步函数组合) 覆盖组合结果、清理、超时与主动取消。[分批验证记录](../docs/language-runtime/06-validation.md#b5-前的压缩点核对)列出实际设备范围。
- 构建和设备任务串行。日常开发按[影响范围](../docs/HANDOFF.md#按需验证)选择任务。下方实验和 Legacy 套件保留独立入口。

## 双后端与任务宿主

使用仓库内的 Runtime、JDK 21、SDK 37.2 和本地缓存。串行运行以下命令。选用新输出目录。最后一步仅在已启动、无同包安装的临时只读 NeLuaJ_UI 模拟器执行，先记录安装前状态。不要在个人设备运行。

```powershell
$d='D:/NeLuaJ-Test/runtimeNext'
New-Item -ItemType Directory -Path $d
./tools/with-test-temp.ps1 ./gradlew.bat --offline --no-parallel :language:test :compiler:test :compiler:generateArtFixtures :compiler:installDist :runtime-core:test :runtime-async:test :runtime-host:test
./tools/with-test-temp.ps1 ./gradlew.bat --offline --no-parallel :runtime-android:jar
./tools/with-test-temp.ps1 ./gradlew.bat --offline --no-parallel "-PneluaProbeJar=runtime/android/build/libs/nelua-host.jar" :runtime-probe:assembleDebug :runtime-probe:assembleMinified
./tools/with-test-temp.ps1 pwsh -NoProfile -File tests/runtime/android/verify.ps1 -Serial emulator-5580 -Sdk D:/Programs/AndroidSDK -Evidence "$d/device1"
```

指定上述 neluaProbeJar 路径时，探针引用本仓宿主，另行合入测试类和编译器生成的样本。检查两版的 SCHEDULED_FLOW_OK、DYNAMIC_DEX_OK、JAVA_ANDROID_OK、VM_DEX_OK、PRESSURE_OK、VM_DEX_AND_HOST_OK、OLD_SCREEN_RELEASED 和 NEW_SCREEN_OK。详见[验证记录](../docs/language-runtime/06-validation.md)。

同时测试手机 D8 时，在上面的探针构建命令追加 `"-PneluaPhoneD8=D:/Programs/AndroidSDK/build-tools/34.0.0/lib/d8.jar" :runtime-probe:assemblePhone`，在 verify.ps1 命令追加 `-PhoneD8`。Debug 与 R8 均需 LIGHT_PAGE_OK、LIGHT_METRICS_OK 和 PAGE_METRICS_OK。独立 phone 包从内置源码编译两个 Class 和一个 VM 模块，要求 D8_CANCEL_OK、D8_SOURCE_OK 和 PHONE_D8_OK。只有 phone 探针与显式启用混合编译的 Builder Debug 包含 D8。

要同时检查 HTTP，保持上述构建步骤，改用以下命令代替单独执行 verify.ps1。实测模拟器会自动调高 `-memory 1024`。Android 14 x86_64 限内存对照在只读启动参数末尾加 `-memory 1024 -qemu -append mem=1280M`。查看 memory.txt 的 MemTotal 和日志 RAM_PROFILE 确认实际内存及系统分类。

```powershell
./tools/with-test-temp.ps1 python -B tests/runtime/android/network.py --serial emulator-5580 --sdk D:/Programs/AndroidSDK --evidence "$d/network1" --phone
```

仅在指定模拟器上临时反向映射 18976 端口，已有映射会阻止启动。服务只监听电脑回环地址。探针仅允许对 127.0.0.1 使用明文 HTTP，涵盖 503、404、读超时、断连及关页，未开启网络参数时跳过该组请求。phone 另检查满额混编、越界与重新编译。

## 独立 ART 取样

[构建脚本](./runtime/art/build.ps1) 使用 JDK 21、Gradle 本机缓存中的 ASM 和 ASM Commons 9.9、SDK 37.2、Build Tools 37.0.0，以及上面锁定的 luajvm 检出目录。仅生成测试 JAR，输出路径须尚不存在。脚本不连接设备。

```powershell
./tools/with-test-temp.ps1 pwsh -NoProfile -File tests/runtime/art/build.ps1 -Checkout D:/NeLuaJ-Test/runtimeA/luajvm -Sdk D:/Programs/AndroidSDK -OutputJar D:/NeLuaJ-Test/runtimeIR/repro.jar
```

在只读测试模拟器上先记录目标目录快照，将 JAR 放入全新的临时目录并校验哈希，设为只读。使用设备 shell 执行 `timeout 25 dalvikvm -cp <测试包绝对路径> com.nekolaska.probe.ArtProbe`。每轮另起进程。见[测试条件与边界](../docs/language-runtime/06-1215.md#2026-12-15-局部-ir-与独立-art-验证)。

本项目是 AndroLua 系 IDE：业务逻辑几乎全部写在 `legacy/app/src/main/assets/` 下的 Lua 模块里，
Kotlin/Java 层承接运行时、平台传输、沙盒和布局分析等能力。测试策略围绕这个特点设计；维护约束和完整命令入口见 [docs/legacy/MAINTENANCE.md](../docs/legacy/MAINTENANCE.md)：

**能用纯 Lua 表达的逻辑，一律写成不依赖 Android 运行时的独立模块，在 JVM 上直接跑行为测试；
依赖 Android 视图/`luajava` 的 UI 层代码，用 LuaC 编译做语法门禁、必要时宿主替身测试装配，再上真机手工回归。**

构建机环境、SDK、签名与版本号见 [BUILDING.md](../docs/legacy/BUILDING.md)；本页专注测试机制，首页设备场景见 [HOME_VALIDATION.md](../docs/legacy/HOME_VALIDATION.md)。

## 验证分层

| 层 | 手段 | 何时跑 |
|---|---|---|
| ① 语法门禁 | `SyntaxCheck`（LuaC 只编译、不执行源码，多文件批量） | 改动任何 `.lua` 后 |
| ② 行为测试 | `Run` 驱动 + `Test*.lua` 套件（JVM，无需设备） | 改动被测模块后 / 提交前 |
| ③ Kotlin 编译 | `.\gradlew.bat :app:compileDebugKotlin` | 改动 Kotlin 层后 |
| ④ 真机回归 | 打包安装，按改动面手工验证 | 涉及 UI/loadlayout/权限/生命周期时 |
| ⑤ 文档清单 | `check_documentation_inventory.ps1`（只读文件/声明） | 改名、增删工具/模块/套件或修改文档后 |

第②层是主力：核心逻辑通过纯函数、依赖注入或最小宿主替身在 LuaJ 上执行真实源码。
`mods/agent/` 并非全部无平台依赖，TextUtil 实际位于 `mods/utils/TextUtil.lua`。
UI 套件模拟视图/宿主接口，只验证其调用与装配，不验证 Android 渲染、权限或生命周期。

文件操作回归包含 JVM `McpUiCallTest`（排队/运行中超时、取消、中断）、
`FileMutationEngineTest`（编辑器令牌 pin 延迟释放与幂等关闭）、`ScopedFileMutationBackendTest`（目录身份与共享历史隔离）和 `McpServerTest`
（同 ID 的不同会话、取消隔离、连接期限，以及 ASCII 成功与中文失败的定长 JSON 回包）。`TestExternalFileFacade` 验证同步快照消费后重捕获、
同 requestId 重试同步及写入去重。运行 `:app:testDebugUnitTest` 与 Lua 全套；仍需真机验证 Activity 销毁与主线程拥塞。

对外工具的 [McpProjectWorkflowTest](../legacy/app/src/test/java/com/nekolaska/mcp/server/McpProjectWorkflowTest.kt) 用同一跨文件夹具走真实桌面 loopback HTTP：路径搜索／整读和行号搜索／批量局部读取使用相同的小补丁和布局检查。统计工具往返和 UTF-8 响应体字节，另检验片段之外的变化会使旧版本写入失败。补丁使用真实 `PatchEngine` 与固定目录的原生事务，夹具不启动 Android Activity 或生产 Lua 宿主。

[McpDocumentationTest](../legacy/app/src/test/java/com/nekolaska/mcp/server/McpDocumentationTest.kt) 使用随包文档验证搜索、语言回退、章节续读和真实 HTTP 工具调用。[LayoutEditorSourceTest](../legacy/app/src/test/java/com/nekolaska/layout/LayoutEditorSourceTest.kt) 验证布局属性局部修改、源码保真及 Lua 桥；真机上的画布手势、主题和布局效果单独验证。

### 编辑器语义分析

[LuaDiagnosticEngineTest](../legacy/app/src/test/java/com/nekolaska/editor/LuaDiagnosticEngineTest.kt) 覆盖多处语法错误、修复后编译、字面量隔离、可选关键字与诊断预算。LuaDiagnosticsTest 检查问题列表排序和清空。TestEditorAdapter 检查旧列表不能跳到新正文。

[LuaOutlineTest](../legacy/app/src/test/java/com/nekolaska/editor/LuaOutlineTest.kt) 检查结构范围与名称筛选。[FoldRowsTest](../legacy/app/src/soraProbe/test/com/nekolaska/ideprobe/FoldRowsTest.java) 验证折叠行映射与嵌套状态。[LuaSemanticWarningsTest](../legacy/app/src/test/java/com/nekolaska/editor/LuaSemanticWarningsTest.kt) 覆盖静态表键和 nil 初始化。导航历史和菜单装配分别见 TestDefinitionNavigation 和 TestEditorSession。

[LuaLocalEditsTest](../legacy/app/src/test/java/com/nekolaska/editor/LuaLocalEditsTest.kt) 对照局部重命名中的捕获、同名遮蔽、隐式导入、UTF-16、引用数上限和未使用提示。卡片回调与过期预览由 TestModuleCompletion 覆盖。

[LuaAnalysisSessionTest](../legacy/app/src/test/java/com/nekolaska/editor/LuaAnalysisSessionTest.kt) 验证并发查询共享只读索引、推导预算隔离、等长编辑、恢复边界及点按局部变量时的类型和来源。`TestModuleCompletion` 检查连续点按、正文修订变化和只读提示不能写回文本。

[LuaSemanticTypesTest](../legacy/app/src/test/java/com/nekolaska/editor/LuaSemanticTypesTest.kt) 核对运算、联合类型、多返回值、原型、Java 参数和注解补全。[LuaAssignmentFlowTest](../legacy/app/src/test/java/com/nekolaska/editor/LuaAssignmentFlowTest.kt) 检查分支合并与超限退出。[LuaDocTypesTest](../legacy/app/src/test/java/com/nekolaska/editor/LuaDocTypesTest.kt) 检查标记归属、伪标记和冲突。[LuaModuleChainTest](../legacy/app/src/test/java/com/nekolaska/editor/LuaModuleChainTest.kt) 检查局部包装、跨文件转发和逐层版本失效。统一包含在编辑器 JVM 测试中。

### 编辑器方言对照

[LuaAstParserTest](../legacy/app/src/test/java/com/nekolaska/editor/LuaAstParserTest.kt) 覆盖表达式结合方向、运算符边界、节点范围、嵌套控制流、片段隔离与资源上限。方言矩阵中的原文和格式化结果均要求 AST 完整消耗词元，编译器负责语法有效性检查。

[LuaAstSnapshotTest](../legacy/app/src/test/java/com/nekolaska/editor/LuaAstSnapshotTest.kt) 比较编辑前后的语句复用、全量解析与局部解析、名称重新绑定和运算符相邻关系。[LuaAstBindingsTest](../legacy/app/src/test/java/com/nekolaska/editor/LuaAstBindingsTest.kt) 对照闭包、遮蔽和隐式绑定。[LuaAstDialectTest](../legacy/app/src/test/java/com/nekolaska/editor/LuaAstDialectTest.kt) 验证片段、错误尾段和方言分隔符。[LuaAstCorpusTest](../legacy/app/src/test/java/com/nekolaska/editor/LuaAstCorpusTest.kt) 检查随包脚本和清单模板，仅读取与编译，记录范围外或暂不支持的样本。

[LuaDialectMatrixTest](../legacy/app/src/test/java/com/nekolaska/editor/LuaDialectMatrixTest.kt) 使用当前编译器，只编译样本。新增语法时同时检查词元、名字绑定、格式化及不完整输入。补全的恢复样本见 [LuaCompletionSyntaxTest](../legacy/app/src/test/java/com/nekolaska/editor/LuaCompletionSyntaxTest.kt)。[LuaFunctionFlowTest](../legacy/app/src/test/java/com/nekolaska/editor/LuaFunctionFlowTest.kt) 对照多处调用和分支返回，覆盖同名遮蔽、类型冲突、漏掉返回以及 16 与 17 条路径的边界。这些用例由 Gradle JVM 测试执行，不计入下方 Lua 脚本套件数。

## 快速开始

```powershell
# 在项目根目录执行
.\tests\run_tests.ps1                    # 跑 runner 当前发现的全部套件；总数看运行输出
.\tests\run_tests.ps1 TestPatch          # 只跑一个套件
.\tests\run_tests.ps1 -Check <file.lua>  # 语法检查（可传多个文件）
.\tests\check_documentation_inventory.ps1 # 无 JVM/Android 依赖的文档清单检查
```

脚本会自动做三件事：

1. 选择 LuaJ++ JAR：行为套件默认用随仓库固定的 `tests/libs/luajpp.jar`。`-Check` 会调用 `:app:patchLuajppCompilerJar`，由 Gradle 增量生成与 App 运行时语法一致的桌面编译器；生成失败就停止。两种模式都可用 `-Luajpp <路径>` 显式指定。App 专有的运行时行为补丁用 App JVM 测试验证。
2. 编译 `Run.java` / `SyntaxCheck.java` 到 `tests/out/`（已 gitignore）；编译失败立即停止，不沿用旧 class
3. 自动发现 `tests/Test*.lua`，逐套件执行，末尾输出 `ALL SUITES PASS` 或失败清单并以非零码退出；共享 bootstrap 在套件前设置 assets 模块搜索路径

CI/脚本判定标准：每个套件必须退出码为零且输出行首 `ALL-PASS` 才算通过；失败时应使用非零退出或抛出断言，且不得打印通过标记。单独出现 `FAILURES: n` 并不是 runner 的失败解析协议。`check_build_maintenance.ps1` 覆盖标记、退出码、语法错误和编译失败的传播。

### Sora 语言功能

本体 Debug 已包含 Sora 和控件映射单测，可直接运行以下命令。工作台套件还覆盖作用域配色、回车缩进、常见文件的词法扫描、取消与上限、混合换行、JSON 首错位置及菜单与浮窗共用结果。SoraSelectionTest 检查选区变化和取消，LuaDiagnosticsTest 检查内置诊断详情、UTF-16 行范围、空行锚点和不可用结果。普通 APK 的运行时依赖见[隔离记录](../docs/legacy/RUNTIME_INVENTORY.md#2026-12-14-sora-工作台隔离)。

```powershell
& ./tools/with-test-temp.ps1 ./gradlew.bat :app:testDebugUnitTest --tests 'com.nekolaska.editor.*' --tests 'org.json.catalogtest.JavaCatalogTest' --tests 'com.nekolaska.ideprobe.*'
```

词表与工程成员的 JVM 回归不依赖 Sora。候选显示和失效的 Lua 回归见 `TestModuleCompletion` 和 `TestEditorAdapter`。

```powershell
& ./tools/with-test-temp.ps1 ./gradlew.bat :app:testDebugUnitTest --tests 'com.nekolaska.editor.LuaVocabularyTest' --tests 'com.nekolaska.editor.LuaMembersTest' --tests 'com.nekolaska.editor.LuaAnonymousExportsTest'
```

## 运行原理

### Run.java（行为测试驱动）

```java
Globals globals = JsePlatform.standardGlobals();   // JSE 基础库，不是 Android 宿主
// 按脚本位置推导项目根（<root>/tests/*.lua），注入全局 ASSETS
globals.set("ASSETS", root.resolve("legacy/app/src/main/assets") + "/");
globals.load(reader, scriptPath).call();         // 直接执行测试脚本
```

- 测试脚本通过 `ASSETS .. "mods/agent/Xxx.lua"` 定位被测模块的真实源码，
  `loadfile` 后 `assert(...)()` 执行拿到模块表——**跑的就是仓库里的生产代码**，没有副本
- `ASSETS` 缺省回退 `"legacy/app/src/main/assets/"`（相对路径），所以从项目根手动执行也可以

### 依赖注入：package.preload 打桩

纯模块之间用 `require` 互相引用，但被测模块的部分依赖（如 TextUtil）在 JSE
环境没有全局注册。约定用 `package.preload` 预注册：

```lua
package.preload["mods.utils.TextUtil"] = assert(loadfile(ASSETS .. "mods/utils/TextUtil.lua"))
local TM = assert(loadfile(ASSETS .. "mods/agent/TodoManager.lua"))()
```

先 `preload` 真实模块再 `loadfile` 被测模块，被测模块内部 `require` 即命中缓存；
需要隔离依赖时也可以 preload 一个假实现（如 TestSubagent 对 json/请求层的打桩）。

### 环境差异打桩

被测模块引用的 AndroLua 全局（`file`、`json`、`this`、`Bean`…）在 JSE 不存在，
测试里按需注入最小假实现：

```lua
-- TestStoreIndex.lua：给 InitReader 使用的静态配置桥提供测试替身
file = { readall = function(p) local h = io.open(p, "rb"); ... end }
-- ConversationStore 未 configure 时自动回退 this.getSharedData —— JSE 里 this 为 nil，
-- 恰好覆盖了「无宿主环境」分支
```

## 套件清单

此表与 `tests/Test*.lua` 文件清单、runner 的发现约定相互核对，不维护断言总数。覆盖要点是人工摘要，不是从文件名推断的行为保证。

<!-- test-suites:start -->
| 套件 | 被测模块 | 覆盖要点 |
|---|---|---|
| TestTodo | `mods/agent/TodoManager.lua` | 计划条目校验、状态归一化、UTF-8 截断、提交/回显 |
| TestPatch | `mods/agent/PatchEngine.lua` | 三种补丁格式（SEARCH-REPLACE/统一 diff/整文件替换）、多块定位、CRLF、失败提示；宽松替换不重复匹配新内容（同签名/增长/删除/限次） |
| TestRegistry | `mods/agent/ModelRegistry.lua` | 供应商/模型增删改、当前模型指针、辅助模型按身份持久化、旧格式与请求协议迁移 |
| TestSubagent | `mods/agent/SubagentRunner.lua` | 子代理执行循环、工具确认/取消、轻量模型路由、进度上报 |
| TestParallel | `mods/agent/ToolExecutor.lua` | 只读工具白名单并行批、非法/越界/坏 JSON 拦截 |
| TestMarkdown | `mods/agent/Markdown.lua` | 代码块切分、表格行解析、分隔符识别、边界情况 |
| TestTextUtil | `mods/utils/TextUtil.lua` | utf8Cap 截断、fmtTokens 格式化 |
| TestStoreIndex | `mods/agent/ConversationStore.lua`、`mods/project/InitReader.lua` | 会话增删改、loadIndex 轻量索引与深隔离、未 configure 回退、readFields 单次静态读取 |
| TestToolCancellation | `mods/agent/ToolExecutor.lua` | 后台工具取消、文件写锁、已提交写入取消后仍同步一次、确认打包后切标签不串工程 |
| TestMarkdownAST | `mods/agent/markdown/MarkdownAST.lua` | 块级解析、表格、未闭合代码块 |
| TestMarkdownRendering | `mods/agent/markdown/MarkdownInline.lua`、`mods/agent/markdown/TableComponent.lua` | 行内文本与表格组件的宿主替身验证 |
| TestAgentUi | `mods/agent/ChatUI.lua`、`mods/agent/ConvUi.lua` | UI 装配、确认/设置对话框、会话切换（非 Android 渲染） |
| TestMcpNotifications | `mods/agent/MCPProtocol.lua`、`mods/agent/McpHttpTransport.lua`、`mods/agent/McpSseTransport.lua` | 两种传输的通知与请求 ID 语义 |
| TestMcpClientCancellation | `mods/agent/MCPClient.lua` | 工具调用级资源组、兄弟调用取消隔离、初始化中取消、同步/重入完成去重 |
| TestMcpCatalog | `mods/agent/MCPClient.lua`、`mods/agent/McpSettings.lua`、`mods/agent/McpCatalog.lua`、`mods/agent/McpJson.lua` | 持久化失败、服务隔离、授权换代、分页、零 TTL/no-store、旧 SSE 通知、参数原文和副作用重试规则 |
| TestTaskRegistry | `mods/agent/TaskRegistry.lua` | 任务身份、等待与执行状态分离、有界脱敏快照、事务关联、明确失败状态 |
| TestTaskRuntime | `mods/agent/TaskRuntime.lua` | 主线程定时器代理身份、取消、主线程投递和诊断日志字段白名单 |
| TestTaskProtocolMetadata | `mods/agent/OpenAIProtocol.lua` | legacy/现代混合历史与 Responses 请求中不泄露内部任务元数据 |
| TestMcpEditorBridge | `mods/mcp/EditorBridge.lua` | 真实桥接模块的宿主替身测试：快照隔离、重建后用提交事实重新捕获、过期/重复完成拦截、草稿失败待同步 |
| TestMcpServerUi | `mods/mcp/ServerUi.lua`、`mods/mcp/ProjectPickerUi.lua`、`activities/main/Actions.lua` | 首页选工程、编辑器预选工程根、运行中授权锁定、显式启停、令牌与迟到回调（非 Android 渲染） |
| TestOpenAIClientCancellation | `mods/agent/OpenAIClient.lua` | 请求级取消、兄弟调用隔离、重试等待取消和迟到回调 |
| TestModelRequests | `mods/agent/ModelProtocol.lua`、`mods/agent/OpenAIClient.lua` | 四种协议的模型请求、工具回传、连接验证、厂商续接作用域和不完整结果 |
| TestAnthropicProtocol | `mods/agent/AnthropicProtocol.lua` | Claude 地址及模型发现、工具 schema、签名块与 `tool_result` 回放 |
| TestGeminiProtocol | `mods/agent/GeminiProtocol.lua` | Gemini 地址及模型发现、同名工具配对、签名位置和协议切换 |
| TestAgentTurn | `mods/agent/AgentTurn.lua`、`mods/agent/Contracts.lua` | 流式快照、取消、文件事务回调、不可变的压缩基线、超限一次重建且不重跑工具 |
| TestContextManager | `mods/agent/ContextManager.lua` | 工具 schema 与四协议估算入口、最新用户目标与工具组、辅助窗口限制和截断回退 |
| TestCompactionCheckpoint | `mods/agent/ConversationStore.lua`、`mods/agent/CompactionCheckpoint.lua` | 保留原文、重载、编辑/删除/换工程、发布竞争、写入失败和文件事实校验 |
| TestSessionState | `mods/agent/SessionState.lua` | 会话工作集、快照与撤销/恢复 |
| TestChangeSet | `mods/agent/ChangeSet.lua` | 旧格式文本、二进制和目录快照的只读检查，以及损坏、跨工程与超限历史 |
| TestFileMutationService | `mods/files/FileMutationService.lua` | 统一入口、固定作用域、版本候选、取消收尾、恢复重播与主线程通知；进程级队列路由及无 UI 回调时释放令牌 |
| TestBrowserFileOps | `mods/files/BrowserFileOps.lua`、`activities/main/MainFileList.lua`、`activities/main/MainPublic.lua` | 剪切重试、标签结果、显式粘贴目标；目录进退、工程树局部通知与实时点击、图标刷新、IDE 与工作台源码后缀和窄栏入口 |
| TestFileBrowserState | `activities/main/FileBrowserState.lua` | 树展开、目录失败重试、工作区恢复、定位、慢读占位、并发取消与过期回包 |
| TestExternalFileFacade | `mods/files/ExternalFileFacade.lua` | 固定授权工程、客户端版本前置条件、持久请求去重、无 UI 恢复和提交后取消通知 |
| TestDefinitionNavigation | `mods/editor/DefinitionNavigation.lua` | 定义、引用与模块调用检查共用返回历史和保存保护，覆盖空列表、部分结果、模块去重校验、浮窗过期和暂停失效、点选前变更、切换标签与页面销毁 |
| TestImportLexer | `activities/fix/FixActivity.lua` | 读入多行字符串及 emoji、空文件和读取错误，确保 LuaLexer 构造器仅接收正文 |
| TestJavaCompletionBar | `activities/main/SymbolBar.lua` | Sora 浮窗的候选类型、参数位置、只读提示与点击回调，LuaEditor 原候选栏 |
| TestModuleCompletion | `mods/editor/EditorCompletion.lua` | 候选去重、词表与模块优先级、组合输入、过期缓冲和模块版本丢弃、切换标签与控件销毁 |
| TestProbeFile | `legacy/app/src/soraProbe/assets/ProbeFile.lua` | 隔离样本的版本保存、草稿恢复与重载冲突 |
| TestSoraWorkbench | `legacy/app/src/soraWorkbench/assets/SoraWorkbench.lua` | 工作台控件切换、保存冲突、正文和选区保留、失败回退与旧请求作废 |
| TestEditorAdapter | `mods/editor/EditorAdapter.lua` | UTF-16 光标与跨行选区、未保存正文快照、输入通知合并、无消费者时不复制全文、监听释放、修订、撤销重做与重复打开文件 |
| TestEditorSelection | `mods/editor/EditorSelection.lua`、`mods/utils/EditorUtil.lua` | Sora 明暗与自定义变量配色、拖选合并、同文异位、过期类名提示、注释开关、组合输入、反向选区与 CRLF |
| TestEditorSession | `mods/editor/EditorSession.lua`、`mods/utils/EditorUtil.lua` | 同文件强制刷新、旧缓冲区覆盖拦截、目录重命名/撤销路径映射与删除清空；布局应用检查原标签和版本，验证刷新失败后旧文本不能回写 |
| TestLayoutTools | `mods/agent/ToolSchemas.lua`、`mods/agent/ToolExecutor.lua`、`mods/agent/AgentChat.lua` | 布局工具 schema、策略和分发；不执行 Android 布局分析器 |
| TestToolRegistry | `mods/agent/ToolRegistry.lua`、`mods/agent/ToolSchemas.lua` | 注册元数据、兼容 schema、执行器策略和双语标签 |
| TestProjectContext | `mods/project/ProjectContext.lua`、`mods/utils/PathManager.lua` | 项目快照、路径与工程边界、过期归属；平台依赖用替身 |
| TestLayoutPreview | `activities/layouthelper/LayoutEditSession.lua`、`activities/layouthelper/LayoutDocument.lua`、`activities/layouthelper/LayoutPreviewTree.lua` | 正式与旧版预览、模板包装器和别名、控件选择与增删重排、绝对布局双轴拖动的单次撤销、基线诊断、同版本草稿与历史；不证明 Android 渲染 |
| TestLayoutPreviewPosition | `activities/layouthelper/LayoutPreviewPosition.lua` | 滚动、分页及页内位置的捕获和恢复；首次布局与连续重建；不证明 Android 手势 |
| TestLayoutWorkspace | `activities/layouthelper/LayoutHelperActivity.lua` | 显式运行预览、首次编辑模式和选区、草稿优先及写入保护；一键回传版本化源码、差异复核与独立入口复制 |
| TestHomeShell | `activities/home/HomeActivity.lua`、`mods/help/DocList.lua`、`activities/help/HelpActivity.lua` | 首页宿主与页面重建；共用帮助搜索、分类、返回和文章直达；Android 依赖用替身 |
| TestHomeRows | `activities/home/HomeRows.lua` | 不变快照跳过绑定、行复用、连续区间通知与随机增删改重排回放；不代表帧率实测 |
| TestHomeNavigation | `activities/home/HomeNavigation.lua` | 独立创建页结果与 pending 去重、保存确认失败重试、请求归属与销毁抑制 |
| TestHomeProjects | `activities/home/ProjectsPage.lua` | 工程搜索、后台归属、权限与错误、延迟局部骨架、未变刷新零额外绑定 |
| TestHomeConversations | `activities/home/ConversationsPage.lua` | 会话元信息、错误恢复、新建/打开、大列表未变跳过及单行更新 |
| TestCreateProject | `activities/projectcreate/CreateProjectActivity.lua` | 独立创建页控制器及真实 Activity/布局宿主替身流程、模板选择／配置／确认、换步动效开关、异步生命周期与结果回传 |
| TestTemplateGenerator | `mods/project/templates/Generator.lua` | 参数与主题兼容、生成产物语法、模块复制、发布竞争、失败清理及真实 JVM 文件系统；不替代 Android 运行/打包验收 |
| TestTemplateScreen | `templates/shared/screen.lua.tpl` | 原始布局与已包装布局、运行时主题和 ActionBar、默认标题、正文 `toolbar` 不与外壳混用；Android 依赖使用替身 |
| TestTemplateBehavior | `templates/` 生成产物 | Blank 的纯布局及可编辑提示、Form 的正文布局/输入校验/含 `%` 的清空标签、清单恢复、详情导航、WebView 资源与生命周期 |
| TestTemplateModules | `templates/shared/modules/TimeMeter.lua`、`templates/shared/modules/Strings.lua` | 可选计时模块的回调/单位与字符串限次拆分的数据保留 |
| TestTemplateArray | `templates/shared/modules/Array.lua` | Java 类型数组、null 槽位、边界检查与类绑定缓存 |
| TestTemplateTimeMeter | `templates/shared/modules/TimeMeter.lua` | 独立计时状态、检查点、重置及多返回值/异常 |
| TestTemplateStrings | `templates/shared/modules/Strings.lua` | Unicode 索引、字面量/pattern 分离、空字段保留与无全局副作用 |
| TestTemplateAnimator | `templates/shared/modules/ObjectAnimator.lua` | 动画类型分派、配置校验与启动顺序；不替代 Android 动画渲染验收 |
| TestHomeTranslations | `res/string/zh.lua`、`res/string/en.lua`、`res/string/ja.lua`、`res/string/zh-rTW.lua`、`res/string/zh-rHK.lua` | 五份语言的创建和 MCP 面板资源；连接命令字面值、格式参数，及实际构建和选择六张模板卡片 |
| TestEditorLeave | `mods/editor/LeaveGuard.lua`、`activities/main/MainActivity.lua` | 保存失败阻止离开、重试、取消、明确放弃与过期确认 |
| TestPendingNavigation | `mods/utils/ActivityUtil.lua` | 成功确认消费、失败保留、过期与替换请求、新建工程启动入口；布局助手过期回传可复制，刷新失败后可选择载入磁盘新版 |
| TestConversationRecovery | `mods/agent/ConversationStore.lua` | 迁移失败保源、索引和读取错误；普通保存和改标题只访问目标记录与索引，保留检查点及其他会话 |
| TestProjectRename | `mods/project/ProjectPersistence.lua` | 工程改名的关联状态与失败恢复 |
| TestSettingsAccessibility | `mods/settings/SettingsWiring.lua` | 设置开关、排序接线及编辑器两条栏的字号；不代替 TalkBack 实测 |
| TestTabletMode | `activities/main/TabletMode.lua` | 可用宽度与有效分栏、窄窗回退、偏好保持 |
| TestConversationList | `mods/agent/ConvList.lua` | 空态文案参数和会话信息的布局契约 |
<!-- test-suites:end -->

JVM 模型回归还覆盖 Chat／Responses 的结束帧和工具增量、Claude／Gemini 原生流、多路协议交叉输入、认证请求重定向、读取超时、以及带签名参数中空数组和 `null` 的回放。测试使用本地夹具，不调用供应商账户。

### 文档清单检查

```powershell
.\tests\check_documentation_inventory.ps1
```

该独立脚本无需加入 Lua runner，且不执行应用 Lua/PowerShell 源码：只读取文档、静态声明和文件清单。
检查本页套件表与 runner/磁盘清单、Agent 工具表与注册表、LuaLayout 模块清单、维护文档总索引及应用内完整目录。还检查选定文档的本地链接、HTML 实际标签中的本地资源、帮助目录的中英文目标，以及 BUILDING 的 SDK 数值与构建源码一致。
历史方案正文不参与当前行为核验，总索引保留其入口。检查器不是完整 Markdown/HTML/Lua 解析器，不检查所有锚点或 prose；文件存在不代表行为正确，也不执行动态 `require`、网络、UI 或 API 语义。
若 schema/runner 的声明或发现格式改变，必须同步检查器的静态提取方式；提取不到声明会失败，不会执行源码作为回退。

## 新增套件约定

1. 文件放 `tests/Test<Name>.lua`，首行声明 `local ASSETS = ASSETS or "legacy/app/src/main/assets/"`
2. 使用断言或 `check(name, cond)` 计数器；全部成功才打印 `ALL-PASS`，失败抛异常或 `os.exit(1)`，避免仅打印失败日志却返回零
3. 行为套件用 `assert(loadfile(ASSETS .. "<相对路径>"))()` 加载受信的被测模块，依赖用 `package.preload` 注入；纯清单检查不得执行应用源码
4. 临时文件写到 `os.getenv("TEMP")`，用例结束清理
5. 确认 runner 的 `Test*.lua` 自动发现包含新套件；辅助脚本不要使用该文件名前缀
6. 同步本页套件表并运行文档清单检查；不要手写套件/断言总数

## 范围外事项（需要真机）

- **UI 层**：`loadlayout`、`luajava.bindClass`、Fragment/Activity 生命周期、Dialog——
  JSE 没有 Android 渲染；语法与宿主替身测试均不能代替真机
- **Kotlin 层**：`compileDebugKotlin` 通过不代表行为正确；尤其注意本仓库约束——
  **用户打包的 APK 会继承 Java/manifest 层，该层只允许 additive 改动**，动过必须真机回归
- **集成路径**：权限门禁、编辑器↔首页跳转、AI 面板与 AgentTurn 的真实对话流
- **override / dx**：`tests/bench_override.lua` 只在真机跑。桌面最多用 `DexMaker.generate()` 检查字节码能否生成，不能加载 dex，因此覆盖不了 ART 校验和 `superCall` 的实际返回值

## 已知注意事项

- 如果显式指定的 JAR 在行为测试时报 `NoClassDefFoundError: org/luaj/lib/jse/JavaClass`，检查它是否含有 `org/luaj`、LuaJ++ 的 `LuaC` 和 `org/luaj/lib/jse` 平台层；行为套件不需要 Android 侧的类。
- 控制台中文显示乱码多为代码页问题，不影响断言（字符串比较在 JVM 内部按 UTF-8 进行）
- 手动执行单条命令的等价形式：
  ```powershell
  javac -encoding UTF-8 -cp <luajpp.jar> -d tests\out tests\Run.java tests\SyntaxCheck.java
  java -noverify -cp "<luajpp.jar>;tests\out" Run tests\TestTodo.lua
  ```
