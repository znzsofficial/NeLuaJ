# Agent 重构实现状态

本文是重构范围和验证边界的摘要；Agent 当前模块、协议及存储以
[AIAgent.md](./AIAgent.md) 为主要入口，任务执行契约以 [TOOL_TASKS.md](./TOOL_TASKS.md)、
文件提交与恢复以 [FILE_MUTATIONS.md](./FILE_MUTATIONS.md) 为准；首页交接见 [HOME.md](./HOME.md)。
接续 Agent 开发时先读[下一轮接续](#下一轮接续)和[下一轮优先项](#下一轮优先项)。
不将设计目标或测试通过等同于完整验收。旧方案见
`AGENT_REFACTORING_PLAN.md`、`PHASE_1_REFACTORING_SPEC.md` 和
`PHASE_2_REFACTORING_SPEC.md`；其中的双模容器等设计已不再采用。

## 调度、取消与回合状态

- `SubagentRunner.lua` 在工具线程等待 `CountDownLatch`，步骤由主线程推进。
  仍是单个子代理、阻塞等待模型，不是多子代理异步调度器。
- 子代理取消/超时结束等待并请求取消持有的句柄；旧确认与模型续跑被阻止。
  迟到文件事实通过父任务身份回写原消息，不改写父任务失败状态。进度与事实回传投递到主线程。
- `OpenAIClient.sendStream()` 返回可取消的请求状态；已经结束的句柄不会再取消新请求。
- `ToolExecutor.lua` 统一返回任务句柄，`TaskRegistry.lua` 分开记录执行状态和等待状态。
  普通任务停止后退出活跃表；文件事务保留到真实结果到达，不能伪造“未提交”。
  `TaskRuntime.lua` 提供主线程定时器和脱敏诊断日志；已退休历史默认保留 128 条。
- 单任务取消只作用于所属句柄；MCP 使用调用级资源组，取消 SSE 响应等待不关闭共享连接。
  并行批次超时先封闭结果收集，再精确取消本批次尚未完成的任务。
- `AgentJobRegistry.kt` 使用锁原子分离取消批次，随后在锁外执行取消；
  取消期间注册的新任务仍留在下一批次中。它不是事务性、跨模块的统一取消屏障。
- `AgentTurn.lua` 用工程、会话和 generation 守卫回调；并行停止保留已收到结果，
  为未完成工具补停止结果。当前 scope 内迟到文件结果原位更新占位，不重复配对或续跑。
  重试及强制压缩重试具有显式入口。
- 文件任务由进程级 `FileMutationDispatcher` 调度，取消和页面销毁不能跳过 worker 的释放流程。
  对外 MCP 编辑器等待有时限，运行中的保存以 token pin 防止过早释放；详见 [MCP_SERVER.md](./MCP_SERVER.md)。

## UI 与列表

- 对话列表只使用 `RecyclerView`，没有生产或单测 `msgContainer` 降级分支。
- `MessageItemFlattener.lua` 生成复合卡片。`AgentChatAdapter.kt` 使用比较快照和
  `DiffUtil` 发出增量通知，流式文本更新数据源后通过 payload 刷新。
- 数据更新在主线程执行，布局计算期间按序延后；回收时释放流式 View 引用。
- 完整重绑定仍会重建单个复合气泡，并非每个 Markdown 块都有独立 ViewHolder。
- 任务计划条随消息刷新读取已提交的 TodoManager 状态。
- 尚未实现 VSYNC/Ring-Buffer 合批；没有提供恒定总内存或 60 FPS 的实测保证。

## Markdown 与协议

- `MarkdownAST.lua` 是轻量块扫描器，识别普通文本、围栏代码和管道表格；
  不是完整 CommonMark 语法树，也没有完整的嵌套列表/引用解析。
- `MarkdownInline.lua` 识别代码、链接与基本强调；内部仍使用占位符和部分正则。
- 原生表格支持对齐、斑马纹、行内格式、链接及每次 30 行展开。
  创建失败时以完整原文降级；表格内部并未虚拟化。
- `MarkdownTagHandler.kt` 对自定义标签的闭合位置采用独立栈；
  O(1) 指栈查找，不是整个 Markdown 渲染的复杂度。
- 请求层保留续写上下文、过滤内部字段，并对工具参数做 JSON 对象校验。
  混合 legacy function 与现代工具历史也经过字段白名单，task_info 等内部字段不直接发送。
  模型可显式选择 Chat Completions、Responses、Claude Messages 或 Gemini GenerateContent；工具权限与执行仍由原有 Agent 管理。
  模型/中转站的实机兼容性仍须分别验证。

## 验证边界

- Lua 测试覆盖回合归属、重试、并行停止、取消清理、超时后确认失效、
  请求句柄、Markdown 解析、表格降级及展开等行为。
- JVM 测试覆盖比较快照、Diff 通知、原生任务注册表并发取消、MCP 精确取消与共享 SSE 接管、
  编辑器等待超时及事务 token pin 等逻辑。套件清单见 [tests/README.md](../tests/README.md)。
- `testDebugUnitTest` 是本地 JVM 测试，Android Framework 行为有桩限制；
  `assembleDebug` 通过只代表构建成功。
- 仍需真机验证：快速切会话、后台/销毁、停止与确认交错、长列表滚动、
  IME、Markdown 视觉效果和各网关请求。未经实测不标注“全面验收”或“100% 覆盖”。

## 下一轮接续

### 可靠性基线：2026-11-29

- 该阶段 `VERSION_CODE=71`，58 套 Lua 行为测试、236 项 JVM 测试、文档清单与 Debug 构建通过。该阶段的 Debug 包已由[当前验收包](#本地-apk)替换。
- 手机端「MCP 连接」已换成 Material 3 面板，工程选择器可按应用名、目录名和包名搜索。服务启动后锁定授权配置，面板提供 OpenCode 配置、令牌和 USB／无线 ADB 连接说明。入站仍使用 [loopback `2025-11-25`](./MCP_SERVER.md)。
- 入站查询、撤销、重做和恢复均复核实际授权目录；目录移走或被替换后原授权失效。取消按 MCP 会话与 JSON-RPC ID 匹配；删除目录后原 `requestId` 仍能取得原事务。编辑器排队准备在领取前复核取消和期限；草稿写失败则保留缓冲区，同工程 Activity 重建后按已提交版本重新捕获并同步。
- Agent 重开面板时复用仍在运行的会话；直接文件事务待确认时保留迟到结果的更新路径。压缩后重试须确实缩小输入，孤立的旧工具结果转为文本证据，流式服务商超限可走一次缩减重建。

### 四协议基线

`4d307d2`（版本码 `71`）让每个模型显式选择 Chat Completions、Responses、Claude Messages 或 Gemini GenerateContent，旧 `responses` 配置自动迁移。供应商、模型与协议共同标识辅助模型，因此摘要、标题和轻量子代理能使用正确的接口。接续规则与配置见 [AIAgent.md 的模型与协议](./AIAgent.md#模型与协议)。

四协议共享现有工具执行器与文件事务。Claude 和 Gemini 回放各自格式的工具结果及签名，凭据或路由变化后使用可移植历史。模型流中断不会派发未完成的工具，停止后已发布的文件事务仍由原 worker 收尾。摘要截断时回退到现有历史，不能把部分摘要当成成功结果写回。

四协议阶段通过 54 套 Lua 行为测试、216 项 JVM 测试、文档清单检查和 Debug 构建。桌面夹具覆盖四协议多轮工具回传、终止状态、取消、原生签名回放和鉴权请求重定向。

### MCP 工具目录与上下文检查点

- [内置 MCP 客户端](./AIAgent.md#mcp-客户端内置助手调用外部工具)按服务器和授权独立刷新，目录与路由一起发布。模型准备以 500 ms 为软期限，在无可用目录或近期成功的不可缓存目录上有界延长。工程改名保留禁用规则；权限或凭据变化使旧路由失效，正 TTL 过期先重验再派发。调用保留原始 JSON，取消不会关闭健康同伴的共享 SSE；旧 SSE 端点超时重建，编辑器关闭时清理它的出站连接。
- `ContextManager` 与 `OpenAIClient` 共享实际协议编码和模型/工具快照。超预算保留最新用户目标与活跃工具组；服务商明确报上下文超限时只重建一次，不重放已完成操作。
- `ConversationStore` 原子保存检查点附加字段，发布前对照原始工作集、落盘记录和发布版本。新摘要必须比相同覆盖的原文请求更省预算，失败或失效时原文可用。文件事实基于可验证的读盘版本和已提交文件事务，出站前在现有事务锁下复核。
- 工具目录和检查点阶段通过 57 套 Lua 回归、222 项 JVM 测试。夹具验证挂起与健康服务器并存、凭据换代、401/403、分页、零 TTL、取消、原始 JSON 保真；以及四协议预算、文件版本和编辑后拒绝旧检查点。测试位置见 [tests/README.md](../tests/README.md)。

### 对外 MCP 程序阅读和检查

- `search_files` 提供文件名和内容两种命中信息、行号、短片段及扫描／命中省略标记，旧 `paths` 和 `nextOffset` 继续使用。
- `read_file` 支持按行读、单独返回文本或 Base64；`read_files` 可按输入顺序一次读取多个文件并报告逐项错误。所有版本均由实际读取的整文件字节计算，继续用于原有条件写入。
- `check_lua_syntax` 和 `layout_check` 复用内置静态检查。它们检查授权工程的文件并返回版本，不执行项目。协议、配对和使用示例见 [MCP_SERVER.md](./MCP_SERVER.md#工具)，桌面跨文件对照见 [McpProjectWorkflowTest.kt](../app/src/test/java/com/nekolaska/mcp/server/McpProjectWorkflowTest.kt)。
- 本轮 258 项 JVM 测试与 Debug 构建通过。双文件夹具的工具往返从 5 次降至 4 次，响应体从 94,810 字节降至 4,680 字节；[验证记录](./MCP_SERVER.md#验证记录与剩余边界)区分桌面夹具和设备结果。

### 文件、会话与布局维护收口

- 文件列表粘贴和删除共用 native 写入令牌；结果决定提示及标签关闭。剪切保留待重试项，重试校验原目标副本后继续删除，不重复复制。Agent 的文件工具只走共享事务入口，旧历史仍可只读检查和验证导入。
- 普通会话保存、改标题和清空只访问目标记录及索引；原文、检查点版本和其他会话不随修改重写。出站 MCP 的配置、服务器 ID 与工程权限由 `mods/agent/McpSettings.lua` 维护，连接、目录和派发仍由 `MCPClient` 持有。
- 入站 MCP 写入在同一令牌下恢复未完成事务，健康写入和重试不读全量 UI 结果；共享 journal 元数据仍会检查。编辑器回到前台时统一安排结果补发。
- LuaLayout 按实际父容器创建参数，独立处理 `layoutDirection`，复用每节点的 View 及延后解析的边距。默认和显式旧预览共用准备、资源和装饰；旧构造契约仍可按需使用。相应设备验收包括主题样式、绝对位置、相对图片和编辑失败恢复，细节见 [LuaLayout.md](./LuaLayout.md)。
- 维护收口通过 59 套 Lua、272 项 JVM（其中 36 项布局测试）、文档清单和 Debug 构建。夹具记录普通会话保存不打开其他正文、入站健康写入及重试不调用 `listResults`、百分比外边距只解析一次；仍需验证 Android 真机渲染、文件系统和生命周期。

### MCP 回包与 APK 收尾

- 入站成功与失败统一返回 UTF-8 定长 JSON。23 项入站回归、Debug 构建及桌面同会话成功／失败交替对照通过；面板记录的是工具结果，仍须区分客户端有没有收完包。见 [MCP 回包排查](./MCP_SERVER.md#工具失败后助手仍在等待)及[验证记录](./MCP_SERVER.md#验证记录与剩余边界)。
- 新增回包编号、准备发送的 HTTP 状态和服务端时限标记。断线后 `get_transaction` 可直接按原 `requestId` 查登记和事务日志，不重发写入，也不把后续磁盘改动算到原事务上。
- [内置 Agent 的收尾](./TOOL_TASKS.md#内置-agent-的工具与回合状态)：重开换会话先结束旧回合，保存或刷新异常保留已结算结果、停止后续调用，未执行的卡片落到终态。出站 MCP 比较参数结构，线上仍发送原 JSON。手机外部助手偶发等待仍需客户端证据。
- 语言过滤的 Release 对照为 8.97 MiB → 8.44 MiB，节省约 540 KiB；已核对 DEX、Lua 文案和帮助未因过滤变动。AndroidX Navigation 和 Lottie 保留，R8 维持关闭。最新 Release 另含定长回包修正。

### 内置帮助与布局助手

- 外部模型可从 `search_docs` 定位随包帮助，再用 `read_doc` 取相关章节、示例与来源，沿用现有入站连接授权；原资源 URI 和工程文件工具继续可用。详见 [MCP_SERVER.md](./MCP_SERVER.md)。
- 布局助手覆盖内置模板、直接返回的字面量局部表、可搜索控件树、常用属性、明确的子表增删重排与绝对布局拖动。只读提示区分表达式、导入内容、重复 ID 等原因。正式加载器统一工程资源并收集预览诊断；直接保存等待编辑器确认落盘后才清除草稿。旧编辑页保留尚未完成真机对照的构造、资源与控件行为。详见 [LuaLayout.md](./LuaLayout.md#701-布局助手复用生产加载器)。

### 待设备与实际服务验收

- 用户在面板改版前报告当时的测试正常；此前有真实手机 HTTP 事务和 OpenCode 连接记录，见 [MCP_SERVER.md 的验证记录](./MCP_SERVER.md#验证记录与剩余边界)。最新版面板、会话隔离和编辑器保护通过桌面回归，尚未在手机复验。
- 入站真机冒烟优先确认：运行中切文件或重建 Activity 时保留草稿、按已提交版本刷新；ADB 断线后重新连接，读取原事务而不是重复写入。强杀、Inspector 和最低 API 的验收仍按对外服务计划记录，完成兼容性验收后再排新版入站适配。
- 出站目录与检查点用同一真实模型、同一个跨文件任务对比接续正确性、重复读取次数、总 token（含辅助摘要）与耗时。Claude／Gemini 直连及 New API 中转另行验收。现有项目计划《Agent 后续：MCP 与上下文压缩》保留这些待验项。

### 下一轮优先项

有设备时，先在已授权的测试工程确认工具失败能结束等待，再走一遍「搜索 → 按行批量读 → 小补丁 → 静态检查」。同时验证 ADB 重连、切标签和重建 Activity 后的草稿保护，以及已提交结果的编辑器刷新。实际模型读文件次数、上下文消耗和接续表现单独记录。外部 MCP 资源／提示模板、stdio、服务商托管联网和新版入站适配继续按需求单独排期。

### 提交归组

本轮从 `bde13b4` 接续。回查提交或验证时，按以下范围定位实现、文档和测试：

1. **内置 Agent／出站 MCP**：`app/src/main/assets/mods/agent/`、`app/src/main/java/com/nekolaska/ai/`、`app/src/main/java/com/nekolaska/agent/` 和 `app/src/main/java/com/nekolaska/mcp/McpHttpClient.kt`；包括上下文检查点、请求与流式结果、出站目录和权限、工程改名权限迁移，以及 `MainActivity` 销毁时的出站清理。
2. **入站 MCP 授权与编辑器保护**：连接面板和工程选择器、固定目录和历史校验、会话取消与删除重试、编辑器准备和草稿保护，以及定长 JSON 回包。入口在 `app/src/main/assets/mods/mcp/`、`app/src/main/java/com/nekolaska/mcp/server/` 和共享文件事务后端；编辑器桥接、配套界面资源及回归随这一组。
3. **入站搜索、读取与静态检查**：`McpProjectSearch.kt`、`McpTextLines.kt`、`McpProjectChecks.kt`，以及 `McpProjectBackend.kt` 中的只读工具接线、共享的整文件读取与版本计算、搜索／读取／检查回归和跨文件 HTTP 夹具。
4. **文件列表与布局维护**：文件列表真实结果和重试、共享写入令牌、LuaLayout 属性与父容器修正、默认与旧预览的共用准备，分别带对应回归。
5. **APK 语言资源**：`app/build.gradle.kts` 的中英文过滤及 [BUILDING.md](./BUILDING.md)，依赖版本变化另行核对。

共用文件按改动归组：`com/nekolaska/io/FileMutationEngine.kt` 同时包含内置检查点复核版本、入站授权与整文件读取；`McpProjectBackend.kt`、`McpProjectBackendTest.kt` 和 `com/nekolaska/io/ScopedFileMutationBackend.kt` 跨入站两组。双语资源中 `ai_*` 归内置 Agent／出站，`mcp_*` 归入站面板。每个提交须带上所用接口及回归；有依赖的变更可一起提交，避免按整文件拆出缺少实现的中间版本。

### 本地 APK

本轮源码的 `VERSION_CODE` 已升至 `72`。下列 APK 是升号前的版本 `71` 验收产物；验收记录以实际包的构建时间为准。

版本 `72` 的提交前验证：59 套 Lua、273 项 JVM、文档清单、构建维护检查与 `verifyRuntimeTakeover` 均通过。

- **当前 Release**：`app/build/outputs/apk/release/app-71-2026-11-29_19_45_13.APK`（`71_20261129_1945`，8,852,772 字节）。含语言过滤及 UTF-8 定长回包，已核对 APK 内容。
- **桌面回归对应的 Debug**：`app/build/outputs/apk/debug/app-71-2026-11-29_19_09_53.APK`，亦含上述两项改动。
- **历史对照**：18:47:59 的 Release 只有语言过滤，与上述两包版本码同为 `71`。11 月 6 日的测试 APK `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` 对应早期设备记录；新版设备测试需要重新生成匹配的应用包和测试 APK。

这些是本地 Git 忽略的产物；旧包确认无需对照后再清理。
