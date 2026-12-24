# NeLuaJ+ 对外 MCP 服务

本文描述外部助手访问手机工程和随应用分发的文档的本地服务。内置助手连接外部 MCP 的客户端能力见
[AIAgent.md](./AIAgent.md#mcp-客户端内置助手调用外部工具)；聊天任务状态与诊断见 [TOOL_TASKS.md](./TOOL_TASKS.md)。

## 快速开始

1. 从编辑器打开 **项目 → 外部助手访问本工程**，面板预选当前工程目录。首页设置也有同名入口。这是入站服务；Agent 设置中的「Agent 使用外部工具」管理出站授权。
2. 核对「授权工程」里的完整目录。如果没有预选工程，或要选另一个工程，可按应用名、目录名或包名搜索并选择。
3. 选择权限：**只读**允许查看工程文件和内置文档；**读写**还允许修改、删除工程文件和撤销操作，执行时不会逐次询问。
4. 选择是否使用令牌验证，然后点击 **开启 MCP 服务**。

「本机监听中」表示服务可接收连接，不表示已有外部客户端连入。刷新「最近 5 次工具操作」，可按工具名、时间、回包编号、HTTP 状态和可用错误码核对本次调用。手机切换工程不会改变已经授权的工程；更换工程或权限、切换令牌验证，需先停止服务。

### 从编辑器打开连接面板

预选只用于准备设置。开启前可更换工程，默认只读并开启令牌验证。已开启时面板显示实际服务工程、权限和验证方式；即使从另一工程打开，原服务也会保留。点击「停止 MCP 服务」后，面板重新核对打开时的工程并预选；目录不可用时可手动选择。关闭面板不停止服务。

多窗口同时打开面板时，停止、复制连接信息及换令牌只作用于操作时显示的那次服务。其他窗口若已重启服务，旧操作不会停止新服务或复制新令牌。

读操作查看磁盘。修改当前文件仍先走编辑器保存保护，再核对文件版本并同步结果。打开面板和处理写入结果都保留编辑器当前标签。

### 手机上的 AI 助手

在支持 MCP 的助手中添加服务器，类型选择 **Streamable HTTP**，地址填写 `http://127.0.0.1:8765/mcp`。不需要 USB 或 ADB。这里的 `127.0.0.1` 指这台手机，不能直接用于其他手机或局域网连接，也不是用浏览器打开的网页。只支持 stdio 或旧版 HTTP+SSE 的客户端不能直接连接。

### 令牌怎么填

令牌相当于这个连接的密码，默认需要验证。

- **开启验证**：点击「复制令牌」。在助手的请求头设置中，名称填 `Authorization`，值填 `Bearer `（末尾有一个空格）再粘贴令牌。如果助手有专门的 Bearer token 输入框，只粘贴令牌即可。
- **关闭验证**：不填令牌，不添加 `Authorization` 请求头。复制的 OpenCode 配置也会省略这一项。

关闭验证后，手机其他应用也能按所选权限访问这个工程。服务仍只监听本机地址，并限制工程范围。免令牌时，「复制令牌」和「更换令牌」按钮不可用。

### 电脑上的 AI 助手

在电脑上通过 ADB 连接手机。可以用 USB 并授权 USB 调试，也可以在 Android 11 及以上使用无线调试。无线方式要求手机和电脑在同一 Wi-Fi：用手机显示的配对端口执行 `adb pair IP:配对端口`，输入配对码；如未自动连上，再使用无线调试主界面的连接端口执行 `adb connect IP:连接端口`。两种端口通常不同。

只有一台已连接设备时，在电脑运行：

```sh
adb forward tcp:8765 tcp:8765
```

多台设备时，先用 `adb devices` 查看设备编号，将下方 `SERIAL` 替换为目标手机的编号：

```sh
adb -s SERIAL forward tcp:8765 tcp:8765
```

使用同号端口：服务校验 Host，转发成其他电脑端口会被拒绝。配置连接后可通过 `adb -s SERIAL forward --remove tcp:8765` 取消转发。使用 Android SDK 的新版 platform-tools，避免 PATH 中旧 adb 反复重启服务。

转发完成后，电脑上的助手也使用 `http://127.0.0.1:8765/mcp`。开启服务后，面板的主操作是「复制 OpenCode V2 配置」，令牌填写方式与手机相同。「连接说明」可以随时打开。

### OpenCode V2 配置

点击「复制 OpenCode V2 配置」，将内容合并到 `opencode.json`，保留原有设置。开启验证时，在运行 OpenCode 的环境中将 `NELUAJ_MCP_TOKEN` 设为复制的令牌；配置文件中的 `{env:NELUAJ_MCP_TOKEN}` 是环境变量引用，不是令牌本身。开启验证的配置如下：

```json
{
  "$schema": "https://opencode.ai/config.json",
  "mcp": {
    "servers": {
      "neluaj": {
        "type": "remote",
        "url": "http://127.0.0.1:8765/mcp",
        "protocol": "legacy",
        "oauth": false,
        "headers": {
          "Authorization": "Bearer {env:NELUAJ_MCP_TOKEN}"
        }
      }
    }
  }
}
```

关闭验证时，删去示例中的整个 `headers` 字段即可，无需设置环境变量。应用会按当前验证模式生成正确配置。

### 断开与重新连接

- 关闭设置窗口不会停止服务；点击「停止 MCP 服务」才会关闭监听。
- 停止后重新开启、更新或重启应用后，令牌会重新生成。开启验证时需重新复制令牌并更新助手设置。
- 「更换令牌」会立即使旧令牌失效并断开现有连接。
- 授权目录被移走或替换时，原连接失去工程授权。面板保留「停止 MCP 服务」供重新选择；更换令牌不会授权新目录。
- 系统在后台关闭 NeLuaJ+ 后，需要重新打开应用并开启服务；目前不保证长期后台在线。
- 连接失败时先确认服务已开启、地址及端口正确、客户端支持 Streamable HTTP；提示 401 时检查令牌。电脑连接还需确认 `adb devices` 显示手机在线，并已设置端口转发。

### 协议兼容性

这是本机配对服务，不是 OAuth 服务。使用 `2025-11-25` 的 initialize 握手和 JSON 响应；不支持 2026-07-28、stdio 或旧版 HTTP+SSE。GET/SSE 返回 405。浏览器 Origin 默认全部拒绝，原生客户端无 Origin 可以连接。

工具成功或失败均以 `application/json`、UTF-8 和明确的字节长度返回；失败保留 `isError` 和错误信息。

初始化响应带 `Mcp-Session-Id`。客户端回传该头后，取消通知仅匹配同一会话的 JSON-RPC ID；监听重启后旧会话返回 404，客户端需要重新初始化。不回传会话头的旧客户端仍可正常调用工具和读取资源，其取消通知不会影响其他 HTTP 请求。文件事务的 `requestId` 与协议会话 ID 各自独立。

### 工具失败后助手仍在等待

先核对面板中**本次新增**的记录。工具回包的 `X-NeLuaJ-Trace-Id` 前八位对应面板里的 `#` 编号。面板显示服务端准备的 HTTP 状态；服务端计时器触发时会标记「到达连接时限」。客户端是否收完包仍需查客户端记录。重开监听仍可能显示旧记录。鉴权、握手或 JSON-RPC 信封在工具执行前被拒绝时，通常不会新增记录。

- 客户端收到完整的 HTTP `200` JSON 且响应 ID 对应原请求时，`result.isError: true` 表示该工具已返回失败。原因通常在 `structuredContent.error.code`，静态检查则看 `structuredContent.diagnostics`。工具返回后，助手也可能在等待后续模型回答；内置助手可按[工具与回合状态](./TOOL_TASKS.md#内置-agent-的工具与回合状态)区分。
- 客户端只收到 EOF、响应不完整或超时，可对照服务端的 30 秒连接期限。期限从接受连接起算，到期关闭连接；正在执行的后端仍可生成工具结果并记入面板。写入结果未确认时，先用原写入的 `requestId` 查询；需要重试时沿用原 `requestId` 与参数。

排查时记录客户端名称、APK 构建时间、工具名与失败时间；能看到响应时，再记下 HTTP 状态、结果是否完整和稳定错误码。没有错误码时，工具名和时间也能用于对照。无需附令牌、句柄或工程内容。

## 工具

工程操作先调用 `project_info` 取得不透明 `projectHandle`，后续工程调用必须携带它。路径为工程内相对路径；禁止绝对路径、父级穿越和符号链接。停止或轮换令牌使旧 handle 失效。

- 只读：`server_info`、`project_info`、`search_docs`、`read_doc`、`list_files`、`read_file`、`read_files`、`search_files`、`check_lua_syntax`、`layout_check`、`get_transaction`、`get_history`。
- 读写授权另提供：`create_file`、`append_file`、`replace_in_file`、`apply_patch`、`create_directory`、`rename_path`、`delete_path`、`undo_file_change`、`redo_file_change`。
- 文档资源：`neluaj://docs/agent` 和 `neluaj://docs/layout`。

### 查找和读取内置文档

助手可直接调用 `search_docs`、`read_doc`，无需先取得 `projectHandle`。两者都要求服务已开启、工程授权仍有效，并遵守服务的令牌验证设置。宿主仍可通过上述两个 `resources/read` URI 读取完整 Markdown。

- `search_docs({query?, language?, offset?, limit?})`：按字面量匹配文档 ID、标题、目录说明、章节标题和正文，不区分大小写。空格分隔的关键词须都出现在文档元数据、同一章节及其上级标题的范围内；省略 `query` 可浏览目录。`limit` 默认 8、最多 20；用相同查询和 `nextOffset` 翻页，`truncated` 表示还有结果。每份文档返回一个命中，含 `docId`、`title`、`section`（含上级章节标题）、`source` 和短 `snippet`。
- `read_doc({docId, language?, section?, offset?, maxChars?})`：将命中的 `docId`、`language` 和 `section.id` 分别传入 `docId`、`language` 和 `section`。省略 `section` 时读第一节并返回至多 40 个章节标题；`sectionsTruncated` 标记目录是否省略。单次正文默认最多 4000 个 UTF-16 码元，上限 12000。`truncated: true` 时用同一章节及 `nextOffset` 续读；读完后可用 `nextSection` 阅读后续章节。
- `language` 可选 `zh` 或 `en`。包含汉字的搜索默认偏好中文，其余搜索和直接读取默认偏好英文；若只有其他语言的可用版本或只有其他版本命中，返回实际语言。`docId` 对同一主题的中英文版本相同，章节编号属于对应语言的当前随包版本。
- HTML 正文和导航链接中，指向目录内文章的引用在每页 `relatedDocs` 中列出，最多 16 项，含 `docId`、`asset` 和可用的 `language`。用 `docId` 和可用语言继续 `read_doc`。Markdown 链接保留在正文原格式中。
- 正文取自 APK 的 `res/doc/agent_docs.md` 所列 Markdown 和 HTML。`source` 提供随包文件引用、原始 MIME 和 UTF-8 字符编码，`mimeType` 指正文表示：Markdown 保留原文格式，HTML 提取为 `text/plain` 的章节、表格及代码示例。工具不打开任意 asset 路径、不联网、不执行文档脚本或示例。工程 `read_file` 继续只读授权工程内的文件。

例如查 `xTask` 的取消用法，先用 `search_docs({"query":"xTask 取消","language":"zh"})` 找到相应章节，再把命中的文档 ID、实际语言和章节号传给 `read_doc`。

判断工程入口、布局与模块放置，或区分 IDE、沙盒与 APK 的行为时，先查 `project_development`（[工程开发约定](../../legacy/app/src/main/assets/res/doc/project_development.md)），再核对实际项目结构。

### 查找和读取代码

- `search_files` 保留 `paths`、`nextOffset`、`visited` 和 `truncated`，按相对路径分页。文件名按字面量忽略大小写，`content: true` 还会区分大小写地搜索 UTF-8 内容。`matches` 与当前页 `paths` 一一对应；`filenameMatch` 表示文件名命中，`hits` 返回从 1 开始的命中行和短 `snippet`。跨行查询仍按原始换行精确匹配，报告起始行。
- 搜索最多扫描 2000 项／4 MiB 内容，单文件最多 1.5 MiB；`truncated` 表示扫描不全。每个文件最多 5 条命中、每页最多 80 条，省略行时以 `hitsTruncated` 和页级 `matchesTruncated` 标记；长片段以 `hits[].truncated` 标记。缩小 `path` 或每页 `limit` 可以进一步定位命中。
- `read_file` 未传选项时维持旧格式：文件返回整文件 `version`、`contentBase64`，合法 UTF-8 还返回 `text`。`format: "text"` 只返回文本，`"base64"` 只返回 Base64，`"both"` 请求旧格式。缺失路径和目录按旧格式返回 `path`、`kind`、`version`，缺失版本可用于条件创建。`list_files` 每页最多 200 项，单目录最多 2000 项。
- `startLine`／`endLine` 为从 1 开始、包含两端的可选范围，省略一端时从首行开始或读到文件末尾。范围默认以文本返回，保留原换行，包含实际 `startLine`、`endLine` 和总 `lineCount`；起始行超过文件末尾时返回空文本和 `null` 范围。整个文件需是有效 UTF-8，最大 1.5 MiB。局部读取的 `version` 仍是整文件的 SHA-256 版本，可直接用于条件写入。
- `read_files` 的 `files` 参数最多接收 8 个 `{path, startLine?, endLine?, format?}`，整个调用只传一次 `projectHandle`。默认文本，二进制可显式要求 `base64`。结果按输入顺序返回 `files`，失败项带 `error`，不影响其他项。成功条目的 JSON 合计最多 256 KiB；因该上限省略文件时返回 `RESPONSE_LIMIT`，并设 `truncated: true`。可以缩小相应行范围再读。

跨文件修改时，先用 `search_files` 的 `hits[].line` 定位，再按需批量读取附近几行。例如 `read_files` 参数：

```json
{
  "projectHandle": "<project_info 返回的句柄>",
  "files": [
    { "path": "main.lua", "startLine": 12, "endLine": 26 },
    { "path": "res/layout/card.lua", "startLine": 4, "endLine": 18 }
  ]
}
```

### 静态检查

`check_lua_syntax` 和 `layout_check` 都接受 `projectHandle`、`path`，读取授权工程内最多 128 KiB 的 UTF-8 文件。布局可选传 `parent`，用于检查根节点的父容器约束。两者返回 `path`、被检查的整文件 `version`、`hasErrors`、`complete` 和诊断；已确认的错误会设置工具结果的 `isError`。布局中的动态表达式会保留 `complete: false` 和对应诊断。检查使用 LuaJ++ 编译器和字面量布局分析，不执行源码或导入；运行、视觉验证和打包仍在 IDE 完成。

### 文件变更

写入必须传 `requestId` 和读取时的 `expectedVersion`；rename 另传 `expectedTargetVersion`；undo/redo 使用 `get_history` 的 `expectedHead`。创建不覆盖。Lua 内容做编译语法检查。

同一 requestId 只能重试相同内容：native 在发布前持久 reservation 和规范请求摘要。已完成调用返回原事务结果；不同内容拒绝。未发布 reservation 被中断时返回明确 INTERRUPTED，不自动重做。journal/tombstone 为提交事实，补写结果不能覆盖它。断线不等于未写入，重连后查询事务或以相同 requestId/参数重试。

`get_transaction` 要求 `projectHandle`，并接受 `transactionId` 或原写入参数里的 `requestId`，二选一。没收到写入回包时，直接用 `requestId` 查，无需重发写入参数。落盘结果沿用原格式。仅有请求登记时，`status: pending` 表示仍持有原执行令牌，`status: interrupted` 表示没有该令牌；有事务日志但尚无结果时，`status: result_pending` 同时返回日志中的 `commitState`。这些状态会给出 `found: true` 和 `transactionId`。`found: false` 表示查询时没有记录。查询不执行恢复、重放或写入。

写入前在同一事务令牌下检查共享日志中的未完成操作，不全量读取历次编辑器同步结果。相同请求只读取原事务和其同步确认；编辑器恢复时单次安排历史补发。未完成的内部写入仍参与入站恢复判断。

`delete_path` 使用公开方法与原参数识别请求；目录删除后用相同参数重试仍返回原事务。`get_history`、事务查询和恢复都复核记录的路径是否属于同一个实际授权目录。越界历史留给内置 Agent 处理，入站服务不代为操作。

带会话的取消通知可停止搜索及批量读取。写入取消仅阻止发布前执行；进入发布后完成事务与条件补偿，并同步编辑器。连接超时不直接中断发布线程。工具错误使用 `isError` 和 `structuredContent`，文件事务的 `partial` 仍按失败返回。

编辑器回调每次最多等待 5 秒：主线程在准备保存前再次检查取消和截止时间；已经开始的保存继续持有令牌引用直到退出，避免另一笔写入与它并发。准备阶段超时会拒绝本次修改；提交后的同步超时会保留提交结果并报告待重试的同步警告。并发修改占用同一个 Lua 执行器时立即返回 busy 错误，不排队耗尽 HTTP 工作线程。这里的时限限制编辑器等待，不强行中断已经开始的磁盘提交。

同步失败后丢弃可能已被消费的编辑器快照；通知重播或相同 requestId/参数重试时重新捕获恢复状态，只重试同步、不重复修改文件。编辑器还有手动输入但草稿未成功保存时，不刷新或清空缓冲区；已发布的磁盘结果保留，编辑器同步待重试。

## 实现与生命周期

- `com/nekolaska/mcp/server/McpServerHost.kt`：NanoHTTPD 2.3.1，loopback、Bearer/Host/Origin 校验、1 MiB 请求体、4 并发连接、30 秒连接 deadline，不使用上传临时文件。
- `McpProtocolAdapter.kt`：JSON-RPC 方法、版本及取消适配。
- `McpRuntime.kt`：进程内用户启动会话、凭据与授权，关闭界面不会停止监听；无常驻前台服务，系统回收进程后需要重新开启。
- `mods/mcp/ServerUi.lua` / `mods/mcp/ProjectPickerUi.lua`：Material 3 连接面板和可搜索的工程选择器。项目列表复用首页扫描数据；点选仅更新面板里的授权草稿。
- `McpProjectRegistry.kt` / `McpProjectBackend.kt`：固定目录身份、相对路径、读取预算、显式工具白名单。
- `McpDocumentation.kt` / `McpDocText.kt`：使用随包目录做白名单和元数据，提供文档搜索、章节提取和分页。
- [McpProjectSearch.kt](../../legacy/app/src/main/java/com/nekolaska/mcp/server/McpProjectSearch.kt) / [McpProjectChecks.kt](../../legacy/app/src/main/java/com/nekolaska/mcp/server/McpProjectChecks.kt)：有界搜索、LuaJ++ 语法与布局诊断。
- `core/workspace/src/main/java/com/nekolaska/io/ScopedFileMutationBackend.kt`：将事务存储和实际工程目录绑定，复核历史、恢复及发布路径；编辑器保存继续使用共享事务令牌。
- `McpMutationHost.kt`：独立 Lua Globals、实际 AgentStorage alias 解析、主线程桥接。
- `mods/files/ExternalFileFacade.lua`：复用 FileMutationService/PatchEngine/FileMutationEngine；无聊天 Activity、Bean 或 xTask 依赖。
- `mods/mcp/EditorBridge.lua`：UI 局部快照、弱 Activity 注册、resume 重播。编辑器准备复用 native token；UI 等待不持 native monitor。

工程 scope 保留原词法路径（如 `/sdcard`），真实路径仅用于边界校验，以免切断原工程历史。MCP 与内置 Agent、编辑器保存共享原生协调器和撤销历史。当前文档成功写入后强刷，新输入先存恢复草稿；无编辑器时不提前 ack，下一次 resume 对账。

外部编辑器、任意 Lua 和其他未接入协调器的文件管理操作仍是外部写入者；Java 文件系统 API 不提供对非协作写者的原子 compare-and-rename。详见 [FILE_MUTATIONS.md](./FILE_MUTATIONS.md)。

SDK 选型：官方 Kotlin SDK 的 Ktor JVM 示例没有 Android server 兼容承诺，首版采用单个 NanoHTTPD 依赖与独立 adapter。当前 minSdk 26/targetSdk 33；API 26 仍待设备验证，不因 DEX 合并成功宣称所有设备通过。

构建依赖：`settings.gradle.kts` 将 `org.nanohttpd` 及其 `org.sonatype.oss:oss-parent` 父 POM 定向到阿里云 Central 镜像，避免 Maven Central 返回 403。其他依赖继续使用原有仓库配置；正常打包无需额外 `-I` 临时脚本。

## 验证记录与剩余边界

### 工作台改版（2026-12-07）

本批调整入站状态与权限文案，并将[工程开发约定](../../legacy/app/src/main/assets/res/doc/project_development.md)加入 `search_docs`／`read_doc` 目录。已通过文档查询与面板接线的桌面回归；没有用真实客户端复验整条连接及编辑器同步流程。最新构建和待验范围见[工作台交接](./AGENT_REFACTORING_MASTER.md#工作台与-builder-交接)。

### 桌面回包回归（2026-11-29）

针对手机本地 Agent 在工具失败后继续等待的报告，统一了 JSON 回包的编码、媒体类型和 `Content-Length`。23 项入站 JVM／loopback 回归及 Debug 构建通过，覆盖中文失败、请求接受 gzip、保留 JSON-RPC ID 和 `isError`。已在最新本地 Release 的 DEX 中核对该修正，构建标识见[本地 APK](./AGENT_REFACTORING_MASTER.md#本地-apk)。

追加的桌面对照使用真实 `McpHttpClient` 和 `McpServerHost`：同一会话完成 37 次工具调用，其中 24 次失败均收到完整结果，随后仍可读取。另用桌面任务调度桩验证内置执行器收到中文失败后只完成一次；缩短连接期限的夹具则确认连接可在后端生成失败前关闭。这些结果限定于桌面，手机端的实际客户端及触发条件尚待确认。

维护收口阶段通过 59 套 Lua、272 项 JVM 和 Debug 构建。入站夹具中已有 32 条旧结果时，一次新写入和两次同 ID 重试不调用 `listResults`；原生仍检查共享日志，保证能识别内置写入留下的未完成事务。该阶段尚未在手机复验。

搜索、读取与静态检查阶段：258 项 JVM 测试和 Debug 构建通过，版本码仍为 `71`。同一个双文件桌面 loopback 夹具中，旧路径搜索＋逐文件整读需 5 次工具调用、响应体 94,810 字节；行号搜索＋批量局部读取需 4 次、4,680 字节。两边使用同一补丁和布局检查，计数不含连接与额外冲突回归；该回归确认片段之外的变更同样使旧版本写入失败。

此前的可靠性阶段通过 58 套 Lua、236 项 JVM 测试、文档清单与 Debug 构建。桌面夹具覆盖工程身份替换、共享历史路径隔离、取消会话隔离、目录删除重试、排队保存取消、草稿失败保留输入和 Activity 重建后的重新捕获。

用户在连接面板改版前反馈当时测试正常。最新的工具、UI、授权与编辑器同步改动尚未真机复验；先验证新的跨文件流程、断线重连、切文件时的草稿保护、授权目录失效和已提交结果的编辑器回显。早期真机结果见下方。

### 桌面回归（2026-11-10）

编辑器等待超时、排队回调失效、运行中 token pin 延迟释放、同步快照重新捕获，以及连续等待超时后 HTTP 容量可用的回归通过。
本轮 Lua 全套、全部 JVM 单元测试与 Debug 构建通过，未重新进行设备验收。

### 首版设备记录（2026-11-06）

2026-11-06：桌面 JVM、Lua facade 和 Android Debug 构建通过；PJZ110/API 36 上真实 HTTP instrumentation 已验证初始化、工具目录、读取、创建、追加、重复请求不重复追加、版本冲突、删除撤销和历史 head。测试使用应用私有独立目录，没有修改用户工程。

OpenCode V2.2.5 经同号 ADB 转发的实际验收已确认 `connected`，资源目录发现两项内置文档；使用临时 location 的 runtime API 注册并在验收后移除，没有修改用户全局配置。外部窗口的 instrumentation 最终报告 Process crashed，故该记录只证明实际握手和资源发现，不证明长连接或结束生命周期。正常短程 HTTP 事务 instrumentation 单独通过。

首版 47 套 Lua 行为测试、JVM 测试、Debug/Release 和测试 APK 构建通过。之后新增免令牌模式，真实 loopback HTTP 的 JVM 测试确认无需 Authorization 即可连接，并仍拒绝非法 Host/Origin；相关 UI 测试及 Debug 构建通过。Inspector、编辑器可见强刷/草稿、Activity 重建、USB 拔插、真实进程死亡和 API 26 兼容性仍需分别验收。

随后用户从设置页开启读写授权，在实际 `demo1` 工程上完成 USB HTTP 验收：初始化、列目录、临时文件创建/读取、追加与重复 requestId 去重、过期版本拒绝、条件撤销及删除全部通过。临时文件已删除；操作保留在正常事务历史中。该记录补齐实际工程读写，不代替可见编辑器强刷/草稿验收。

设备测试入口为 `com.nekolaska.mcp.server.McpDeviceTest`。默认不保留监听；显式 instrumentation 参数 `externalClient=true` 提供 120 秒外部客户端窗口，令牌只暂存在应用私有 cache 的 `mcp-device-token`，finally 删除。该入口仅在测试 APK 中，生产配置不创建令牌文件。

## 参考

- https://opencode.ai/v2/docs/mcp-servers
- https://modelcontextprotocol.io/specification/2025-11-25
- https://github.com/NanoHttpd/nanohttpd
