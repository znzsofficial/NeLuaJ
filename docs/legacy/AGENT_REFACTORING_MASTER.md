# Agent 重构实现状态

本文是重构范围和验证边界的摘要；Agent 当前模块、协议及存储以
[AIAgent.md](./AIAgent.md) 为主要入口，任务执行契约以 [TOOL_TASKS.md](./TOOL_TASKS.md)、
文件提交与恢复以 [FILE_MUTATIONS.md](./FILE_MUTATIONS.md) 为准；首页交接见 [HOME.md](./HOME.md)。
接续当前工作先读[工作台与 Builder 交接](#工作台与-builder-交接)；Agent 的历史基线与协议待验见[下一轮接续](#下一轮接续)。
不将设计目标或测试通过等同于完整验收。旧方案见
`AGENT_REFACTORING_PLAN.md`、`PHASE_1_REFACTORING_SPEC.md` 和
`PHASE_2_REFACTORING_SPEC.md`；其中的双模容器等设计已不再采用。

## 工作台与 Builder 交接

**下一轮开发入口**：[压缩后接续](../DEVELOPMENT_ROADMAP.md#压缩后从这里开始) → [定义跳转与返回](./HOME.md#定义跳转与返回) → [20:47 验证记录](./HOME_VALIDATION.md#2026-12-12-编辑器与临时目录)。两仓编译平台 37.2，Standard 仍为可选底包。14:53 为 R0 基线，19:22 Builder 已验双模式，之后的 APKEditor 资源释放变更仅完成桌面验证。API 26 暂停。下方真机与协议待验独立跟踪。

当前分发版本为本体 `75` 与 Builder `1.3.3`（版本码 `14`）。两端以 `82e86cf`／`93032fe` 对应的 `74`／`1.3.2` 修正版为基线，收口文件栏与打包动效、窄窗布局和文案。[本地 APK](#本地-apk)记录签名包；[动效回归](./HOME_VALIDATION.md#2026-12-09-文件栏与打包动效回归)区分 Debug 验收和正式包覆盖安装。保留两仓的 `gradle/libs.versions.toml` 及 Builder 的 `gradle/wrapper/gradle-wrapper.properties` 工作区配置。

- **工程与编辑器**：[HOME.md](./HOME.md) 记录工程搜索、会话跳转、查找替换的文件绑定与窄窗策略。`empty`「空白工程」排第一，以一行 `activity.setContentView(res.layout.main)` 加载独立空布局；现有 `blank`「空白页面」继续带工具栏逻辑和示例文案。入口、布局、项目自带模块、沙盒与打包的差异优先查[工程开发约定](../../legacy/app/src/main/assets/res/doc/project_development.md)，供内置 Agent 和外部 MCP 共用。
- **布局与 Agent**：[布局助手](./LuaLayout.md#702-首次编辑与草稿恢复)区分「点选控件」「测试交互」「应用到预览」与写回源文件；未应用的字段要处理后才能切换，版本冲突保留草稿，旧编辑入口仍用于兼容。Agent 输入旁显示模型与本次附带的编辑器内容，工具按回合折叠，文件确认显示目标、范围及后果；入站 MCP 的监听状态与出站工具目录可用是两回事。入口见 [AIAgent.md](./AIAgent.md#ui-与国际化) 和 [MCP_SERVER.md](./MCP_SERVER.md#从编辑器打开连接面板)。
- **随包文档**：12-07 工作台联验后继续整理了 `res` 运行时和内置文档。编辑器 Agent 从应用根目录读取随包文档；MCP 返回相关文档 ID，正文示例同步当前 API。这些改动已进入 12-08 的本体 Debug。
- **四套新模板**：2026-12-08 追加了网络数据、文件导入／导出、底部多栏目和离线资料库。本体 74 已包含这些模板；验证所用 Debug 的路径、哈希和验证边界见[四套模板实测](./PROJECT_TEMPLATES.md#2026-12-08-四套模板实测)。
- **编辑器工程树**：文件 Tab 普通字号约 38dp，恢复工作区后显示活动标签。目录和工程树共用扫描与文件操作；进退目录有方向反馈，树只更新受影响的分支。慢读局部占位，热读不闪加载提示。定位、按需展开和显式写入目标见 [HOME.md](./HOME.md#工程树和目录视图)。
- **配套 Builder**：从 IDE「项目 → 打包 APK」交接经过保存及 canonical 工程根校验。预检冻结项目和底包，确认页首屏显示工程、底包、签名、输出，详情可展开。应用卡随内容滚动；底部主操作随阶段更新，类选择返回只回到等待。成功回执与构建历史共用成品信息，交接系统安装器或分享前再次核验。Android 14 的普通单 APK 可能返回 `null` 的 `splitNames`，按无拆分处理；真正的拆分底包仍拒绝。实现与验收入口在 Builder 仓库的 `docs/BuilderMaintenance.md`。

续接顺序：

1. 先区分[模拟器已覆盖的主流程](./HOME_VALIDATION.md#2026-12-07-工作台与-builder-模拟器联验)与[待验设备矩阵](./HOME_VALIDATION.md#android-设备矩阵)。实体设备优先确认同证书覆盖安装、分享交接、三键／手势和窄分屏、大字体、非默认动态配色及 TalkBack。项目待办保留工作台、模板、布局和配套安装的未覆盖场景，已验主流程无需整套重跑。
2. [最终 Debug 联验](./HOME_VALIDATION.md#2026-12-12-本地回归)已覆盖模拟器入站 MCP 只读回环及工具报错后的后续请求。令牌、写入、真实模型和出站服务仍需联验。手机偶发等待再次出现时，记录实际 APK、客户端、工具和 `X-NeLuaJ-Trace-Id`；有写入时用原 `requestId` 调 `get_transaction` 查结果。见[工具失败后助手仍在等待](./MCP_SERVER.md#工具失败后助手仍在等待)。
3. 清单、设置、双页导航和 WebView 的新建工程已迁移到正文布局表，已有工程保留 `Screen.wrap` 兼容。清单和设置已可原地重试读取；写入失败后尝试恢复原值，已用模拟存储验证同进程回读，实际磁盘故障仍待设备验证。文件导入／导出应使用支持 SAF URI 选择器的新底包。Builder 预设、排除规则与自选底包的兼容性按独立需求跟进。旧布局加载器已完成最小工程对照，保留兼容入口直至真机验证。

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
  编辑器等待超时及事务 token pin 等逻辑。套件清单见 [tests/README.md](../../tests/README.md)。
- `testDebugUnitTest` 是本地 JVM 测试，Android Framework 行为有桩限制；
  `assembleDebug` 通过只代表构建成功。
- 仍需真机验证：快速切会话、后台/销毁、停止与确认交错、长列表滚动、
  IME、Markdown 视觉效果和各网关请求。未经实测不标注“全面验收”或“100% 覆盖”。

## 下一轮接续

以下小节保留发布 `73`／`1.3.1` 前后的历史基线；当前工作区和新验收包以[本轮交接](#工作台与-builder-交接)为准。

### 发版前收口

本轮实施对应 Project knowledge《发版前收口：创建工程页与布局助手》。

1. **创建工程**：补齐繁中台湾／香港文案。三步分别呈现模板卡片、主要配置和创建前确认；所选主题和已输入内容保留，模板冲突沿用生成器的兼容规则。见[创建流程](./PROJECT_TEMPLATES.md#创建流程)。
2. **布局助手**：点「运行工程预览」后，有可安全修改的节点就直接进入编辑。成功恢复的草稿优先，纯预览仍可手动检查；一次保存、冲突草稿和兼容入口继续可用。见[首次编辑与草稿恢复](./LuaLayout.md#702-首次编辑与草稿恢复)。
3. **配套联验**：按[设备清单](./HOME_VALIDATION.md#本批候选包联验)用同一对包检查创建、编辑、打包和覆盖安装。保持本体先发、Builder 配套的顺序；用户确认打包后才提交，推送另行授权。

本轮范围止于这三项。其余四套模板的结构迁移、打包预设／排除规则与旧 Layout Helper 退役分别排期。

### 双仓发版复审

- 创建后的编辑器入口、特殊字符脚本路径和 Android 包名一起复核；繁中台湾／香港的创建和 MCP 连接均有各自的实际文案。
- 布局助手补齐兼容入口的执行确认、首次预览失败时的草稿出口、跨票据草稿清理及重排选区。已保存但编辑器刷新异常时，原标签可保留未保存的输入并选择磁盘最新版。
- Agent 打包只使用确认时固定的工程目录；停止后的子事务结果仍归原回合。IDE 与 Builder 的设置页并发保存使用同一把文件锁；旧数值字段、权限短名和 LuaJ++ 四位 Unicode 转义在两仓用同一规则读取。
- Builder 在返回前台后继续最新工程请求，换签发布阶段保留提交结果；预检拦截旧底包无法运行的 Lua，解包缓存缺文件时重新解包，未拆 DEX 的产物核对全部 DEX。导出先核对目的地成品，再写历史记录。自选底包的 SDK 下界、图标变体、受版本限制的同名权限、直读资产及历史身份／缓存回收边界留在后续待办。

### 统一 init.lua 管理

工程设置、源码编辑和 Builder 预检以同一份 `init.lua` 为准。工程列表、配置页、Agent 打包交接和 Builder 都静态读取；运行旧工程时保留原脚本执行路径，Activity／LuaService 也读取 `return { ... }` 的配置。自定义字段不参与表单写回。计算型受管字段进入源码编辑，诊断有实际位置时可跳行。

- 本体由 `ProjectInitEditor` 提供静态配置读写，保存用 `FileMutationEngine` 的整文件版本。Builder 的 `InitConfigFile` 使用完整原文作为表单基线并同目录原子发布。两边都复核落盘内容；曾打开的源码只有缓冲区干净才刷新，旧表单不会静默覆盖外部更改。
- 两个仓库独立构建，共同维护完全相同的 `LuaConfig.kt`、`LuaConfigParser.kt`、`InitConfigLock.kt`（`com/nekolaska/ktx/io`）与 `InitConfigContract.kt`、`InitConfigWriter.kt`（`com/nekolaska/data`）。改其中一个时同步另一仓库同路径。`InitConfigDocument.edit()` 返回已核对的文档，IDE 和 Builder 不再各自重复解析；Builder 设置与预检共用 `ProjectInitValues`。旧工程缺省 SDK 保持 Builder 的 `21/29`，版本码 `100`，调试关闭；新模板仍写入自己的值。权限短名和完整 Android 名称合并，完整自定义权限保留。详见[使用说明](../../legacy/app/src/main/assets/res/doc/init_lua_zh.html)和[打包交接](./BuilderHandoff.md)。
- 桌面闭环：本体 Lua 桥把返回表中的旧别名 `version_name` 从 `1.0` 改为 `2.0-beta`；候选源码保留注释、引号、BOM、CRLF、权限和自定义字段，再由实际运行时加载。Builder 取同一个文件做冻结预检并重建 `app-72-2026-12-05_23_15_22.APK`，核对 APK 的应用名、包名、版本、SDK、权限和逐字节一致的 `assets/init.lua`。备注修改也会使旧表单的保存被拒绝。9 套定向 Lua 回归、本体 5 项和 Builder 31 项 JVM 测试通过；配套 Debug 包为 `Builder-2026-12-05_23_15_49-1.3.0.APK`。
- 代码整理后复验：App `app-72-2026-12-05_23_26_59.APK`、Builder `Builder-2026-12-05_23_30_03-1.3.0.APK`。本体 5 套定向 Lua 回归、两仓共 42 项定向 JVM 测试通过；设置桥导出文件与整理前逐字节相同，Builder 再次用真实底包完成重建核对。
- 独立复核后补齐两处：未改动的 `init.lua` 离开标签时仍保存光标；无关的单变量标量 `local` 保留原文，项目列表仍可读取应用名和包名。受管别名和 `_ENV` 的局部声明仍须在源码处理。定向光标、解析／写回和真实底包重建复验通过；该轮 Debug 包为 `app-72-2026-12-05_23_39_19.APK` 和 `Builder-2026-12-05_23_39_30-1.3.0.APK`。
- [项目设置与 Builder 的设备检查](./HOME_VALIDATION.md#项目配置与-builder)仍待验，继续使用现有 App/Builder 待办。文件排除规则和打包预设仍是候选。

### 同批收口：工程 MCP、帮助与 Builder

这一阶段从本体 `05af6e0`、Builder `1702490` 接续，当时工作版本为 `72`／`1.3.0`；随后随 `73`／`1.3.1` 收口提交并推送。这里保留当时的实现和复验记录。

本批计划存放在 Project knowledge《同一批完成：工程 MCP、帮助与 Builder 打包》。本体的[当前工程 MCP 入口](./MCP_SERVER.md#从编辑器打开连接面板)、[帮助目录与阅读](./HOME.md#帮助目录与阅读页)，和独立 Builder 的签名、打包／产物两组一起收口（见 Builder 仓库 `docs/BuilderMaintenance.md`）。签名、回包与写入事务的旧行为只能按本轮明确变更调整；无需重新设计协议、APKEditor 或运行时。

本体定向验证通过：改动 Lua 的语法检查、5 套 Lua 行为回归、18 项入站 MCP JVM 回归、资源合并和文档清单检查。覆盖当前工程预选、旧面板操作隔离、同文件写入保护、帮助入口和返回。Android 界面与安装链仍需设备对照；现有待办已补齐场景。

Builder Debug 构建与 24 项定向 JVM 回归通过：签名身份稳定、工程副本及旧底包 ABI、同证书连续签名与导出、已选签名方案和 `.idsig` 核验、取消及失败清理。验签使用桌面测试 APK；尚未在手机上完成工程打包和更新安装。

后续补齐的改动及证据：

- 本体日文 Lua 与原生资源已打入 `app-72-2026-12-05_22_09_51.APK`。日文帮助目录可搜索，正文有英文版时用英文版；修复了日文分类词影响中英文搜索的问题。语法、3 套定向 Lua 回归及文档清单通过，日语实机界面待验。
- Builder 手写改写层已拆为 `BuildPipeline`、`BuildManifest` 和 `DecodedApkResources`。`Builder-2026-12-05_21_21_00-1.3.0.APK` Debug 构建及 22 项定向 JVM 测试通过。真实底包 `app-72-2026-12-05_19_12_37.APK`（此前 61 项运行时定向 JVM 测试通过）用来实际解包、重建和读回；关闭 Lua 前台服务只移除目标服务，通知监听、沙盒和 Agent 保活仍在。
- Builder 自选底包兼容、JKS 别名和构建历史已实现；构建结果与历史共用 APK 核验交接。42 项定向 JVM 测试通过；最终对自选底包清单和资源再做 14 项定向复验，并用 `app-72-2026-12-05_23_39_19.APK` 实际重建并读回清单。配套 Builder 为 `Builder-2026-12-06_11_51_24-1.3.0.APK`。真机安装、系统授权返回与 Layout Helper 新旧对照仍用现有待办。
- Blank 和 Form 的入口显式加载布局再调用 `Screen.show(layout)`，标题沿用 `init.lua` 的应用名，正文直接返回可编辑的布局表；其余四套仍用 `Screen.show("res.layout.main")` 与布局中的 `Screen.wrap`。从有工具栏的页面切换到无工具栏时，`Screen.show` 会清理自己注册的 ActionBar。用法见 [项目模板](./PROJECT_TEMPLATES.md#生成工程里的页面入口)；真机检查并入原模板验收。

每仓集中做一次定向检查，Gradle 串行；失败只补验影响范围。未经授权不升号、不提交、不推送。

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
- 工具目录和检查点阶段通过 57 套 Lua 回归、222 项 JVM 测试。夹具验证挂起与健康服务器并存、凭据换代、401/403、分页、零 TTL、取消、原始 JSON 保真；以及四协议预算、文件版本和编辑后拒绝旧检查点。测试位置见 [tests/README.md](../../tests/README.md)。

### 对外 MCP 程序阅读和检查

- `search_files` 提供文件名和内容两种命中信息、行号、短片段及扫描／命中省略标记，旧 `paths` 和 `nextOffset` 继续使用。
- `read_file` 支持按行读、单独返回文本或 Base64；`read_files` 可按输入顺序一次读取多个文件并报告逐项错误。所有版本均由实际读取的整文件字节计算，继续用于原有条件写入。
- `check_lua_syntax` 和 `layout_check` 复用内置静态检查。它们检查授权工程的文件并返回版本，不执行项目。协议、配对和使用示例见 [MCP_SERVER.md](./MCP_SERVER.md#工具)，桌面跨文件对照见 [McpProjectWorkflowTest.kt](../../legacy/app/src/test/java/com/nekolaska/mcp/server/McpProjectWorkflowTest.kt)。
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

1. **内置 Agent／出站 MCP**：`legacy/app/src/main/assets/mods/agent/`、`legacy/app/src/main/java/com/nekolaska/ai/`、`legacy/app/src/main/java/com/nekolaska/agent/` 和 `legacy/app/src/main/java/com/nekolaska/mcp/McpHttpClient.kt`；包括上下文检查点、请求与流式结果、出站目录和权限、工程改名权限迁移，以及 `MainActivity` 销毁时的出站清理。
2. **入站 MCP 授权与编辑器保护**：连接面板和工程选择器、固定目录和历史校验、会话取消与删除重试、编辑器准备和草稿保护，以及定长 JSON 回包。入口在 `legacy/app/src/main/assets/mods/mcp/`、`legacy/app/src/main/java/com/nekolaska/mcp/server/` 和共享文件事务后端；编辑器桥接、配套界面资源及回归随这一组。
3. **入站搜索、读取与静态检查**：`McpProjectSearch.kt`、`McpTextLines.kt`、`McpProjectChecks.kt`，以及 `McpProjectBackend.kt` 中的只读工具接线、共享的整文件读取与版本计算、搜索／读取／检查回归和跨文件 HTTP 夹具。
4. **文件列表与布局维护**：文件列表真实结果和重试、共享写入令牌、LuaLayout 属性与父容器修正、默认与旧预览的共用准备，分别带对应回归。
5. **APK 语言资源**：`legacy/app/build.gradle.kts` 的中英文过滤及 [BUILDING.md](./BUILDING.md)，依赖版本变化另行核对。

共用文件按改动归组：`core/workspace/src/main/java/com/nekolaska/io/FileMutationEngine.kt` 同时包含内置检查点复核版本、入站授权与整文件读取；`McpProjectBackend.kt`、`McpProjectBackendTest.kt` 和 `core/workspace/src/main/java/com/nekolaska/io/ScopedFileMutationBackend.kt` 跨入站两组。双语资源中 `ai_*` 归内置 Agent／出站，`mcp_*` 归入站面板。每个提交须带上所用接口及回归；有依赖的变更可一起提交，避免按整文件拆出缺少实现的中间版本。

### 本地 APK

**75／1.3.3 正式签名 Release**（[工作台动效、打包页与文案收口](./HOME_VALIDATION.md#2026-12-09-文件栏与打包动效回归)）：

- **NeLuaJ+ 75**：`legacy/app/build/outputs/apk/release-signed/app-75-2026-12-09_16_07_59.APK`，版本名 `75_20261209_1607`，SHA-256 `11eacb0bc67d8822c93ecfc846cb49ade0c2163778ebddf1b8e944774b588f46`。
- **Builder 1.3.3**：`../NeLuaJ+Builder/app/build/outputs/apk/release-signed/Builder-2026-12-09_16_09_00-1.3.3.APK`，版本码 `14`，SHA-256 `2bfd768c6e8462ab885095f2860c6c51de9462999f807a3a65f4a713bdc58bca`。

两包已读回清单并通过对齐检查及 V2 验签，沿用上一版分发证书。签名证书 SHA-256：`8a01cb538e2f8530c5b984a30cadacc6b19c6a978ade849f52aab0ee27766af8`。本体成品中 16 个修改或新增的 Lua 资产与源码逐字节一致。Android 14 AVD 覆盖安装 `74 → 75` 与 `1.3.2 → 1.3.3` 两端通过，保留文件访问授权，可正常启动。

**74／1.3.2 修正版 Release**（包含 [MD3 Expressive 和工作台功能回归修复](./HOME_VALIDATION.md#2026-12-08-工作台功能回归复查)）：

- **NeLuaJ+ 74**：`legacy/app/build/outputs/apk/release-signed/app-74-2026-12-08_23_03_00.APK`，版本名 `74_20261208_2303`，SHA-256 `7bbfe8aca4000300a5e914d94797c24a3f0468222c06aa0380b0578486ec254e`。
- **Builder 1.3.2**：`../NeLuaJ+Builder/app/build/outputs/apk/release-signed/Builder-2026-12-08_23_03_40-1.3.2.APK`，版本码 `13`，SHA-256 `ebe3ff14222c5efa4e47e05d019143a8d125192280d484db8e19c17b8007e745`。

两份修正版沿用下列同版本初版的分发证书，已核对 APK 清单和 V2 签名。本体中 34 个修改或新增的随包文件均与源码逐字节一致。Android 14 AVD 上从同版本初版覆盖安装，文件访问授权保留，两端主界面正常打开。

**2026-12-08 的 74／1.3.2 初版 Release**：

- **NeLuaJ+ 74**：`legacy/app/build/outputs/apk/release-signed/app-74-2026-12-08_19_52_55.APK`，版本名 `74_20261208_1952`，SHA-256 `c856b9383a9d4f6c06a30b047cb0b2e472d9099013e8e3bc784d0bc7a4584d89`。
- **Builder 1.3.2**：`../NeLuaJ+Builder/app/build/outputs/apk/release-signed/Builder-2026-12-08_19_55_20-1.3.2.APK`，版本码 `13`，SHA-256 `c4f524c8584d22820b5486b7aa015d4cc2cbe6cfdad3255bf65fa6512f5fcb69`。

两端 Release 均已构建，成品包名与版本从 APK 清单读回核对，V2 验签通过，证书 SHA-256 与上版相同：`8a01cb538e2f8530c5b984a30cadacc6b19c6a978ade849f52aab0ee27766af8`。Android 14 AVD 的[同证书覆盖安装与启动检查](./HOME_VALIDATION.md#2026-12-08-正式签名包覆盖安装)通过。

**文件栏 Debug 验收包**：本体 `legacy/app/build/outputs/apk/debug/app-73-2026-12-08_19_23_50.APK`，版本码 `73`，SHA-256 `16fed192df0ba050cde004df5db103cfbc7cfe4bb44d79f23f287bd78c219644`。该包做了[文件栏定向复验](./HOME_VALIDATION.md#2026-12-08-工程树模拟器验证)，配对创建、打包和安装的记录对应 12-07 模拟器联验的 APK。

**2026-12-07 工作台改版 Debug 验收包**（未替换下列分发包）：

- **NeLuaJ+**：`legacy/app/build/outputs/apk/debug/app-73-2026-12-07_21_54_07.APK`，版本码 `73`，版本名 `73_20261207_2154`，SHA-256 `3398af231a75c44c81beb51a35a5cad0dd5b7ed23b3003e6534f425c25a32ddb`。
- **Builder**：`../NeLuaJ+Builder/app/build/outputs/apk/debug/Builder-2026-12-07_21_00_25-1.3.1.APK`，版本码 `12`，版本名 `1.3.1`，SHA-256 `97a811fbb33d86f52a8889f098e65b539881b3ac8eed48d66d3e1cbdd402429d`。

合稿通过 61 套 Lua、本体 331 项 JVM、Builder 100 项 JVM（含实际底包重建）及两端 Debug 构建。高亮失败保护、字号策略和最后一批文案另作定向复验；全量与定向结果不相加。模拟器分阶段使用的 APK 见[实际运行记录](./HOME_VALIDATION.md#2026-12-07-工作台与-builder-模拟器联验)。本批证据来自本机，未核验远程 CI。

**已签发的本体 Release 73 修正版**：`legacy/app/build/outputs/apk/release-signed/app-73-2026-12-06_19_42_44.APK`，版本码 `73`，版本名 `73_20261206_1942`，SHA-256 `05561c5f8c80a931389f29a475db8d848d5e8cd1f8771482aca59617cba5e9c2`。

**已签发的 Builder 1.3.1 底栏修正版**：`../NeLuaJ+Builder/app/build/outputs/apk/release-signed/Builder-2026-12-06_20_46_23-1.3.1.APK`，版本码 `12`，SHA-256 `f617f4d47b479a6450228b80b47cfaf78a9826d8e018742957603a38597b1a32`。这两份分发包均通过 V2 验签，证书 SHA-256 为 `8a01cb538e2f8530c5b984a30cadacc6b19c6a978ade849f52aab0ee27766af8`。

修正版恢复快捷工具栏与符号栏默认 `14sp`，修正字号保存和独立类名提示栏；布局助手右上角菜单继承当前动态配色。编辑器日志及 API、资源、媒体、导入分析等工具页使用应用内反馈，复制保留完整内容。中英文首页帮助已补字号入口。五套定向 Lua 回归、桌面复制和弹窗冒烟、文档清单及 Release 构建通过；真机显示和覆盖更新见 [73 修正版检查](./HOME_VALIDATION.md#73-本体修正版实机检查)。

首批配套 Release 分发包（本体 73 初版留作对照）：

- **NeLuaJ+**：`legacy/app/build/outputs/apk/release-signed/app-73-2026-12-06_18_39_55.APK`，版本码 `73`，版本名 `73_20261206_1839`，SHA-256 `3c7c722ea59fe5833e7f37b8b03b9ee5bf9e4a2e700e438834667d6633411dae`。
- **Builder**：`../NeLuaJ+Builder/app/build/outputs/apk/release-signed/Builder-2026-12-06_18_41_00-1.3.1.APK`，版本码 `12`，版本名 `1.3.1`，SHA-256 `6169ebf08973293194e9d96eb39b3f1e3cda8cfcc2e58e93801544866b673547`。

两份 Release 均通过 V2 验签，并与上一版分发证书的 SHA-256 `8a01cb538e2f8530c5b984a30cadacc6b19c6a978ade849f52aab0ee27766af8` 一致；包名和版本从签名后的 APK 读回核对。设备上的安装和覆盖更新尚未执行。

布局表收尾的配套 Debug 联验包：

- **NeLuaJ+**：`legacy/app/build/outputs/apk/debug/app-73-2026-12-06_18_32_41.APK`，版本码 `73`，版本名 `73_20261206_1832`，SHA-256 `f00a36e3d9aa530e81651aa2343dab55c63053a995a9455586789b1080ad8b5f`。
- **Builder**：`../NeLuaJ+Builder/app/build/outputs/apk/debug/Builder-2026-12-06_18_32_47-1.3.1.APK`，版本码 `12`，版本名 `1.3.1`，SHA-256 `957ac05972214650476587a70e8ee2f61b1b664262c8fed85f02112bcf4cb341`。

布局表收尾通过 10 套定向 Lua 测试、61 项布局 JVM 测试、桌面导入分析和 API 查询冒烟及文档清单；24 个变更资源与本体 APK 逐字节一致。两包按实际清单核对版本并通过 V2 验签，证书 SHA-256 均为 `7cb152cda58b2a29922ab2e7762e134065189f0b183b65eb28cc0fbdcee704f7`。Builder 的 `BuildPipelineTest` 用这份 73 底包和 IDE 写出的 `init.lua` 完成冷解包、热命中和逐出 `classes2.dex` 后的恢复，核对二进制清单、全部 DEX 和原样配置文件；已核对 APK 中四种语言的标题及菜单资源。

该次历史验收没有 ADB 设备；后续模拟器结果另见[工作台联验](./HOME_VALIDATION.md#2026-12-07-工作台与-builder-模拟器联验)。正式版覆盖安装需要同一个分发证书。

升号前的配套 Debug 对照：

- **NeLuaJ+**：`legacy/app/build/outputs/apk/debug/app-72-2026-12-06_16_47_57.APK`（版本码 `72`，版本名 `72_20261206_1647`，SHA-256 `18c523199f85af0debda4700086ab3f66d3601bc3a541bc0a3d27a7831171489`）。66 个变更及新增资源与当前源码逐字节一致。
- **Builder**：`../NeLuaJ+Builder/app/build/outputs/apk/debug/Builder-2026-12-06_16_48_09-1.3.0.APK`（版本码 `11`，版本名 `1.3.0`，SHA-256 `9922fb99db53146218d53533b4d88a231463e0c0ab85ff6ac706cf203592e4e2`）。用这次的本体作为真实底包完成冷解包、热命中及缺失 `classes2.dex` 后恢复；核对全部 DEX、清单及由本体设置桥写出的 `assets/init.lua` 原始字节。

此前同批完整桌面验证通过 61 套 Lua、本体 324 项和 Builder 85 项 JVM 测试。复审后通过 20 套受影响的 Lua、本体 101 项定向 JVM、Builder 全部 100 项 JVM、文档清单和 `verifyRuntimeTakeover`；Windows 独立进程占用配置锁时，IDE 保存不能进入发布。两包通过 V2 验签，证书 SHA-256 均为 `7cb152cda58b2a29922ab2e7762e134065189f0b183b65eb28cc0fbdcee704f7`，与本机上一轮 Debug 一致。本机历史 Release `app-72-2026-11-29_20_04_02.APK` 的证书不同，不能被本批 App Debug 包覆盖。ADB 无设备；安装、覆盖更新及实际触摸仍按[同一轮设备清单](./HOME_VALIDATION.md#本批候选包联验)检查。

本体后续修正版：`legacy/app/build/outputs/apk/debug/app-72-2026-12-06_17_18_18.APK`（版本码 `72`，版本名 `72_20261206_1718`，SHA-256 `269a7e663a87b34602a5ebc63fbf69fd04c6be61a1d3031c2d11d7f8ae325170`）。修正表单预览挂载时的 LuaJava 拦截器构造，创建页去掉卡片内的直角色块，布局助手把常用属性和保存放到主路径。4 套定向 Lua、60 项 JVM 通过，含真实 LuaJava 调用 `setInterceptor` 的回归；已核对资源入包与 V2 签名。本项只重建本体，设备继续配用上列 Builder，本次没有重跑 Builder 桌面联验。

布局助手分栏、文案跳转、属性补充与 Builder 标题本地化的 Debug 包：本体 `app-72-2026-12-06_17_40_10.APK`（SHA-256 `f6347f03b4672d6fb148d53850ed6afca9f0f7d80efc24b229f1f8baf363ec09`），Builder `Builder-2026-12-06_17_40_29-1.3.0.APK`（SHA-256 `8ad6e6503ad37acc405a88455d8d636d2d30b644d10d60fe24c130008aa47b48`）。5 套定向 Lua、58 项布局 JVM 以及四套 Builder 标题与菜单资源核对通过，两包已验签。Android 设备上的分隔栏拖动、输入法与标题显示纳入同一轮设备验收。

已发布的版本 `72` 基线（`c0daf92`）提交前通过 59 套 Lua、273 项 JVM、文档清单、构建维护检查与 `verifyRuntimeTakeover`。下列为升号前的历史对照：

- **历史 Release**：`legacy/app/build/outputs/apk/release/app-71-2026-11-29_19_45_13.APK`（`71_20261129_1945`，8,852,772 字节）。含语言过滤及 UTF-8 定长回包，已核对 APK 内容。
- **历史 Debug**：`legacy/app/build/outputs/apk/debug/app-71-2026-11-29_19_09_53.APK`，亦含上述两项改动。
- **历史对照**：18:47:59 的 Release 只有语言过滤，与上述两包版本码同为 `71`。11 月 6 日的测试 APK `legacy/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` 对应早期设备记录；新版设备测试需要重新生成匹配的应用包和测试 APK。

这些是本地 Git 忽略的产物；旧包确认无需对照后再清理。
