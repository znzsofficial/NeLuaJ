# 首页、工程与编辑器实现

本页描述当前调用链和限制，不是视觉验收记录。使用方法见[首页指南](../app/src/main/assets/res/doc/home_zh.html)，设备验收见 [HOME_VALIDATION.md](./HOME_VALIDATION.md)，兼容底线见 [MAINTENANCE.md](./MAINTENANCE.md)。下文 Lua 路径相对 `app/src/main/assets/`。

## 页面与模块

| 模块 | 职责 |
|------|------|
| `main.lua` → `activities/home/HomeActivity.lua` | 启动首页、权限恢复、命名页面宿主 |
| `res/layout/home_layout.lua` | 四个目的地、颜色、原生壳接线 |
| `app/src/main/java/com/nekolaska/home/HomePages.kt` | 稳定页面键、item ID 与宽度策略 |
| `app/src/main/java/com/nekolaska/home/HomeShellView.kt` | 单个 ViewPager2、底栏/导航轨、可见页刷新合并 |
| `app/src/main/java/com/nekolaska/home/HomePageFragment.kt` | arguments 页面标识、视图重建与延后滚动恢复 |
| `activities/home/ProjectsPage.lua` | 工程搜索、最近打开、目录入口、恢复状态与 RecyclerView |
| `activities/home/ConversationsPage.lua` | 跨工程会话元数据列表、新建/打开/删除与 RecyclerView |
| `activities/home/HelpPage.lua`、`activities/home/SettingsPage.lua` | 帮助和设置；销毁时释放缓存视图，重建时重新接线 |
| `activities/home/HomeRows.lua` | 主线程列表快照比较、复用未变绑定表、连续区间通知 |
| `mods/project/HomeProjects.lua` | 后台只读工程扫描与过滤、目录验证 |
| `mods/project/RecentProjects.lua` | 真实打开时间记录，非目录 mtime 推断 |
| `activities/main/CreateProject.lua` | 打开独立创建页；可标记来源为会话入口 |
| `activities/home/HomeNavigation.lua` | 独立创建页结果的首页消费、请求去重与失败重试；编辑器由自身保存保护处理工程切换 |
| `mods/project/templates/Generator.lua` | 模板预览、参数校验和完整工程生成；独立文件资产与扩展规则见 [PROJECT_TEMPLATES.md](./PROJECT_TEMPLATES.md) |
| `activities/main/MainActivity.lua` | 编辑器装配、工作区恢复、安全离开与待办导航消费 |
| `mods/utils/ActivityUtil.lua` | 路由、带身份的待办导航、成功确认消费 |
| `mods/editor/LeaveGuard.lua` | 保存结果判定、重试/取消/明确放弃、过期确认保护 |
| `mods/project/ProjectContext.lua`、`activities/main/Workspace.lua` | 工程/浏览目录/文件快照与工程级标签、光标持久化 |
| `mods/project/ProjectMenu.lua`、`mods/project/ProjectPersistence.lua` | 工程菜单、编辑器占用门禁与可恢复改名 |

## 创建与打开

创建页只返回数据，不跨 Activity 传递回调。普通创建返回 `open_project` 或 `project_created`；从会话页发起且选择创建后开启会话时，返回 `open_agent_new`。首页把这条请求保留给编辑器消费，由编辑器核对工程、保存当前缓冲并确认新会话打开。创建成功与后续打开是两个结果。

普通打开工程/目录不强制载入 `main.lua`，也不覆盖无关 pending 请求；编辑器恢复已有工作区。新建工程后选择打开时，交接中显式带上 `main.lua`；选择不开启则只刷新列表。当前目录入口是直接打开已有可读目录，不提供 ZIP 导入或复制/覆盖导入。

## 列表加载与状态

`activities/home/HomeStyle.lua` 统一标题、操作层级和列表页壳。项目页保留一个创建主按钮，可见的「打开工程目录」在搜索区下方；项目行尾按钮与长按打开同一菜单。会话页只保留一个新建入口。重试／授权只在相应状态出现，首页启动不强制弹出授权。AppBarLayout 随列表滚动收起头部，以给横屏和大字体留空间；列表继续使用 `LuaRecyclerAdapter` 回收行。

- 工程扫描和配置读取通过 IO 任务执行，配置元信息按 mtime 缓存；图标交给现有 Adapter/Coil 加载。扫描只检查改名日志，不自动恢复迁移。
- 项目、会话、帮助三页均使用 `LuaRecyclerAdapter` 回收可见行；帮助目录先准备数据，不再一次创建整个目录的卡片 View。
- 项目和会话的 `HomeRows` 比较独立、只读的快照，不变时不创建新绑定表或通知 Adapter；变化时保留相同 key/内容的绑定，用共享前后缀确定一个连续区间，发出 changed 或 remove/insert 通知。它不是完整 DiffUtil，不保证移动动画或最小编辑序列。不要在提交后原地修改其源快照。
- 首次扫描超过 180 ms 时显示两个局部项目骨架，并公布读屏状态；已有项目在刷新期间保留。「继续上次项目」突出一项，其他近期工程可展开。搜索时隐藏近期区并显示结果数。近期记录读取失败独立提示，可继续浏览已扫到的工程。
- 搜索/排序文本在后台扫描时预先归一化；空搜索直接使用只读原列表，同一组匹配结果不会触发行重绑定。同名项目按路径补齐排序，避免不稳定顺序引发多余更新。
- 项目搜索匹配目录名、应用名和包名；最近打开来自单独持久化记录，不把目录时间当用户操作记录。
- 权限、加载、读取失败、空列表和无搜索结果分别表达；刷新失败保留上次成功结果，不把损坏索引伪装成空会话。
- 会话页通过 `ConversationStore.loadIndex(force)` 读取磁盘元数据，正常索引读取不加载正文；首次旧数据迁移仍需读取并写出旧记录。详情在 [AIAgent.md](./AIAgent.md)。

页面 `pause()` 取消任务并作废 generation；`dispose()` 还释放视图与 Adapter 引用。结果只在页面、工程和 generation 仍匹配时应用。

## 导航、返回与恢复

`ActivityUtil.setPending` 写入带身份、时间和 payload 的请求；编辑器验证目标与打开结果后才确认消费。失败请求保留，可显式重试或忽略；身份比较防止迟到回调清掉新请求。旧调用入口保留，但新交接不应使用先清除再执行的消费方式。

首页根 Back 交给系统。编辑器 Back 先关闭抽屉/搜索，再经统一离开保护：保存返回 `true` / `"same"` 才可正常离开；失败、nil 或异常保留缓冲区。放弃必须二次确认且快照仍是同一文件和正文。菜单与返回使用同一保护，`onPause` 不弹阻断对话框。

首页按实际宽度在 600dp 阈值切换底栏／导航轨，不重建 pager。编辑器单独计算代码区域：平板偏好开启时仍须能容纳文件栏和至少 480dp 代码区，否则暂回抽屉；缩略图默认透明叠在代码区右侧，按剩余宽度和字体比例决定是否显示，不改写偏好。自动换行开启时会在缩略图的触控区域前换行。

快捷工具栏和底部符号栏默认 `14sp`，分别支持 `12–24sp`。设置页与两条栏共用 `mods/utils/EditorBarTextSize.lua`；过小的旧值按默认字号显示，新选项按字符串保存，已有有效数值或字符串都能读取。双行符号栏与选中 Java 类名后出现的提示栏各自显示和清理。

顶栏保留运行、撤销和重做图标。默认快捷栏可横滑，含保存、备份、格式化、导入分析、API、资源、查找、打包、创建工程、项目设置和帮助；现有自定义集合不重置。查找占用同一行，`SearchCode` 按文件绑定、正文版本和选区确认替换范围；匹配坐标与编辑器同用 UTF-16，替换前按 UTF-8 字节校验保存上限。全部替换仅改当前文件并可一次撤销。`Actions.pressRun` 用实际菜单锚点，顶栏和快捷栏共用实际运行目标；切换目标后旧菜单不能启动原请求。同名标签补最短可区分的目录，标签独占一行，打开布局文件提供布局助手入口；只有目标文件真正打开后才关闭抽屉。

Fragment 通过稳定 arguments 页面键向新 Activity 的命名 Lua 宿主重新建页，不持久化 Lua closure。关键视图有稳定 ID；列表 LayoutManager 状态与 ScrollView 偏移等待 `__homeUi.pageContentReady(key)` 后恢复，避免空 Adapter 提前恢复导致位置丢失。真实系统回收、主题重建与横竖屏恢复仍需设备验证。

### 帮助目录与阅读页

首页「帮助」与编辑器「帮助」共用 `mods/help/DocCatalog.lua` 和 `mods/help/DocList.lua`。目录可按标题、说明、标签或分类搜索，也可按分类筛选；清除关键词不会取消分类筛选。

目录提供中文、英文和日文。点文章后由 `HelpActivity` 打开；Agent 的 `help, "agent"` 直接显示文章，不创建目录。日文界面优先打开有英文版的文章，仅有中文版的文章继续走原文件。阅读页只加载随应用分发的已知文章，支持内部锚点和语言链接；外部 HTTP／HTTPS 链接交给浏览器，读取失败可重试或返回。回到原列表时保留关键词、分类和滚动位置；从编辑器打开帮助不会发出文件跳转请求。给内置 Agent 和外部 MCP 的开发约定以[随包文档索引](../app/src/main/assets/res/doc/agent_docs.md)为入口。

## 工程改名与数据保护

`ProjectPersistence` 为顶层工程改名保存单个 durable journal，迁移工作区、会话工程归属、最近打开、Agent 根目录别名和出站 MCP 工程权限，**最后才移动工程目录**。新路径合并原有 MCP 限制，服务器或工具在任一路径禁用就保持禁用；权限写入失败保留旧目录，可从日志重试。原工作区、会话快照及存储文件保留；多文件迁移不宣称事务性。

显式前台重试通过 `ProjectMenu.resumePendingRename()` 检查占用后执行。后台扫描只读 `pendingRename()`；不能在 IO 刷新时擅自继续改名。返回的 `detail` 包含阶段、错误、可重试性与完成状态；最终日志清理失败可能 `ok=false` 但 `completed=true`，不能伪报全部成功。

已知占用的工程先关闭编辑器再改名，避免标签闭包/自动保存写回旧路径。跨 Activity 检查保守阻止可见的活动编辑器，但当前 registry 只公开最新实例，不是完整多窗口/跨进程租约。

Agent 根存储通过别名保留，**不自动改写旧 ChangeSet 内嵌绝对路径、scope 或未定义的子目录哈希桶**。旧文件撤销历史不能承诺在改名后继续重放；日志/备份暂无自动垃圾回收，应在确认恢复前保留。

编辑器文件列表的粘贴、剪切、删除和普通文件／文件夹改名与编辑器保存、Agent 写入共用原生写入锁。改名前保存受影响的活动文件，成功后按新路径恢复标签；正文未变时保留撤销历史。操作按实际结果统计，只关闭已确认移除的源标签。粘贴独占创建目标；剪切在目标副本已存在且核对剩余源内容后才继续删除，失败可在原粘贴目录重试。手动大目录仍可操作，这类操作不进入 Agent 的有限快照历史。

### 工程树和目录视图

常驻文件栏默认显示「工程树」，手机抽屉默认显示目录。文件栏顶部的「更多」可切换视图、查看当前选项并记住选择。目录路径独占文件栏底部，当前目录优先显示；点父目录可返回，点省略号可访问更早的路径。特别窄时父目录也收进省略号，新建和定位收进「更多」。工程外仍浏览目录，树视图隐藏路径栏。树的展开状态按工程随工作区保存；「定位当前文件」展开祖先并滚到正在编辑的文件，切换标签会清除尚未完成的定位请求。

展开和定位只改变树的显示，不更改浏览目录或 Agent 工程范围。同一工程内浏览子目录也继续保留 Agent 的会话和正在运行的回合。树视图顶部新建与「更多」中的粘贴以工程根为目标；文件夹行菜单优先列出子项新建与「粘贴到此处」，删除单独放在最后。确认前显示目标，剪贴板会复核从树复制或剪切的来源。目录视图可在顶部「更多」进入批量选择；如果此前浏览的子目录已被移除，切回目录视图时回到工程根。

`FileBrowserEntries` 共用排序与文件分类；工程树过滤会重定向的路径。`FileBrowserState` 调度后台逐目录读取，维护展开、错误及定位；`FileBrowserView` 绑定两种视图的同一批文件行，`FileBrowserRows` 按行身份只通知变化范围；`MainFileList` 接入当前工程与原有文件操作。进退目录有轻量方向过渡，树展开时只有当前分支变化。慢读超过 180 ms 才显示骨架，热刷新保留上次结果，切工程或收起路径后的回包不会覆盖当前视图。系统关闭动画时直接更新。宽窄窗切换只移动文件栏内容，系统抽屉的直接子视图保持不变，避免与尚未结束的滑动动画竞争。

## 公共基础控件

`mods.ui.Components` 返回新布局表，不创建或缓存 View。首页的 `HomeStyle.action`
保留兼容入口，委托给公共 `button`（旧 `quiet` 对应 `text`）。

```lua
local UI = require "mods.ui.Components"
UI.button { id = "save", text = "保存", variant = "primary" }
UI.iconButton { id = "folder", icon = res.drawable("folder"),
  description = "打开目录", variant = "tonal",
  props = { layout_marginStart = "12dp" } }
UI.textField { id = "path", hint = "目录路径", text = "/sdcard/Projects",
  singleLine = true }
```

- `button`：`primary`（默认）、`tonal`、`outlined`、`text`，采用对应 Material 主题属性。
- `iconButton`：`standard`（默认）、`filled`、`tonal`、`outlined`；`description` 同时用于无障碍描述和 tooltip。
- `textField`：outlined `MaterialTextField`，默认单行；颜色在调用时读取当前 Activity 主题。
- 原生属性、监听器等放进 `props`，最后覆盖默认值；例如 `props = { onClick = save }`。
  传入的 options 不会被修改，props 中嵌套对象按引用使用；不要跨页面复用带 View/Activity 的对象。
- 业务校验、提交、加载状态与点击行为由页面管理。未知按钮 variant 会显式报错。

### 操作反馈

编辑器的日志反馈，以及 API、资源、日志与备份和导入分析的复制确认，用当前页面的 Material Snackbar。复制使用对应完整数据；大文件预览如已截断，按钮明确只复制已展示部分。导入分析先保存当前文件，零勾选不写剪贴板。详情关闭后再显示页面提示。「关于」里的 QQ 跳转失败直接显示在弹窗内。创建完成立即退出、换色后重建页面时仍用系统 Toast；Lua 服务、vConsole 和未接入页面反馈的日志调用也保留 Toast。

## 验证边界

Lua 套件验证实际模块与宿主替身，JVM 测试覆盖页面身份/宽度策略等纯逻辑；它们不证明 TalkBack 播报、真实 FragmentManager 恢复、滚动流畅度或 Material 视觉效果。当前没有自动草稿，保存失败后的未落盘正文仍在内存，不保证进程死亡后恢复。

性能回归用操作计数而非桌面耗时冒充真机性能：`TestHomeRows` 检查不变快照零绑定/通知及随机区间回放；`TestHomeProjects` 检查不变刷新零额外 View/占位图创建；`TestHomeConversations` 用大量索引行检查局部更新；`TestHomeShell` 检查帮助壳的加载次数不随目录条目数增长。磁盘扫描/索引读取和线性快照比较仍会执行，首次绑定与设置页布局也不是零成本；冷启动的类名预加载尚未在真机定位。本轮没有设备帧时间、内存或提速百分比保证，采样步骤见 [HOME_VALIDATION.md](./HOME_VALIDATION.md)。
