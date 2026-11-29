# Agent 重构实现状态

本文是重构范围和验证边界的摘要；Agent 当前模块、协议及存储以
[AIAgent.md](./AIAgent.md) 为主要入口，任务执行契约以 [TOOL_TASKS.md](./TOOL_TASKS.md)、
文件提交与恢复以 [FILE_MUTATIONS.md](./FILE_MUTATIONS.md) 为准；首页交接见 [HOME.md](./HOME.md)。
接续 Agent 开发时先读[下一轮接续](#下一轮接续)。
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

### 已交付基线：2026-11-29

`4d307d2`（版本码 `71`）让每个模型显式选择 Chat Completions、Responses、Claude Messages 或 Gemini GenerateContent，旧 `responses` 配置自动迁移。供应商、模型与协议共同标识辅助模型，因此摘要、标题和轻量子代理能使用正确的接口。接续规则与配置见 [AIAgent.md 的模型与协议](./AIAgent.md#模型与协议)。

四协议共享现有工具执行器与文件事务。Claude 和 Gemini 回放各自格式的工具结果及签名，凭据或路由变化后使用可移植历史。模型流中断不会派发未完成的工具，停止后已发布的文件事务仍由原 worker 收尾。摘要截断时回退到现有历史，不能把部分摘要当成成功结果写回。

已通过 54 套 Lua 行为测试、216 项 JVM 测试、文档清单检查和 Debug 构建。桌面夹具覆盖四协议多轮工具回传、终止状态、取消、原生签名回放和鉴权请求重定向。Claude／Gemini 真实服务商及 New API 渠道尚未在手机验收；[对外 MCP 的早期设备记录](./MCP_SERVER.md#验证记录与剩余边界)仍按各自的版本和场景解读。

### 1. MCP：先让工具目录稳定可诊断

- **起点：** [内置 MCP 客户端](./AIAgent.md#mcp-客户端内置助手调用外部工具)与[对外服务](./MCP_SERVER.md)是两条路径。内置客户端先探测 `2026-07-28`，仍回退旧初始化及旧 HTTP+SSE；手机对外服务保持 loopback `2025-11-25`。改客户端从 `app/src/main/assets/mods/agent/MCPClient.lua` 的初始化、目录刷新和路由发布入手。
- **第一步验收：** 给各服务器独立的连接/发现状态和脱敏诊断；同一服务器合并刷新，慢服务器不阻塞其他服务器。按服务器配置代际和授权身份发布工具目录；切换配置时丢弃旧刷新结果，请求和工具路由使用一致快照。用两台本地替身验证一台挂起时另一台仍可发现和调用，并验证精确取消不影响兄弟调用。
- **目录稳定后：** 加工程级工具启停、缓存失效与 schema 预算。旧协议仅在有能力且能收到通知时处理 `list_changed`；无通知通道用 TTL。现代协议补齐缓存 scope、分页和 `ttlMs=0` 处理。把已验证的原始参数 JSON 保留到 `tools/call` 编码边界，回归空数组、`null` 和镜像参数头一致性；模型历史保真目前不会自动解决 MCP 出站重新编码。
- **对外服务：** 优先完成活动重建、可见编辑器刷新/草稿、USB 重连、强杀恢复、Inspector 和最低 API 真机验收。之后再增新版适配，保留已验证的旧握手和固定工程授权、版本校验、`requestId` 去重。

### 2. 上下文压缩：先对齐预算，再保存检查点

- **起点：** `app/src/main/assets/mods/agent/ContextManager.lua` 目前按消息估算历史预算、对工具组一起裁剪；`AgentChat` 在发包阶段才会估算工具定义开销。已有压缩可能以摘要替换旧消息。详细现状见 [AIAgent.md 的上下文管理](./AIAgent.md#上下文管理)。
- **第一步验收：** 冻结模型、编辑器上下文与本轮可见工具快照，用同一编码路径计算消息、系统指令、原生续接块、工具 schema 与预留输出。当前用户目标和活跃工具批次完整保留；辅助模型按自己的预算裁摘要输入。遇到明确的上下文超限可重建一次请求，不重复执行已完成的工具。
- **预算稳定后：** 将摘要作为 `ConversationStore` 的可恢复检查点，保留原始会话。检查点带覆盖范围和版本；文件事实来自已确认事务及版本，不能从调用意图推断。保存前核对工程、会话、代际和记录版本，拒绝迟到摘要覆盖新历史。用同一模型和跨文件长任务对比接续正确性、重复读取次数及 token（含摘要开销）。

详细任务顺序和用例见项目计划《Agent 后续：MCP 与上下文压缩》。以上两项规划尚未实现；优先从独立 MCP 刷新与工具快照开始，共享该快照的上下文预算随后接入。服务商托管联网、MCP 资源显式接入和其他扩展分别验收。
