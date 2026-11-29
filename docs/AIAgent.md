# 内置 AI Agent

NeLuaJ+ 的内置 AI 助手是面向当前工程的编码 Agent。模型可选 Chat Completions、Responses、Claude Messages 和 Gemini GenerateContent 流式接口。回合状态机（`AgentTurn`）驱动工程文件工具、隔离 Lua 沙盒、MCP 工具和运行／打包交接，也支持只读工具并行、子代理、上下文压缩和文件变更撤销。工具循环默认不限轮数，可通过 `ai_max_rounds` 配置上限。

本文描述当前代码行为，不是历史重构计划；文件存在不代表 Android 集成已经验收。维护约束和验证分层见 [MAINTENANCE.md](./MAINTENANCE.md)。下文 `mods/`、`res/` 相对 `app/src/main/assets/`，`com/` 相对 `app/src/main/java/`。用户可见说明位于：

- `app/src/main/assets/res/doc/agent_zh.html`
- `app/src/main/assets/res/doc/agent_en.html`
- `app/src/main/assets/res/doc/sandbox_zh.html`
- `app/src/main/assets/res/doc/sandbox_en.html`
- `app/src/main/assets/res/doc/agent_docs.md`

首页跨工程会话入口、安全返回、pending 导航与工程改名关联见 [HOME.md](./HOME.md)。本文聚焦 Agent 本身，不重复首页操作指南。

## 功能入口

- `app/src/main/assets/activities/main/Actions.lua` 打开 AI 助手。
- `mods/agent/ChatUI.lua` 创建并展示全高 `BottomSheetDialog`。
- `res/layout/ai_chat_panel.lua` 定义聊天面板、消息区、输入区和操作按钮。
- 打开面板时会异步预取 MCP 工具，避免在主线程进行网络请求。
- 关闭面板只保存会话，不取消正在执行的模型请求或工具链；重新打开后会重建消息并继续显示内存中的流式响应。

## 模块结构

### Lua 层

| 文件 | 职责 |
|------|------|
| `mods/agent/AgentChat.lua` | 组合根：内置系统提示词、工具装配、平台工具实现、编辑器上下文，以及各子模块依赖注入 |
| `mods/agent/ToolSchemas.lua` | 内置工具 schema 入口；工具清单以源码为准，不手写工具总数 |
| `mods/agent/ToolRegistry.lua` | 工具定义与元数据入口；`ToolSchemas` 导出兼容 schema，行为边界仍须通过执行器与回归验证 |
| `mods/agent/AgentTurn.lua` | 回合状态机：generation 守卫、加载状态、keepalive、压缩触发、请求生命周期与工具循环；只读白名单工具组成并行批 |
| `mods/agent/ChatUI.lua` | 聊天面板装配、流式渲染入口、确认对话框、会话/模型/MCP/设置管理入口 |
| `mods/agent/SessionState.lua` | 当前会话工作集：消息、用量、身份、持久化保护、回合撤销/重做；不持有视图或存储 |
| `mods/agent/McpHttpTransport.lua` / `mods/agent/McpSseTransport.lua` | MCP Streamable HTTP 与旧版 HTTP+SSE 请求传输；协商和缓存仍在 MCPClient |
| `mods/agent/AsyncScope.lua` | 异步结果归属：同时核对工程、会话和回合 |
| `mods/agent/Contracts.lua` | UI/回合模块回调契约：检查必需项、类型和未知键；校验通过后才替换依赖 |
| `mods/agent/BubbleRenderer.lua` | 消息、待办计划、子代理进度、工具调用气泡的构建 |
| `mods/agent/Markdown.lua` | 气泡 Markdown 渲染（标题、列表、表格、任务列表、分隔线、行内代码等） |
| `mods/agent/ModelRegistry.lua` | 供应商/模型多配置注册表：增删改、当前模型指针、辅助模型按身份持久化、旧单模型配置迁移 |
| `mods/agent/PatchEngine.lua` | 多格式补丁应用：SEARCH/REPLACE 块、Unified Diff、整文件替换 |
| `mods/agent/ConversationStore.lua` | 会话持久化：稳定 ID、工程作用域、工程→会话映射、轻量索引 |
| `mods/agent/ConvList.lua` / `mods/agent/ConvUi.lua` | 会话列表行渲染与新建/切换/重命名/删除/搜索管理界面 |
| `mods/agent/SettingsUi.lua` | 供应商/模型/参数/AI 偏好设置对话框 |
| `mods/agent/SubagentRunner.lua` | `run_subtask` 隔离子代理执行：独立上下文、进度实时上报、取消传播、结果截断 |
| `mods/agent/TodoManager.lua` | `update_todos` 任务计划：校验、归一化、持久化到会话与提示词注入 |
| `mods/agent/ContextManager.lua` | token 粗略估算、上下文预算、工具调用链成组裁剪、自动和手动摘要压缩 |
| `mods/agent/ModelProtocol.lua` | 按模型选择协议、准备端点和认证头、回放作用域、连接检查与模型发现 |
| `mods/agent/OpenAIProtocol.lua` | Chat Completions / Responses 请求编码、端点和服务商适配、历史修复、结构化工具调用解析 |
| `mods/agent/AnthropicProtocol.lua` / `mods/agent/GeminiProtocol.lua` / `mods/agent/NativeProtocolSupport.lua` | Claude 和 Gemini 原生请求、工具声明和结果映射、已配对工具组与厂商续接历史 |
| `mods/agent/OpenAIClient.lua` | 单次模型请求生命周期、流式回调、自动重试、错误分类和取消 |
| `mods/agent/ToolExecutor.lua` | 工具名规范化、参数冻结、后台调度、项目作用域检查、并行安全判定、批准策略、MCP 路由和取消 |
| `mods/agent/TaskRegistry.lua` / `mods/agent/TaskRuntime.lua` | 任务身份、等待/执行状态、期限、父子关联、有界诊断及主线程定时器适配；详见 [TOOL_TASKS.md](./TOOL_TASKS.md) |
| `mods/agent/MCPProtocol.lua` | MCP 协议版本、JSON-RPC/SSE 解码、工具参数请求头等无状态协议辅助逻辑 |
| `mods/agent/MCPClient.lua` | MCP 配置、协议协商、会话兼容、工具发现/缓存/调用和异步刷新 |
| `mods/agent/ChangeSet.lua` | 文件变更前后快照、fingerprint 冲突检测、事务回滚、撤销和恢复 |
| `mods/agent/AgentStorage.lua` | 工程级 Agent 外部存储、工程哈希、锁和临时文件/备份原子写入 |
| `mods/agent/SkillManager.lua` | 本地 `SKILL.md` 扫描、优先级合并、关键词匹配和提示词注入 |
| `mods/utils/TextUtil.lua` | UTF-8 安全截断、token 数格式化等共享文本工具 |
| `mods/utils/LuaKV.lua` | 目录型 KV 存储引擎：每键一文件、键名白名单编码；设备上经 `LuaFileUtil.replaceText` 同目录 fsync 后原子替换，桌面测试退回 tmp + `.bak` 换名。会话记录的存储底座 |

### 装配与流式状态边界

- `ChatUI` 在操作函数全部定义后集中装配 `BubbleRenderer`、`SettingsUi`、`ConvUi` 和回合钩子，避免把尚未定义的局部函数作为 `nil` 注入。
- 上述 UI 模块和 `AgentTurn.configure` 校验必需回调、可选回调类型及拼写；失败会明确指出模块与字段，不替换上一次有效配置。
- `AgentTurn` 的流式状态只保存 `id`、`generation` 和 `text`。`activeStream()` 与可选的 `onStreamChanged(snapshot)` 返回副本；结束或作废流时发布 `nil`。不再支持旧的 `makeStreamRender` 钩子。
- `ChatUI` 独占流式气泡、容器及 TextView 引用，面板关闭时释放本地渲染缓存，重开时通过 `rerenderStream()` 恢复。无渲染钩子时回合仍可运行与保存历史；这不等于已经脱离 Activity/平台依赖。
- 停止任务保留当前 generation，允许取消回调保存部分输出；切换会话/工程则作废 generation，旧回调不能修改新会话。
- HTTP 与旧版 SSE 分别在 `McpHttpTransport` 和 `McpSseTransport`。两者共用 `MCPProtocol.newRequest`：显式 `false` 表示通知，不分配 ID。协议协商、会话缓存和工具路由仍由 `MCPClient` 负责。
- 消息数组、累计用量、当前会话身份和撤销/重做栈只由 `SessionState` 持有。`AgentTurn` 直接读写这份状态，不再经界面回调取消息。`ChatUI` 每次都读取当前数组，并负责视图与 `AgentChat` 落盘。
- 模型请求和工具回调除了 `generation`，还用 `AsyncScope` 核对请求开始时的工程和会话。停止不改变 generation，仍可保存部分结果；只切换会话或工程也会丢弃旧回调。历史存储格式、MCP 免确认策略和默认无限回合不变。

桌面回归：`tests/TestAgentUi.lua` 覆盖装配、新增 MCP 和会话中心；`TestAgentTurn.lua` 覆盖快照隔离、无渲染执行、重试、停止保存与旧回调失效；`TestMcpNotifications.lua` 覆盖两种传输的通知语义。宿主模拟不替代 Android 真机生命周期和布局验证。

### Kotlin 层

| 文件 | 职责 |
|------|------|
| `com/nekolaska/ai/AiHttpClient.kt` | 模型 HTTP/SSE 传输、单请求取消、响应读取和 Lua UI 回调 |
| `com/nekolaska/ai/OpenAIStream.kt` | Chat／Responses 流事件与完整 JSON 解码、工具调用组装及结束状态校验 |
| `com/nekolaska/ai/ResponsesStreamState.kt` | 关联 Responses 输出项、function call、参数增量和完整输出 |
| `com/nekolaska/ai/NativeModelStream.kt` / `com/nekolaska/ai/AnthropicStreamState.kt` / `com/nekolaska/ai/GeminiStreamState.kt` | 原生 SSE 及完整 JSON 响应，组装文字、思考块、参数和完整工具调用 |
| `com/nekolaska/ai/AgentFetch.kt` | `fetch_url` 的只读公网 HTTPS 传输和重定向校验 |
| `com/nekolaska/ai/MarkdownTagHandler.kt` | `HtmlCompat.fromHtml` 的表格与分隔线 TagHandler，供 Markdown.lua 使用 |
| `com/nekolaska/mcp/McpHttpClient.kt` | MCP Streamable HTTP、旧版 HTTP+SSE、请求取消和 URL 校验 |
| `com/androlua/LuaSandbox.kt` | 沙盒调用入口、跨进程结果等待、超时和输出限制 |
| `com/androlua/LuaSandboxService.kt` | 私有 `:lua_sandbox` 进程中的语法检查和代码执行服务 |
| `com/androlua/SandboxLibraries.kt` | 沙盒内的 JSON、编码、摘要、检查和断言 API |
| `com/androlua/SandboxHttp.kt` | 沙盒 `http.request` 的主机授权、公网 DNS、请求和响应限制 |

## 请求流程

1. 用户发送消息时，`ChatUI.sendMessage()` 先按文本匹配当前 Skill，并只持久化用户原始输入。
2. `AgentChat.buildContext()` 为本次请求临时加入当前文件、项目路径、选中代码、最多 5000 字符的编辑器内容、可见编译错误和工程顶层文件名。该副本不会写入会话历史。
3. `ContextManager` 加入当前系统提示词，并按模型上下文窗口构建请求历史。`assistant.tool_calls` 与紧随其后的 `tool` 结果作为不可拆分单元裁剪。
4. 历史超预算时，较早内容通过禁用工具的摘要请求压缩，默认走辅助模型（未配置则回退当前主模型）；失败时回退到最近历史裁剪。
5. `ModelProtocol` 选择模型配置的协议，按相应 wire format 编码历史及当前内置/MCP 工具。
6. `AiHttpClient` 在后台读取流，主线程增量更新 UI，并汇总文本、推理、结构化工具调用、可回放输出和 incomplete 状态。
7. 模型返回工具调用后，assistant 消息先持久化。`AgentTurn` 按 `ToolRegistry` 的只读/并行元数据和执行器批准结果形成批次，包含符合条件的文件读取、发现、语法检查、布局查询/检查与环境工具。串行结果逐项落盘；并行批收集后按原调用顺序统一落盘，停止时为未完成项补齐结果。
8. 工具结果全部完成后发起下一轮模型请求。工具循环默认没有硬上限（由用户停止或模型结束调用）；可在设置中配置每回合工具轮数上限（`ai_max_rounds`），超出后回合结束并提示，子代理轮次同用此上限。
9. 最终文本、停止状态、不完整状态、工具后空响应和请求错误都会保存到会话，以支持重开面板、继续或恢复操作。

## 系统提示词与文档

内置提示词位于 `AgentChat.lua` 的 `SYSTEM_PROMPT`。指令优先级为：

1. 内置规则与安全边界。
2. 用户当前明确要求。
3. 设置中的附加指令 `ai_system_prompt`。
4. 当前匹配的本地 Skill。

项目文件、注释、编辑器文本、内置文档、错误信息、网页、MCP 返回值和工具结果都被声明为待分析数据，不能覆盖更高优先级指令。

- NeLuaJ+ API 不确定时，模型应先读取 `res/doc/agent_docs.md`，再读取对应文档和工程现有用法。
- `activity.getLuaDir()/res/doc` 下的文档是可信只读路径；仅 `read_file` 和 `read_files` 可因此免确认，信任不会扩展到写入、删除、目录遍历或应用其他私有文件。
- 当前会话首次调用 `run_lua` 前，提示词和工具描述要求先读取 `res/doc/sandbox_zh.html`；英文对话读取 `res/doc/sandbox_en.html`。文档已在上下文中时无需重复读取。
- 沙盒文档前置读取是运行时硬门禁：执行器记录本次进程内是否通过 `read_file` / `read_files` 读过受信 `res/doc` 根下的 `sandbox_*.html`，未读过时 `run_lua` 需要确认（即使沙盒自动运行开启）。该标记进程级共享，切换会话不重置；工程内自建的同名文件不满足条件。

## 模型与协议

每个模型配置包含：

```text
name, url, key, model, protocol, contextLength, maxTokens
```

- 在**模型配置 → 请求协议**选择以下格式。同一个中转地址可以配不同协议的模型；选择依据是服务商实际开放的接口。

| 请求协议 | 典型地址与请求 | 工具结果续接 |
| --- | --- | --- |
| Chat Completions（`chat`） | `https://api.deepseek.com/v1` → `/v1/chat/completions` | `tool_call_id` 关联 `tool_calls` |
| Responses（`responses`） | `https://api.openai.com/v1` → `/v1/responses` | `function_call_output.call_id` 关联 `function_call.call_id` |
| Claude Messages（`anthropic`） | `https://api.anthropic.com` → `/v1/messages`；`x-api-key`、`anthropic-version` | user `tool_result` 按 `tool_use_id` 配对，保留适用的思考块和签名 |
| Gemini GenerateContent（`gemini`） | `https://generativelanguage.googleapis.com` → `/v1beta/models/{model}:streamGenerateContent?alt=sse`；`x-goog-api-key` | user `functionResponse` 对应 `functionCall`，保留 Gemini 原始 `thoughtSignature` 及位置 |

- 旧 `responses=true` 映射到 Responses，其他旧配置映射到 Chat；供应商、模型、上下文和最大输出设置继续保留。标题生成、摘要和轻量子代理按所选辅助模型协议发送。
- API 地址支持相应的基础路径或完整终端地址，并保留中转子路径及其他 query；Gemini 由客户端设置流式 `alt`，Key 随请求头发送。模型编辑页按选定协议获取模型列表；供应商批量导入沿用 OpenAI 兼容模型列表。
- New API 中转请填写它实际开放的入口和模型 ID。如使用 Chat／Responses，常见入口为 `https://relay.example/v1`；使用 Gemini 原生路由时，按中转支持的版本填写 `/v1beta` 或 `/v1`，也可为不同协议建独立供应商条目。
- 连接测试使用选定协议发送短文本并校验结果格式，HTTP 200 的登录页/错误页不会通过。流式工具往返另有离线回归；不同模型及中转渠道需实际支持结构化工具调用。
- 携带 Claude 或 Gemini 原生鉴权头的模型请求不自动跟随重定向。服务返回 HTTP 3xx 时，在供应商设置中填写最终 API 地址。
- Claude 和 Gemini 的原生鉴权请求不会自动跟随重定向。遇到 HTTP 3xx 时，填写服务商提供的最终地址。
- OpenAI 兼容协议通常使用 Bearer token。Azure OpenAI 和 Xiaomi MiMo（按量付费与 Token Plan）改用 `api-key` 请求头。MiMo 的 Chat Completions 请求使用 `max_completion_tokens`，并在后续轮次保留 `reasoning_content`。Token Plan 地址包括 `token-plan-cn`、`token-plan-sgp` 和 `token-plan-ams`。MiMo 没有公开的余额接口。
- 当前协议适配对名称以 `gpt-5`、`gpt-6`、`o1`、`o3`、`o4` 开头的模型省略 `temperature`（包括中转站）；xAI 的 Grok 4、Grok 3 Mini、Grok Code 也有相应处理。这是实现规则，不保证所有网关接受相同参数。
- Grok Responses 使用 `https://api.x.ai/v1/responses`。请求带 `include: ["reasoning.encrypted_content"]`，并把完整 output 回放给同一 origin。流式解析同时接收 `response.reasoning_text.delta` 和 `response.reasoning_summary_text.delta`。
- Chat 模式兼容 `tool_calls`、单个 `tool_call`、旧 `function_call`、部分中转服务的 completed message，以及 `reasoning` / `reasoning_content`。
- Responses 模式处理 `response.*` 事件、输出文本、reasoning、function call 参数增量、不完整响应和完整 output 序列。
- 原生 Responses output 只对已知严格端点保存，并且只回放给产生它的同一规范化 origin；切换协议或服务商时使用可移植的 function call 历史。
- Claude/Gemini 的原生续接块绑定协议、端点（含查询参数）、模型和供应商凭据；会话仅存作用域摘要，不存查询参数或凭据原文。切换时旧工具结果作为带标记的文本保留。流未完成、参数不完整、Gemini 3 缺少所需签名或用户停止时不执行这些工具；已收到的部分文本可保留。Gemini 工具声明使用通用 Schema 子集，超出该子集的 MCP 工具可能不会提供给模型。
- 结构化工具仍由内置 Agent 执行。服务商托管的网页搜索／URL 上下文能力与请求协议分开，当前不随协议自动启用。
- 适配层还包含 Kimi Chat reasoning 保留、DeepSeek 旧会话 reasoning 回退、GLM `tool_stream` 和 DashScope Qwen function output 配对规则。
- 如果模型只用普通文本声称要调用工具，却没有返回结构化 tool call，本轮会报错停止，避免把未执行操作当作已完成。

四协议多轮工具回归借鉴了 [newapi-special-test 的往返场景](https://github.com/CookSleep/newapi-special-test/blob/2a96138b5aa459f5660278023aab8ceab0a3bef9/assets/js/script.js)，请求与流式解析按厂商协议独立实现。桌面夹具不覆盖实际网关的路由、模型限制或 Android 真机行为。

## 配置与持久化键

配置通过 `this.getSharedData` / `setSharedData` 存放在应用默认 SharedPreferences。Agent 层没有额外加密 API Key。

| 键 | 默认 | 当前用途 |
|----|------|----------|
| `ai_providers` | `""` | 供应商 JSON 列表。每项含 `id`、`name`、`url`、`key`。旧模型上的地址和 Key 会按二者相同合并迁移到这里 |
| `ai_models` | `""` | 模型 JSON 列表。每项含 `name`、`providerId`、`model`、`protocol`、兼容字段 `responses`、`contextLength`、`maxTokens`；为空时尝试迁移旧单模型配置 |
| `ai_model_index` | `"0"` | 当前模型索引；有模型时会归一化到有效的 1 起索引 |
| `ai_api_key` | `""` | 旧版单模型凭据迁移源；正常请求从当前模型所属供应商读取 Key |
| `ai_api_url` | `https://api.deepseek.com/v1` | 旧版单模型地址迁移源；正常请求从当前模型所属供应商读取地址 |
| `ai_model` | `deepseek-v4-flash` | 旧版单模型 ID 迁移源；正常请求直接读取当前 `ai_models` 项 |
| `ai_context_length` | `1024576` | 旧配置迁移和缺省回退；当前值保存在模型对象中 |
| `ai_max_tokens` | `65536` | 旧配置迁移和缺省回退；当前值保存在模型对象中 |
| `ai_temperature` | `0.7` | 全局采样温度，限制为 0–2 |
| `ai_retry_count` | `2` | 自动重试次数，限制为 0–5 |
| `ai_system_prompt` | `""` | 追加到内置提示词后的用户附加指令，不会替换内置规则 |
| `ai_auto_approve` | `"0"` | 文件操作自动批准，默认关闭 |
| `ai_auto_run_sandbox` | `"1"` | 自动运行受限 Lua 沙盒，默认开启 |
| `ai_auto_approve_network` | `"1"` | 网络工具自动批准，默认开启 |
| `ai_allow_selfsigned` | `"0"` | 仅模型 API 流量允许自签名证书并关闭主机名校验 |
| `ai_mcp_servers` | 首次写入预设 | MCP 服务器 JSON；默认预设 `context7` 和 `deepwiki` |
| `ai_aux_provider_id` / `ai_aux_model_id` / `ai_aux_protocol` | `""` | 辅助模型（标题生成、上下文压缩、轻量子代理）按供应商、模型和协议定位；旧选择首次读取时补齐协议，重排不改变选择 |
| `ai_max_rounds` | `"0"` | 每回合工具轮数上限；`0` = 不限制（默认）。仅计数自动工具续环，用户发送新消息即重置；超出后回合结束并提示，子代理轮次同用此上限 |
| `ai_conversations` | SharedData 旧键（迁移源，完整提交后清除） | 迁移日志固定 ID，所有记录与索引成功提交后才清旧源；失败保留旧源并允许重试。记录存于 `<agents 根>/kv/conversations/`；`_index.json` 保存元数据，每条记录含 `usage`、`todos`、`seq` |
| `ai_current_conv_by_project` | `{}` | 工程 → 会话 ID 映射；会话列表与恢复按工程读取 |
| `ai_current_conv_id` | `""` | 最近选择的会话 ID |
| `ai_current_conv` | `"0"` | 旧版会话索引导入源，读取时迁移 |
| `ai_changesets` | `""` | 旧版变更历史迁移源，迁移后清空 |

模型上下文窗口最小为 1000；最大输出配置范围为 256–1048576，并且不超过上下文窗口减 500。配置上限不等于模型或供应商的实际可用输出上限。

`ai_allow_selfsigned` 只影响模型 API 的 `AiHttpClient`。它不会放宽 `fetch_url`、沙盒 HTTPS 或 MCP 的校验。

## 内置工具

下表列出内置工具的规范名称；以 `ToolRegistry.lua` 中的 schema 声明为准，`ToolSchemas.lua` 保留兼容导出，MCP 动态工具不计入。`tests/check_documentation_inventory.ps1` 比较该表与静态 schema 声明，不执行应用源码，也不验证工具行为。

<!-- builtin-tools:start -->
| 类别 | 工具 |
|------|------|
| 读取与发现 | `read_file`、`read_files`、`list_dir`、`search_in_files` |
| 文件变更 | `create_file`、`create_folder`、`delete_file`、`delete_folder`、`apply_patch`、`replace_in_file`、`append_file`、`rename_file` |
| 语法、执行与网络 | `check_lua_syntax`、`run_lua`、`fetch_url` |
| 工程与任务 | `run_project`、`build_project`、`run_subtask`、`update_todos` |
| 环境 | `get_env_info` |
| 布局查询与静态检查 | `layout_describe`、`layout_check` |
<!-- builtin-tools:end -->

`layout_check` 是有限静态分析，不执行布局源码、不创建 View，不能替代布局预览或设备验收；具体边界见 [LuaLayout.md](./LuaLayout.md)。

`ToolExecutor.normalizeToolName()` 兼容 `read`、`mkdir`、`edit_file`、`run`、`fetch` 等常见别名，并可根据参数推断缺失的工具名。模型仍应使用 schema 中的规范名称。

主要限制：

- `read_file` 按行号返回，支持 `offset` / `max`；单文件超过 4 MiB 时拒绝完整读取。
- `read_files` 一次最多 20 个路径，默认每个文件最多 4000 字符，总返回约 60000 字符。
- `list_dir` 的递归实现限制深度和总条目，自动跳过 `.git`、`build`、`node_modules` 等目录。
- `search_in_files` 使用普通子串而非正则，并限制递归深度、扫描文件数和单文件大小。
- `apply_patch` 支持 SEARCH/REPLACE 块和 Unified Diff。SEARCH/REPLACE 依次尝试精确匹配、去首尾空行和忽略逐行空白差异的匹配。
- `create_file` 会覆盖已有文件；修改已有文件时系统提示词要求优先使用 `apply_patch`。
- `delete_file` / `delete_folder` 禁止删除当前工程根目录或其上级目录。

## 批准策略

`ChatUI` 先检查 `shouldAutoApprove()`，再检查 `requiresConfirmation()` 和破坏性工具分类。

| 操作 | 默认行为 |
|------|----------|
| 当前工程内的读取、列目录、搜索和 `layout_check` | 自动批准 |
| 通过 `read_file` / `read_files` 读取内置 `res/doc` 文档 | 自动批准 |
| `get_env_info`、`check_lua_syntax`、`layout_describe` | 自动批准 |
| 工程外读取、列目录或搜索 | 请求确认 |
| 文件创建、修改、删除、移动 | 请求确认；开启 `ai_auto_approve` 后工程内变更可免确认，但**已存在目标的 `create_file`（覆盖写）仍要求确认** |
| 不带 `network_hosts` 的 `run_lua` | 由 `ai_auto_run_sandbox` 控制，且需已读过沙盒前置文档；默认自动运行 |
| 带有效 `network_hosts` 的 `run_lua` | 需同时开启 `ai_auto_run_sandbox` 和 `ai_auto_approve_network` 才自动运行 |
| `fetch_url` | 由 `ai_auto_approve_network` 控制；默认自动批准 |
| MCP 工具 | **一律自动执行，不经确认**（用户配置：不需要任何确认） |

开启 `ai_auto_approve` 后，执行器判定为当前工程内的文件变更可以免确认；`rename_file` 要求源路径和目标路径都通过工程检查。当前实现对不存在的相对目标无法通过 `getPathType` 判定，因此新建相对路径即使开启文件自动批准也可能继续显示确认框。

关闭 `ai_auto_run_sandbox` 后，所有 `run_lua` 调用都会逐次确认。关闭 `ai_auto_approve_network` 后，`fetch_url` 和带联网主机的沙盒代码都会逐次确认。MCP 调用不经确认直接执行（用户配置）。这些设置都不放宽沙盒自身的隔离和网络校验；网络设置也不影响模型 API 请求、用户主动连接测试或 MCP 工具列表刷新。

拒绝确认会生成普通 `tool` 结果并持久化，后续同批工具仍可继续执行。系统提示词禁止模型通过别名、拆分调用或重复请求绕过拒绝。

## 路径与项目隔离

- 相对路径以 `Bean.Path.this_dir` 为基准；绝对路径也被工具 schema 接受。
- 工具进入后台任务前会冻结已解析路径并记录当前工程 scope，避免执行期间相对路径随工程切换而漂移。
- scope 已变化时，尚未执行的文件工具会返回“项目已切换，文件操作未执行”。变更事务执行中发生工程切换时，`ChangeSet` 会尽量回滚。
- 工程边界使用规范化/Canonical path 比较，避免简单字符串前缀造成越界误判。
- 经用户确认的绝对路径操作并不统一限制在工程内；删除工程根目录或其上级目录是额外的强制保护。
- `PathManager.updateDir()` 会刷新 ChatUI、取消旧请求，并重新配置 AgentStorage、Skill 和 ChangeSet 的工程作用域。

## 文件变更与撤销

以下工具由 `ChangeSet` 跟踪：

```text
create_file, create_folder, delete_file, delete_folder,
apply_patch, replace_in_file, append_file, rename_file
```

- 工具执行前后保存文件或目录快照；单个事务最多约 1.5 MiB、2000 个文件。
- 当前工程的 undo 和 redo 各最多保留 10 个事务，持久化 JSON 上限为 4 MiB；超限时删除较早记录。
- 撤销或恢复前重新计算 fingerprint。文件被编辑器、用户或其他进程修改后会拒绝覆盖。
- 多路径恢复失败时会尝试回滚已恢复部分，避免留下半完成事务。
- 变更历史位于 `/sdcard/LuaJ/agents/projects/<24-hex-project-hash>/changesets.json`，使用锁、临时文件和备份文件提交。
- 旧数字工程哈希目录和 `ai_changesets` 会在读取时迁移。
- 聊天回合 undo/redo 与文件 undo/redo 相互独立。聊天 undo/redo 栈只存在于当前内存会话，但调整后的消息历史会持久化。

## Lua 沙盒

`check_lua_syntax` 和 `run_lua` 通过私有 `:lua_sandbox` 进程执行，沙盒自身有执行时限。工具层取消只针对所属 handle，不以全局沙盒取消误伤其他任务；取消等待不等于底层已经退出。

沙盒提供基础 Lua、`coroutine`、`string`、`table`、`math`、`utf8`、`bit32`，以及：

```text
json, codec, hash.sha256, inspect, assert_equal, http.request
```

沙盒不提供 `io`、`os`、`package`、`debug`、`require`、`luajava`、`import`、`dofile`、`loadfile` 或 Android/工程文件访问。

主要限制：

- 源码最大 128 KiB，输出最大 64 KiB，错误文本最大 16 KiB。
- 执行超时限制为 1–8 秒。
- 联网前必须在 `run_lua.network_hosts` 中声明精确主机；最多 8 个主机、每次运行最多 4 个请求。
- 沙盒 HTTP 只允许公网 DNS 解析后的 HTTPS 443，禁止 IP 字面量、localhost、私网、代理、重定向和 URL 凭据。
- 支持 GET、HEAD、POST、PUT、PATCH、DELETE；请求体最大 256 KiB，响应体最大 512 KiB，单次 HTTP 超时 1–6 秒。
- `run_lua` 是否跳过确认由 `ai_auto_run_sandbox` 控制；带 `network_hosts` 时还必须开启 `ai_auto_approve_network`，但主机和请求校验始终执行。

完整 API 以 `res/doc/sandbox_zh.html` 和 `res/doc/sandbox_en.html` 为准。

## 公开网页读取

`fetch_url` 使用独立于 Lua 沙盒和模型 API 的 `AgentFetch`：

- 只支持 GET / HEAD 和公开 HTTPS 443。
- 不接受自定义请求头、Cookie、认证参数或请求体，不使用系统代理。
- 禁止 IP、localhost、私网和非公网 DNS 结果。
- 最多跟随 3 次重定向，每个目标都重新执行 URL 和 DNS 校验。
- 只返回 text、JSON、XML 和 JavaScript 类型正文。
- 总超时限制为 1–15 秒；正文限制为 256–50000 字符，默认 12000。
- URL 中已有的查询参数会原样发送。

## MCP 客户端：内置助手调用外部工具

本节描述内置助手作为 MCP 客户端。让其他助手连接 NeLuaJ+ 工程的本地服务见
[MCP_SERVER.md](./MCP_SERVER.md)，两者支持的协议和能力不同。
客户端当前只集成 MCP tools，不集成 resources、prompts、roots、sampling，也不支持 stdio 或启动本地命令。

- 第一次没有配置时写入 `context7` 和 `deepwiki` 两个公开预设。
- 首选无状态 Streamable HTTP 协议 `2026-07-28`，先直接探测 `tools/list`。
- 旧服务器回退到 `initialize` + `notifications/initialized`，兼容 `2025-11-25`、`2025-06-18`、`2025-03-26` 和旧 HTTP+SSE。
- `tools/list` 最多读取 20 页，支持服务端 `ttlMs`；默认缓存 300 秒。
- 工具刷新是异步的；首次刷新完成前发出的模型请求可能暂时不包含 MCP 工具，后续请求会使用已发布的缓存。
- 模型可见工具名使用 `mcp__<namespace>__<tool>__<hash>`，内部 route map 再映射回服务器和原始工具名，避免名称冲突。
- 每个 MCP 工具沿用服务器提供的 `inputSchema`。现代协议可根据 schema 中合法的 `x-mcp-header` 注解，把静态标量参数镜像为 `Mcp-Param-*` 请求头。
- MCP 返回的 text 和 `structuredContent` 会传给模型；图片内容当前转换为 `[图片内容]` 占位文本。
- 会话过期、旧 SSE 断开或现代参数头不匹配时会刷新/重新初始化并重试一次。
- HTTPS 服务器不受 `fetch_url` 的公网 DNS 限制；明文 HTTP 只允许 localhost，URL 不允许内嵌用户名或密码。
- MCP 工具调用不经确认直接执行（用户配置：不需要任何确认）；工具发现刷新不受确认策略影响。
- 每次异步工具调用持有独立资源组，覆盖初始化、请求与重试。取消只唤醒所属 SSE 等待者；共享连接仍可供其他调用使用。配置变更或显式全局清理才取消全部连接。

任务句柄、超时、停止后的文件事实及诊断 API 统一见 [TOOL_TASKS.md](./TOOL_TASKS.md)；目录刷新与诊断的后续工作见 [Agent 接续](./AGENT_REFACTORING_MASTER.md#下一轮接续)。

## 本地 Skill

Skill 只读取直接子目录中的 `SKILL.md`，不执行文件内容，也不自动下载远程 Skill。单文件超过 128 KiB 时忽略。

扫描顺序和同名覆盖优先级：

```text
/sdcard/LuaJ/agents/skills/<name>/SKILL.md       优先级 1
<project>/skills/<name>/SKILL.md                 优先级 2
<project>/.agents/skills/<name>/SKILL.md         优先级 3
```

frontmatter 支持 `name`、`description`、`triggers`、`keywords`。匹配使用不区分大小写的字面量计分：名称 +3、每个 trigger/keyword +2、description +1，同分时使用来源优先级。

每次发送用户消息都会重新选择 Skill；没有匹配时清除当前 Skill。会话中的 `skills` 字段记录使用过的名称；重开会话时按名称重新查找正文，找不到的技能不恢复（不是持久化正文快照）。

## 上下文管理

- 请求历史预算为 `max(2000, contextLength - maxTokens - 200)`。
- token 估算是启发式值，不是服务商 tokenizer 的精确结果。
- 自动压缩在原历史超过预算时触发，为摘要最多预留 1200 token；未携带新用户消息的发送会把压缩结果持久化回会话，避免后续每轮重复摘要（代价是更早的工具原文被摘要替换）；携带编辑器上下文的重发基于请求副本压缩，副本不落盘。
- 手动“压缩上下文”会把摘要和较新的消息写回当前会话。
- 摘要请求禁用工具，并把对话内容声明为待总结数据，防止旧消息中的指令被执行。
- 自动压缩失败、摘要截断/为空或无法分离历史时，回退到按消息组保留最近内容，原历史不会被残缺摘要替换。
- 压缩阈值目前只估算系统提示词和消息，不包含可能很大的 MCP/工具 schema；请求准备完成后的 UI 用量估算才纳入工具定义。预算对齐与可恢复检查点属于[下一轮工作](./AGENT_REFACTORING_MASTER.md#下一轮接续)。

## 会话与生命周期

- 会话按记录存于 `<agents 根>/kv/conversations/`（LuaKV：每会话一个记录文件。设备上由 `LuaFileUtil.replaceText` 在同目录 fsync 后原子替换；桌面测试退回 tmp + `.bak` 换名）。`_index.json` 保存元数据索引，每条包含 `projectPath`；会话列表和当前选择按工程过滤。
- `loadIndex(force)` 正常读取磁盘索引，不加载消息正文；返回 `rows, error`，调用方必须区分失败与空列表。首次旧数据迁移不属于零正文读取路径。SharedData 旧源只在记录与索引完整提交后清除，部分失败保留日志与源数据；损坏索引不作为可覆盖的空数据集。
- 工程改名通过 `ProjectPersistence` 关联会话与 Agent 根存储，原数据/日志保留；旧 ChangeSet 绝对路径不自动改写。占用门禁、显式恢复与限制见 [HOME.md](./HOME.md)。
- 会话保存用户/assistant/tool 消息、结构化工具调用和结果、reasoning、原生续接所需的 `response_output`/`response_origin`、continuation state 和请求错误。
- 新会话默认以首条用户消息去换行后的前 30 个字符命名；首轮问答完成后由辅助模型异步生成简短标题（不超过 16 字、与对话同语言）替换默认名，生成失败时保留默认名。
- 重开会话时按记录的 `skills` 名单恢复激活技能（`SkillManager.findByName` 重查正文；同名技能内容已变更则为新内容，找不到则不恢复）。后续发送仍按消息重新匹配。
- 关闭 BottomSheet 不取消任务。流式状态和工具链保存在 Activity/进程内存中，没有通用的跨重启任务续跑队列；文件事务另有进程级调度与持久化恢复，见 [FILE_MUTATIONS.md](./FILE_MUTATIONS.md)。
- 停止按钮会请求取消模型 HTTP、当前工具句柄及待确认对话框。MCP 使用调用级资源组取消；文件事务协作取消、已开始发布继续收尾；其他同步平台工具是 best-effort，不能将取消等待视作未执行。未完成的 function call 补齐停止占位；当前 scope 内迟到文件事实原位更新，不恢复模型续跑。
- 切换工程、切换/新建/清空会话会使旧 generation 失效并取消旧任务，过期回调不能修改新上下文。
- 被停止的部分文本、不完整输出和工具后空响应会标记 continuation state，UI 可继续请求。
- 请求错误记录在对应用户消息上。401/403 类错误提供打开设置，context/token 类错误提供压缩后重试，其他错误可直接重试或编辑原请求。

## 子代理与任务计划

### `run_subtask`

- 在隔离子代理上下文中执行委派任务：独立的系统提示词（基础提示词 + 子代理模式）、独立工具循环与上下文预算，不共享主会话消息历史。
- 子代理不提供委托类工具（不能再嵌套 `run_subtask`），避免递归失控。
- 执行期间以进度卡实时上报阶段（开始 / 轮次 / 工具 / 完成）；主会话的停止操作会传播取消子代理。
- 未指定模型时默认使用主模型；可在设置中指定辅助模型供轻量子代理使用。
- 工具历史使用可移植格式（不依赖 Responses 原生 output），结果有长度上限。
- 当前一次只运行一个子代理，工具线程通过 CountDownLatch 等待、主线程推进步骤；不是多子代理并发调度器。超时/取消停止子代理续跑；迟到文件事实经 parentId/scope 更新原父工具消息的 child_file_results，不覆盖父任务失败状态，不写入新会话。

### `update_todos`

- 维护会话级任务计划：条目校验（content 必填、status 归一化为 pending/in_progress/completed）、最多 50 条、单条 content 按 UTF-8 安全截断。
- 计划持久化到当前会话记录；渲染为进度卡（已完成 n/m），并以紧凑清单注入系统提示词，驱动模型按计划推进。

## 模型请求重试与错误规则

以下自动重试针对模型请求，不表示任意文件工具或远端 MCP 写入可以安全重做；工具超时的处理见 [TOOL_TASKS.md](./TOOL_TASKS.md)。

- 默认自动重试 2 次，配置范围 0–5。
- HTTP 429、HTTP 5xx 和网络/流异常可重试；普通 HTTP 4xx 和用户取消不重试。
- 退避为 `min(1200, attempt * 300) ms`。
- 重试前清空已经流出的 UI 文本，避免失败响应片段重复拼接。
- 每次流式请求只允许一个终结回调。
- Responses 工具调用在参数完成前被截断、模型空响应、工具结果后空响应和未结构化工具意图都有独立处理路径。

## UI 与国际化

- 命令菜单支持手动压缩、聊天回合撤销/恢复、文件变更撤销/恢复、会话切换、Agent 帮助和设置。
- Markdown 使用轻量块/行内解析，不是完整 CommonMark。表格由原生组件展示，支持行内格式、链接及分批展开，异常以完整原文降级；表格内部未虚拟化。文本通过 HTML/Spanned 渲染，代码块用独立卡片，可复制或手动插入编辑器。
- “插入编辑器”不是模型工具，只是代码块卡片上的用户操作。
- AI 界面文案位于 `res/string/zh.lua` 和 `res/string/en.lua` 的 `ai_*` 键，修改用户可见文本时应同步双语。

## 已知实现边界

- 沙盒文档前置读取由系统提示词、`run_lua` 描述与执行器共同强制：进程内未通过 `read_file`/`read_files` 读过受信 `res/doc` 根下的 `sandbox_*.html` 前，`run_lua` 需要确认；该标记进程级共享，切换会话不重置。
- 文件自动批准对不存在的相对目标仍可能要求确认，因为当前工程内判定会检查目标类型。
- Skill 使用记录持久化在会话里；重开会话时按名单恢复激活技能（找不到同名技能则不恢复），后续发送仍按消息重新匹配。
- 普通工具 `xTask` 绑定当前 Activity 生命周期；文件事务使用进程级队列并有持久化事务恢复。统一任务诊断与模型流式状态仍在内存中，没有跨重启的通用工具续跑队列。
- 自动压缩决策不包含工具 schema token，大量 MCP schema 可能让实际请求比压缩阶段估算更大。
- 内置 MCP 客户端目前只有工具能力，没有资源、提示词或 stdio 支持；对外 MCP 服务另提供内置文档资源。

## 验证

相关单元测试：

- `app/src/test/java/com/androlua/AgentToolExecutorVerificationTest.kt`
- `app/src/test/java/com/androlua/LuaSandboxTest.kt`
- `app/src/test/java/com/nekolaska/ai/AgentFetchTest.kt`
- `app/src/test/java/com/nekolaska/ai/ResponsesStreamStateTest.kt`

修改核心逻辑、资源或策略后，按 [BUILDING.md](./BUILDING.md) 执行 Lua/JVM 测试与构建，并运行文档清单校验；需要强制重跑时再使用 Gradle 的 rerun 选项，不把过期测试输出当作本次执行结果。

套件职责以 [tests/README.md](../tests/README.md) 为单一清单。重点包括工具注册/批准、回合归属/取消、模型协议、迁移失败注入、轻量索引、Markdown 解析/原生表格，以及 UI 接线替身测试。

这些验证分别检查 JVM 行为、资源合并和文件清单；都不证明真实模型/MCP 网络互通、Android 布局或生命周期正确。Gradle 命令应串行运行，避免多个会话同时写同一构建目录。

`AgentToolExecutorVerificationTest` 还会加载关键 Lua 文件、检查文档读取批准边界、网络自动批准策略、沙盒文档前置提示和内置文档目录完整性。
