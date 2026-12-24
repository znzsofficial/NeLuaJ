# 首页、工程与编辑器实现

下文以现有 `:app` 为主。独立 `:native-ide` 的操作见[手机工程手册](../manual/phone-project.md)，实现边界见[原生迁移](../language-runtime/12-ide-tools.md#迁移顺序)。两者共用工程历史格式、文件版本和 Sora 核心适配。

本页描述当前调用链和限制，不是视觉验收记录。使用方法见[首页指南](../../legacy/app/src/main/assets/res/doc/home_zh.html)，设备验收见 [HOME_VALIDATION.md](./HOME_VALIDATION.md)，兼容底线见 [MAINTENANCE.md](./MAINTENANCE.md)。下文 Lua 路径相对 `legacy/app/src/main/assets/`。

本体首次使用 Sora 0.24.7，保留 [EnhancedLuaEditor](../../legacy/app/src/main/java/com/androlua/EnhancedLuaEditor.java) 回退。两种控件均使用 [EditorAdapter](../../legacy/app/src/main/assets/mods/editor/EditorAdapter.lua)。见[本轮验证](./HOME_VALIDATION.md#2026-12-14-正式-ide-接入)和[分发说明](./RELEASE_NOTES.md)。

### NeLua 文件试用

内置运行版新建工程时，NeLua 排在模板列表首位。打开工程中的 [res/layout/main.lua](../../ide/content/src/main/assets/templates/nelua/files/layout.lua.tpl)，布局助手读取当前缓冲中的静态布局表，复用运行页渲染器进行只读预览。事件和可变状态放在 `main.lua`，点击效果在运行时验证。旧布局仍使用原有助手与草稿机制。控件和属性见[布局入门](../manual/language.md#从新建工程到布局预览)。

[NeLuaEditorTasks](../../ide/editor/src/android/java/com/nekolaska/editor/NeLuaEditorTasks.kt) 在每个编辑窗口串行处理预览、工程检查和运行或打包的快照准备。新操作会取消尚未交付的旧结果。正在执行的同步编译可能继续到结束，未交付的快照会清理。发给运行页或 Builder 后，关闭编辑器只解除回调，快照由接收方回执或后续过期清理释放。

[EditorCompletion](../../ide/editor/src/main/java/com/nekolaska/editor/EditorCompletion.kt) 返回 Java、Table、Task 候选和参数签名。旧弹窗经 LuaJavaCompletion 转成 LuaTable。

以下文件头仅用于 Legacy 宿主的单文件预览。新版工程所有 Lua 文件默认启用 NeLua，详见[语言入门](../manual/language.md)。

```lua
--!nelua
---@class User
---@field name string
local User = {}
local function label(user: User?)
    return user?.name ?? "guest"
end
return label(nil)
```

- 在 `user?.na` 后查看字段补全。把 `local n: number = "abc"` 放在最后一行 return 之前，使用“代码 → 检查错误”定位类型冲突。Sora 只分析本次缓冲，不执行模块。
- “文件 → 编译”对带标记的文件展示展开结果，可复制。预览不会保存或生成 .luac。对工程文件可进一步点“检查工程依赖”。NeLua 工程内未标记的 Lua 模块直接做工程检查。旧工程的普通文件沿用原先的保存和编译流程。
- [工程检查](../../ide/editor/src/main/java/com/nekolaska/editor/NeLuaProject.kt) 以当前工程目录为 APPLICATION 根，扫描 .lua，用当前编辑正文覆盖磁盘文件，其他文件使用磁盘版本。后台重新检查文件集合与 FileMutationEngine 版本，回到 UI 时核对编辑器快照。按[共享规则](../../language/frontend/src/main/kotlin/com/nekolaska/language/ApplicationModules.kt) 判定 main、重复模块、缺失模块和动态 require。工程检查也会运行共享 APPLICATION 前端，静态检查不保证目标后端能生成字节码。旧项目的 init.lua 赋值或宿主全局可能超出 APPLICATION 子集。
- “检查工程依赖”会在本次快照内核对现代模块的调用参数和首返回值，包括字面量 Worker 模块名。类型提示保留调用文件和行号，不拦截运行或打包。没有把全工程扫描放进逐键高亮。详见[模块契约](../language-runtime/03-language.md#跨文件调用检查)。
- [双包实验构建](../../tests/runtime/pipeline/README.md#内置运行的双包实验)改用「在 IDE 内运行（实验）」，每次运行先确认路径和信任。独立进程仍与 IDE 共享权限。
- 默认构建中带标记的工程文件在“运行”菜单另有“用 NeLua Runner 运行工程（实验）”。入口 main.lua 必须返回函数。[示例和安装步骤](../../tests/runtime/pipeline/README.md)。IDE 先检查并生成文本，独立同签名 Runner 只获得当前临时文件的读取权。回传的路径须匹配本次模块集合，跨文件打开须核对版本，点击“定位源码”才跳转。未安装同签名 Runner 时不回退执行。
- NeLua 工程可从首页工程菜单或编辑器进入「工程设置」，修改应用名称、包名、版本名称和版本号。「应用到编辑器」更新 [nelua.json](../language-runtime/09-project-build.md#工程配置) 缓冲，可一次撤销，保存后写入磁盘。其他字段通过 JSON 源码编辑。工程菜单显示与旧配置的差异。运行和打包先检查当前配置草稿，有错时留在原页。通过后按正常保存流程切到 main.lua，再检查工程快照。若图标或页面模块缺失，可从报错对话框定位到配置行。修正后再次选择运行或打包。打包需另装含 Runtime 模板的同签名 Builder，详见[手机打包与资源约定](../../tests/runtime/pipeline/README.md#手机上从新建到安装)。
- Sora 对带标记文件使用现代 AST 做缩进，高亮和诊断共享当前版本的解析结果。插值表达式中的变量参与引用高亮，格式化保留模板内部文本。残缺代码允许回退到词法高亮，无法安全格式化时保留原文。
- [现代语法边界](../language-runtime/03-language.md#现代语法试验)和[工程编译 CLI](../../compiler/vm/README.md#应用模块编译)分别说明可用范围。正式“运行”、重命名和 Builder 默认路径尚未切换到新方言。

### 实时诊断与表键补全

在编辑器设置中，补全触发延迟可选 35、65、120、180 毫秒，默认 65。这个值控制输入后的首次请求，实际显示还需要后台分析时间。连续输入只保留最新一次待查位置。输入法组合期间不替换文字，首次请求遇到组合状态会在 80 毫秒后再检查一次，之后沿用编辑器定时刷新。

实时诊断可选「仅错误」「隐藏未使用变量警告」「错误和全部警告」（默认）。设置只影响当前文件的自动诊断，工程检查仍可主动获取提示。警告用波浪线标出，点按查看详情，也可从问题列表定位。

在 `--!nelua` 文件中试写以下代码。在空表内输入 `na` 可补成 `name = `，已有等号时只替换键名。已经填写的键从候选中排除。

```lua
--!nelua
type User = {name: String?, age: Int?}
local u: User = {}
return u
```

[表键补全](../../ide/editor/src/main/java/com/nekolaska/editor/TableKeyCompletion.kt) 读取当前文件的具名结构或 LuaDoc 类型。仅处理有明确类型的单变量局部初始化及其中的嵌套表。遇到动态键、重复键或无法确认的结构时停止推断。编辑器只在分析副本中补全正在输入的字段，另支持在文件末尾补一层右花括号。无类型的表仍可通过 `u.` 查询已知成员。

[NeLua 语义检查](../../language/frontend/src/main/kotlin/com/nekolaska/language/SemanticChecks.kt) 在前端检查通过后按声明身份查未使用变量，并检查同一张表内重复的具名键和简单字符串键。写入、闭包、默认参数和插值引用都参与判断，跳过下划线开头的名字、隐式接收者和解构声明。拼写建议指向的声明会暂缓提示未使用。每个文件最多 32 条语义提示，不自动删除字段或初始化表达式。

在 NeLua [模板布局](../../ide/content/src/main/assets/templates/nelua/files/layout.lua.tpl) 里试写 `{"Row", ga}`，光标放在 `ga` 后可以补成 `gap = `。改成 Box 就不会提示 gap。子控件的 weight 只在 Row、Column 下可选。已填写属性不再推荐。

[布局辅助](../../ide/editor/src/main/java/com/nekolaska/editor/LayoutAssistance.kt) 使用与 Runtime 一致的属性规则。在 `res/layout/` 的静态布局里，重复 ID、不适用属性和取值越界会显示警告。把 Text 的 `textColor` 拼成 `textColour` 时，若颜色合法且没有同名键，可以点按警告修正。计算键、动态表达式和无法识别的控件结构会停止推断。

### LuaJ++ 语法对照与补全恢复

[方言测试](../../legacy/app/src/test/java/com/nekolaska/editor/LuaDialectMatrixTest.kt)使用本体编译器在内存中编译样本，不调用生成的函数。针对同一份源码检查作用域、指定名字的高亮绑定、格式化前后词元及再次格式化的稳定性。样本覆盖省略关键字、循环与跳转、异常、分支、lambda、导入、局部捕获、运算符及长字符串。通过这些样本只证明列出的组合，不代表所有表达式和运行时语义均已覆盖。

| 编辑场景 | 当前处理 |
|---|---|
| `local:print, type`、`catch`、`catch()`、`catch(err)` | 前者建立局部声明。只有显式异常参数建立参数绑定。已有表被局部捕获时保守处理潜在别名 |
| 在文件末尾输入 `if ok then print(data.na` | [LuaCompletionSyntax](../../ide/editor/src/main/java/com/nekolaska/editor/LuaCompletionSyntax.kt) 复用作用域配对栈，用至多 8 个零宽结束标记恢复提示。括号错配、缺少 until 条件、残缺条件表达式等不恢复 |
| 先 `local data=user`，后 `data=config` 或 `data=File('x')` | 在顶层或函数内，按使用位置寻找同一作用域内已结束的单目标赋值。支持静态表、稳定别名与已知构造调用。嵌套写入、多目标赋值、跳转或无法确认时放弃推断 |
| `switch`、`case`、`when`、`catch` 后回车 | Sora 仅检查当前行的简单选择值、空参数调用等形式。跳过字符串、注释和已经写入分支正文的情况 |

文件中间只在分号或明确的块边界前补齐括号，不把换行当作语句结束。恢复后重新检查包含光标后续内容的完整快照。只在补全时恢复，原文、模块导出、跳转、诊断及格式化继续使用严格输入。

#### 分析会话与变量浮窗

在 Sora 打开的 Lua 文件中点按局部变量名，光标附近显示变量名、可确认的类型、声明行和当前位置的读写角色。例如，写下 `local count=1`、`local total=count` 后点按 `print(total)` 中的 `total`，可以看到数字类型和来源 `count`。重新赋值后只显示能追溯到本次读取的直接来源。分支结果不唯一时省略来源。提示只展示名字和简单调用，不展示字符串内容。

[LuaSymbolHints](../../ide/editor/src/main/java/com/nekolaska/editor/LuaSymbolHints.kt) 与引用列表共用局部声明身份和类型推导。只对完整 AST 中明确声明的名字生成只读行。全局名、普通字段、隐式 self 和恢复节点不触发该提示。输入时继续走原有补全。点按时复用后台请求和光标浮窗，已显示的诊断优先。返回时复核编辑器绑定、正文修订、光标和点按序号。浮窗不提供插入操作。若输入法把点中的现有词标记为组合输入，仍可保留这条只读提示，正文一变就关闭。见[Android 14 取样](./HOME_VALIDATION.md#2026-12-15-分析会话与变量浮窗)。

[LuaAnalysisSession](../../ide/editor/src/main/java/com/nekolaska/editor/LuaAnalysisSession.kt) 随不可变词元列表存活，按需共享完整 AST、名称映射、LuaDoc 与 [LuaScopeIndex](../../ide/editor/src/main/java/com/nekolaska/editor/LuaScopeIndex.kt)。[LuaScopes](../../ide/editor/src/main/java/com/nekolaska/editor/LuaScopes.kt) 为每次查询单独创建函数传播、表达式片段缓存和推导预算。直接词法对照、合成闭合词元和模块文件单独分析。模块依赖的路径和版本仍按请求复核。

#### 文件大纲与折叠

在 Lua 文件的搜索栏打开选项，选择「文件大纲」。留空时按源码顺序列出命名函数、方法、表和可确定名称的表字段。已有搜索内容按名称忽略大小写筛选。每次最多显示 128 项。选中后跳转到名字位置，用「返回原位置」回到跳转前的 UTF-16 光标。读取未保存正文，编辑或切换文件后丢弃旧结果。

[LuaOutline](../../ide/editor/src/main/java/com/nekolaska/editor/LuaOutline.kt) 只取完整树中的结构。Sora 关闭自动换行时，可用行号旁的箭头折叠或展开函数、表、分支、循环等多行块。保留首尾行，结束行可能还有其他语句。折叠只改变可见行，编辑器保存、编译和复制仍使用原始正文。进入隐藏行、建立选区或修改正文时恢复显示。折叠状态不跨文件持久化。

[Sora 行映射](../../ide/sora/src/main/java/io/github/rosemoe/sora/widget/FoldLayout.java) 只在 0.24.7 的 LineBreakLayout 外层工作。依赖该版本包内可见的 layout 字段。升级 Sora 时须对照行迭代、触点坐标、键盘导航、编辑和释放路径。自动换行的视觉行与文档行不一一对应，暂不接入。见[结构和诊断取样](./HOME_VALIDATION.md#2026-12-15-结构导航折叠和诊断卡片)。

#### 诊断卡片与续行格式化

[诊断卡片](../../ide/sora/src/main/java/com/nekolaska/ideprobe/DiagnosticCard.java) 沿用 Sora 的定位、波浪线与 Quickfix。使用与变量和补全相同的主题色、圆角和描边。错误、警告和提示分别使用红色、琥珀色和蓝色标记。消息可以换行滚动。

[结构诊断](../../ide/editor/src/main/java/com/nekolaska/editor/LuaSemanticWarnings.kt) 只在 Lua 编译通过且有完整绑定时运行，最多额外显示 32 条。相同的静态表键提示首次出现的行号，保留全部表达式。单变量 local 显式初始化为 nil 时，仅在无注释、无断行、后续语句边界安全时提供移除初始化操作。

[续行缩进](../../ide/editor/src/main/java/com/nekolaska/editor/LuaContinuationIndent.kt) 根据 AST 识别跨行赋值、返回值、表字段、运算和成员链。同一深度连续换行只增加一级缩进。保留选区外正文、注释和长字符串，继续复核词元和编译结果。

#### 局部变量重命名与未使用提示

[变量卡片](../../ide/sora/src/main/java/com/nekolaska/ideprobe/SymbolCard.java) 顶部显示名称和类型，能确定来源时增加一行，底部显示读写角色、声明行和可用的重命名操作。点按「重命名」输入新名称，先查看替换次数和涉及行号，再确认写入当前缓冲。Enter 和 Tab 不触发重命名。首次支持显式 local 变量，变量名限 1 至 64 个 ASCII 字母、数字或下划线，首位不能是数字。参数、局部函数声明、成员、全局名和隐式接收者不提供这个入口。

[LuaLocalEdits](../../ide/editor/src/main/java/com/nekolaska/editor/LuaLocalEdits.kt) 按声明身份收集最多 128 处，预览列出前 12 个不重复的行号。新旧正文均须编译通过且具有完整的名称映射。逐词元对照新旧拼写、类别、AST 和词法绑定。遇到同名声明、捕获变化、`_ENV`、`local:`、超限或语法不明时不写入。确认时再次检查编辑器、文档修订和原文。首次到末次命中之间只调用一次替换，按 UTF-16 恢复光标。没有直接写磁盘的操作。

语法通过后，Sora 在当前 Lua 文件中标出最多 32 个无其他引用的单变量 local 声明。写入和闭包捕获均算引用。名字以 `_` 开头时视为有意保留。点按警告可将名称改为下划线前缀形式，保留初始化表达式。若建议名称已出现或属于特殊名称则省略修复。修复前校验分析代次、文档对象、版本和原位置文本。语法错误和模块调用提示仍使用各自的诊断来源。见[卡片和编辑操作实测](./HOME_VALIDATION.md#2026-12-15-变量卡片重命名与快速修复)。

#### 抽象语法树与推断边界

[LuaAst](../../language/frontend/src/main/kotlin/com/nekolaska/editor/LuaAst.kt) 和 [LuaAstParser](../../language/frontend/src/main/kotlin/com/nekolaska/editor/LuaAstParser.kt) 复用现有分词，用递归下降解析语句，用 Pratt 算法解析表达式。节点记录从起始词元到结束词元之前的范围。即使只解析函数体，索引也指向原词元列表，编辑器继续从词元读取 UTF-16 位置。注释和空白保留在原文中。拆开的运算符只有在原文相邻时才可合并。

[LuaAstSnapshot](../../ide/editor/src/main/java/com/nekolaska/editor/LuaAstSnapshot.kt) 为当前词元建立语法树，按需生成[节点索引](../../language/frontend/src/main/kotlin/com/nekolaska/editor/LuaAstIndex.kt)和[词法绑定](../../language/frontend/src/main/kotlin/com/nekolaska/editor/LuaAstBindings.kt)。编辑器只弱引用最近一份完整的缓冲快照，不向磁盘写入用户代码。模块文件和光标专用的临时副本不进入这份缓存。

| 场景 | 使用方式和边界 |
|---|---|
| 连续编辑 | 正文变更时重新分词。词元和运算符相邻关系相同可复用整棵树；否则在完整顶层语句的分号或未改变的语句关键字处重新解析。后缀只在词元索引未移动且分隔仍成立时复用。遇到 lambda 吞掉分号、提前返回或边界不明，扩大解析范围。每次修订重新绑定名称，从新词元读取偏移。 |
| 残缺输入 | 补全可以保留完整的顶层语句，把第一个无法确认的语句到末尾标为一个 Error 节点。语法树不越过该节点猜测作用域。已闭合的表、参数列表和函数体可按精确范围单独解析。原有光标括号恢复仍限制在分析副本内。 |
| 变量与补全 | 表字段、调用实参、分支赋值和函数返回读取语法节点。Java 签名对已完成的十进制整数字面量复用 [JavaIntegral](../../core/host-contract/src/main/java/com/nekolaska/rules/JavaIntegral.java) 匹配成本调整重载顺序，保留其他候选。用实参范围定位当前参数，输入到逗号还没写下一个参数时用括号深度辅助。动态写入、别名逃逸和模块路径继续用 LuaScopes 与 LuaChunk 检查。 |
| 高亮、引用和导航 | 完整快照共享同名遮蔽、参数、闭包捕获和隐式接收者的绑定。赋值目标与比较表达式由节点区分。无法得到完整树时保留已有词法分析路径。恢复结果不用于模块导出或跳转。 |
| 格式化与诊断 | 格式化通过完整树识别一元运算，仍复核编译器、词元和原文边界。缩进沿用作用域深度。LuaJ++ 编译器继续负责语法诊断。 |

每个解析范围最多 12,000 个词元，递归预算 64 层，单次后缀或同层运算链最多 128 步。[LuaValueSyntax](../../ide/editor/src/main/java/com/nekolaska/editor/LuaValueSyntax.kt) 复用完整节点，额外片段解析共用 24,000 个词元的预算，块缓存最多 128 项。尚未做到增量分词、跨任意语法错误恢复或一般控制流分析。

#### 变量类型与函数传播

[LuaType](../../ide/editor/src/main/java/com/nekolaska/editor/LuaType.kt) 从语法节点推导基础类型。数字运算、比较、字符串拼接、逻辑运算和条件表达式只合并可确定的结果。查找引用时，声明可显示 `number | string` 等联合类型。对重新赋值的变量，从某个读取点发起查询时，该行可显示到达此处的值类型。值可能为 nil 的字段不作为已知成员补全。

[LuaAssignmentFlow](../../ide/editor/src/main/java/com/nekolaska/editor/LuaAssignmentFlow.kt) 按同一个局部声明合并嵌套条件、多条语句和重复写入。每条路径取最后一次赋值，已返回的路径不参与后续合并。分支没写入时可沿用明确的初值。限 64 处写入、128 条语句、8 层和 16 个到达值。循环中的写入、闭包改写、跳转、未知赋值和未覆盖路径使推断失效。

[LuaFunctionFlow](../../ide/editor/src/main/java/com/nekolaska/editor/LuaFunctionFlow.kt) 按声明归集调用点，供 Lua 值和 Java 实例推断共用。

- 函数形参根据至多 16 处直接调用推断。按实参位置合并标量、表字面量的共有字段或一致的 Java 实例。普通表实参可能通过别名改变，不凭变量名推断其字段。仅返回某个形参的局部函数还可以按当前调用分别推断。
- 函数体支持嵌套条件和提前返回，限每块八条单变量初始化、八层、16 条返回路径。普通调用要求每条路径都明确返回单个表达式。多变量声明如 `local ok,row=read()` 可按位置提取所有路径上数量一致的显式返回值，最多 32 个位置。引用来源可显示 `read() #2`。缺项、变长展开或递归超限时放弃推断。
- [LuaSignatureHints](../../ide/editor/src/main/java/com/nekolaska/editor/LuaSignatureHints.kt) 用前八个输入完毕的参数对 Java 重载排序。优先展示与已知 Java 实例、字符串、布尔值或数值相符的签名。运行时仍由桥接层选择重载。

[LuaTableWrites](../../ide/editor/src/main/java/com/nekolaska/editor/LuaTableWrites.kt) 检查别名、逃逸和修改。[表补全](../../ide/editor/src/main/java/com/nekolaska/editor/LuaTableCompletion.kt) 支持进入至多四层具名表、唯一静态写入和方法。对 `setmetatable({}, {__index=P})` 和 `P.__index=P; setmetatable({}, P)` 支持一层可验证的原型字段，实例同名字段优先。不调用元方法，不推断动态键或动态索引函数。

[LuaDocTypes](../../ide/editor/src/main/java/com/nekolaska/editor/LuaDocTypes.kt) 读取同一文件相邻的独立注释行，支持简单类型名、点分类型名、`@class`、`@field`、`@type`、`@param` 和 `@return`。例如以下参数使用 `user.` 可提示 `name` 和 `save()`，使用冒号只提示方法。

```lua
---@class User
---@field name string
---@field save function

---@param user User
local function show(user)
  print(user.name)
end
```

注解不改变程序运行行为。重名类、冲突标记、脱离声明的标记和字符串内的伪标记不作为依据。注释限 512 行，每行限 512 个 UTF-16 单元。泛型、联合类型注解、跨文件注解与完整的多返回值注解暂未支持。

[LuaBufferTokens](../../ide/editor/src/main/java/com/nekolaska/editor/LuaBufferTokens.kt) 用单个弱引用复用分词结果，限 128 Ki 个 UTF-16 单元、12,000 个词元。高亮的作用域分析、成员与签名补全、查引用、定义跳转和调用检查仅在输入全文相等时复用。相同长度、路径或哈希不能证明输入相同。并发未命中允许各自计算，回收后重新分词。词元关联的分析会话可以保留完整绑定，不保存恢复括号、工程路径、依赖文件版本或 UI 修订。光标和会话修订仍由编辑器复核。

### 当前文件变量与 Sora 设置

在局部变量上使用「代码 → 查找引用」，结果按声明、读取、写入、读写标记，最多 128 条。`local data = user` 的声明可显示 `table ← user`。简单写入也会显示来源名称或调用名，省略字面量内容。点击结果沿用原有返回历史。「跳到定义」在普通读写处可回到声明。字段名、表键和字符串不算局部变量，同名遮蔽和闭包按声明位置区分。

`local user={name="Neko", age=18}; local data=user` 后输入 `data.` 可选字段。`:` 只提示确认是函数的成员。分析具名键的表构造器和直接写入，动态键、重复键、别名写入、传给未知函数等情况放弃字段推断。局部别名和简单返回值最多追踪四跳。同一作用域内的完整条件赋值可合并，限制见上文。详见[变量分析](./IDE_DEPENDENCIES.md#光标处的变量分析)。

在「设置 → Sora 编辑器」调整手感。光标动画、到边缘回弹和插入制表符默认关闭，惯性滚动、双指缩放、行号、当前行高亮、缩进参考线和括号匹配默认开启。已有的手动设置优先。惯性控制松手后是否继续滑动，回弹控制惯性滑动越过边缘的范围，系统边缘效果可能仍显示。行高可选 100%、110%、120%、130%、150%，光标宽度 1–4 dp，闪烁间隔可选常亮、300、500、750、1000 ms，默认依次为 100%、2 dp 和 500 ms。

「设置 → 编辑器 → Tab 宽度」可选 2、4、8，默认 4。Sora 的 Tab 键、回车缩进及 Lua 格式化使用同一缩进模式。切换模式不会重写已有文本，执行格式化才会转换可安全处理的行首缩进。`WorkbenchStructure` 在后台复用分词结果，跳过字符串和注释中的括号。缩进参考线按可见代码的缩进变化计算，光标移动复用已生成的配对表，超出高亮分析范围时不生成。

配色中可独立设置数字、函数名、运算符和变量引用背景。未指定时依次沿用 UserWord、BaseWord、主题次要文字色和主题主色。引用背景使用固定透明度，保留文字可读性。

### Sora 工作台试验

本体及独立试验包均在 [MainActivity](../../legacy/app/src/main/assets/activities/main/MainActivity.lua) 装配视图时启用 [SoraWorkbench](../../legacy/app/src/soraWorkbench/assets/SoraWorkbench.lua)。[构建方式](../../tools/runtime-audit/README.md#sora-工作台试验)可使用 `-PideStandaloneWorkbench=true`。旧三开关模式保留测试夹具。它与普通 IDE 可以并存，但如果两端指向同一工程目录，文件仍共享。请使用测试工程副本。

- 首次默认 Sora，后续记住本包内的选择。打开「代码 → 切换 · LuaEditor」即可回退，反向切换入口位于同处。确认后调用 `EditorUtil.save`，失败或版本冲突时保留原控件和缓冲区。新控件载入并核对正文，沿用 UTF-16 选区、标签和文件版本，重置撤销栈。旧控件释放，`EditorSession.rebind` 使旧的异步请求失效。
- [EditorAdapter](../../legacy/app/src/main/assets/mods/editor/EditorAdapter.lua) 区分 TextWarrior 的长度参数和 Sora 的右开区间。[SoraPane](../../legacy/app/src/soraProbe/java/com/nekolaska/ideprobe/SoraPane.java) 在定位时避开代理对及 CRLF 中间，范围替换发现无效边界就拒绝。工作台仍调用原来的搜索、成员候选、导航和文件保存路径。缩略图按 [SoraViewport](../../legacy/app/src/soraProbe/java/com/nekolaska/ideprobe/SoraViewport.java) 的实际滚动偏移和布局行定位。
- Sora 使用工作台底色、文本色、光标色、代码字体、折行、空白和 Tab 宽度设置。已接入[词表补全](#sora-词表补全)和[选区操作与类名提示](#sora-选区与块注释)。见[工作台验证](./HOME_VALIDATION.md#2026-12-14-sora-工作台试验)。

#### Sora 语言功能

[WorkbenchLanguage](../../ide/sora/src/main/java/com/nekolaska/ideprobe/WorkbenchLanguage.java) 跟随打开、重绑和关闭文件切换路径。每个控件用一个后台线程处理内存快照。输入后约 100 ms 开始高亮，再等 300 ms 发起语法检查。编辑、换文件和释放控件会作废旧任务。回传时核对请求代次、正文对象和文档版本。超过 20,000 行时停用这三项分析。

- **高亮**按[文件后缀](#sora-常见文件语法)选择扫描器。`.lua` 和 `.aly` 沿用原有高亮。[LuaHighlight](../../ide/editor/src/main/java/com/nekolaska/editor/LuaHighlight.kt) 单独识别字符串和注释，普通代码复用 LuaLexer。支持未闭合文本及 LuaJ++ 扩展。[LuaStyles](../../ide/sora/src/main/java/com/nekolaska/ideprobe/LuaStyles.java) 按 UTF-16 位置映射到各行，最多 524,288 个 UTF-16 单元、40,000 个着色词元。调用形态的着色不参与符号解析。
- **语法检查**支持 `.lua` 和 [`.json`](#sora-常见文件语法)，含 BOM 最多 128 KiB UTF-8。[LuaSyntax](../../ide/editor/src/main/java/com/nekolaska/editor/LuaSyntax.kt) 在独立 Globals 中只编译文本，不加载项目模块或执行代码。点按红色波浪线即可在 Sora 自带浮窗查看行号与错误消息。见[报错点提示](#sora-报错点提示)。「代码」菜单手动检查复用当前结果。超限、二进制或检查不可用时不报通过。[跨文件调用检查](#模块成员补全与调用检查)也通过同一浮窗展示缺失的成员。
- **变量引用高亮**　在 Sora 的 `.lua` 文件中点按局部名称或选中完整名称时，按当前文件的声明位置标记该变量及引用。覆盖参数、局部函数和闭包捕获。同名内层变量、字段、普通表键、全局名称、字符串与注释不参与。移动光标时按声明位置查找当前修订的样式范围，仅修改新旧变量引用涉及的行。同一绑定内移动不改样式，正文变化后重建索引。以作用域分析成功为前提，大文件和不完整语法可降级为普通配色。
- **格式化**　Sora 的 `.lua` 文件无选区时调整全文，有选区时仅调整覆盖行，选区末端落在下一行行首则排除该行。[LuaFormat](../../ide/editor/src/main/java/com/nekolaska/editor/LuaFormat.kt) 使用整份代码确定缩进，按 Tab 宽度写入 1 至 16 个空格，并补齐常用运算符、逗号与分号处缺少的空格。保留已有的行内对齐、字符串、注释、空行及换行符。输入输出各限 128 KiB。格式化前后均检查语法并核对词元，未通过时保留原文。回写前检查文档版本、选区、光标、组合输入和缩进宽度，只替换首尾差异之间的范围，重映射选区并可一次撤销。

#### Sora 变量配色与回车缩进

- 工作台的 Lua 文件先做词法高亮，再读取完整树的名称绑定，无法绑定时由 [LuaScopeIndex](../../ide/editor/src/main/java/com/nekolaska/editor/LuaScopeIndex.kt) 提供可判断的变量角色。「设置 → 编辑器」里的 Global、Local、Upval 分别控制全局名、局部名和闭包捕获的外层名。未自定义时使用浅色或深色默认值。普通代码块不产生捕获，参数和局部变量按声明生效范围着色，赋新值不会让局部变量变成全局变量。
- 只在两个扫描器的 UTF-16 区间完全一致时给普通名称上色。调用形态保留函数色。点号和冒号后的成员、表内具名键和标签不套用变量色。遇到局部 `_ENV` 时不猜测未绑定名称的来源。只看当前缓冲区，不读取模块。作用域着色限 131,072 个 UTF-16 单元、12,000 个词元。不配对或不支持的结构回退到基础高亮。`.aly` 保留原词法色。颜色不能证明值的类型或模块身份。
- [WorkbenchIndent](../../ide/sora/src/main/java/com/nekolaska/ideprobe/WorkbenchIndent.java) 在 Sora 自带的当前行缩进基础上，识别 Lua 与布局的常见块头、函数头和开括号，也处理 JSON、JSONC 和 C 类源码的开括号。按 Tab 宽度额外插入一级空格。切分行时右侧有非空白字符，或当前行超过 1,024 个 UTF-16 单元时不增加。只在控件已决定插入换行时计算，不改输入法正在处理的词。复用行首高亮识别跨行注释和字符串，不扫描前文。尚无高亮或高亮未更新时，跨行上下文可能遗漏。不补结束符，也不会改动前面的行。

#### Sora 常见文件语法

[FileHighlight](../../ide/sora/src/main/java/com/nekolaska/ideprobe/FileHighlight.java) 根据文件名最后一个后缀选择高亮，忽略后缀大小写。换文件时清除旧样式和报错点。只读当前缓冲区，沿用 Lua 的行数、长度和词元上限。取消或超出预算时丢弃整份着色结果。未知格式、纯文本和日志无需创建高亮快照。

| 工作台内打开的文件 | 识别范围 |
|---|---|
| `json jsonc` | 键名、字符串、十进制数、布尔值和 null，仅 JSONC 着色注释 |
| `properties toml ini cfg yaml yml` | 常用键值、节名、标量和注释，按行处理，支持 properties 的值续行 |
| `xml html htm` | 标签、属性、注释、CDATA、声明和正文实体。不展开实体或加载链接，HTML 不解析内嵌脚本和样式 |
| `md markdown` | 井号标题、列表、引用标记、围栏和行内代码、链接目标 |
| `java kt kts gradle groovy js ts c h cpp hpp css` | 按语言选择关键词、字符串、数字、注释和调用名。支持 Kotlin 嵌套注释和 CSS 属性、色值 |
| `sh bat` | 常见关键字、变量、引号和注释 |

除 Lua 外，只有标准 JSON 支持语法检查。[JsonSyntax](../../runtime/host/src/android/java/com/nekolaska/config/JsonSyntax.java) 检查一份完整 JSON 值，允许起始 BOM，拒绝注释、尾逗号、无效转义及多余内容。最多嵌套 64 层。首错按 UTF-16 标出具体字符，缺少结尾时尽量标在最后一个可见字符。空白文件没有可点的字符，仍可用「代码」菜单查看错误。菜单与浮窗共用同一修订的[检查结果](../../ide/sora/src/main/java/com/nekolaska/ideprobe/WorkbenchCheck.java)。JSONC 不套用严格 JSON 检查。

这些词法提示不解析嵌入语言、模板插值、复杂脚本或完整多行配置语法。额外源码后缀只在试验工作台的[文件列表](../../legacy/app/src/main/assets/activities/main/FileBrowserEntries.lua)内接入，仍由 EditorUtil 读取和保存。SVG 点按仍走图片预览。块注释按[语言类型](#sora-选区与块注释)切换。

Sora 原生输入立即作废旧修订。搜索关闭时，250 ms 定时器只通知缩略图，在候选前缀匹配或需要快照时才通过 Lua 读取全文。打开搜索、显式编辑、保存和导航仍读取实际正文。这个优化不取消高亮线程所需的独立快照。见[第二批记录](./HOME_VALIDATION.md#2026-12-14-sora-常见文件与长文输入)。

#### Sora 报错点提示

在 Sora 工作台点按波浪线，控件会在代码旁显示诊断详情。编辑、换文件或点到别处后收起。[LuaDiagnostics](../../ide/sora/src/main/java/com/nekolaska/ideprobe/LuaDiagnostics.java) 把行号、严重级别和编译器消息写入 `DiagnosticRegion.detail`，由 Sora 0.24.7 的 `EditorDiagnosticTooltipWindow` 展示。Sora 不再轮询底部错误条。原有 250 ms 定时器继续处理编辑通知、查找和候选。切回 LuaEditor 仍可用原错误条。

**[定位与列表](./HOME_VALIDATION.md#2026-12-15-lua-语法诊断与问题列表)**　「代码 → 检查错误」按位置列出当前文件已发布的诊断。点选条目可以跳到原文，换文件或修改正文后旧列表失效。语法错误可查看编译器原文。列表显示的行列从 1 开始，内部位置按 UTF-16 计。当前版本不扫描工程内其他文件。

**多处语法错误**　LuaJ++ 编译失败后，[LuaDiagnosticEngine](../../ide/editor/src/main/java/com/nekolaska/editor/LuaDiagnosticEngine.kt) 从 AST 解析器读取失败位置、期望词元和对应的起始符号。能定位时只标记相应位置，包括括号、缺少 end 的块头、漏逗号的字段或实参、缺少名称或表达式的位置，以及未闭合字符串或长注释的起始标记。LuaJ++ 允许省略的 then 和 do 不作错误处理。遇到未覆盖的语法仍可读取首条编译器消息。没有精确结果时沿用[整行标记或文件尾锚点](./HOME_VALIDATION.md#2026-12-14-sora-报错点提示)。

**修复边界**　单次最多报告 8 处语法问题，诊断重试累计最多处理 48,000 个词元，单份不超过 12,000 个词元。诊断使用独立副本，不把虚拟词元传给名称绑定、补全或格式化。仅当整组插入建议位置互不冲突，且修正后的真实文本同时通过 LuaJ++ 编译和完整 AST 解析时，才提供补右括号、逗号或 end 的操作。点按只修改所选一处并重新分析，不会自动补写变量名、赋值或字符串内容。单次编辑再校验文档身份、版本和分析代次。语法通过后才检查未使用变量等语义问题。

**模块调用错误**由「代码 → 查找未导出的模块函数」按需产生。保留[原结果列表与返回历史](#模块成员补全与调用检查)。例如清单模块的 `Tasks.loda()` 只在 `loda` 下画线，点击显示缺失的函数和模块相对路径。与当前文件诊断合并展示。没有触发检查时不扫描模块。

[DefinitionNavigation](../../legacy/app/src/main/assets/mods/editor/DefinitionNavigation.lua) 发布前在后台按导入名复核涉及问题的模块路径和版本，点列表项后再次检查目标。文件修订、控件或选区变化会取消待显示的结果。编辑、切文件、退到后台或重新检查会清除旧模块标记。停留时不持续监视外部改写。最多标记 64 处，只对 20,000 行且 524,288 个 UTF-16 单元以内的缓冲添加模块波浪线。部分检查仅标出已确认的错误，未知导出不推断。

#### Sora 选区与块注释

长按选中 `TextView` 等类名，编辑区下方提供匹配项，避免拖选中途代码下移。Lua、布局、代码和脚本源码中的 ASCII 标识符按代码边界选中。例如长按 `Tasks.load` 的 `load` 不包含前面的模块名。点全名可以复制导入代码或查看 API。拖动选区时等待约 100 ms 再查询，仅处理不超过 128 个 UTF-16 单元的 ASCII 简单类名，支持 `_` 和 `$`。查询返回和执行菜单动作前，核对控件、文件绑定、正文修订、选区位置和内容。取消选区、换文件或移动到同名文本后旧提示失效。组合输入期间暂停。

- [SoraPane](../../legacy/app/src/soraProbe/java/com/nekolaska/ideprobe/SoraPane.java) 监听选区变化，保留控件自带的复制、粘贴等操作，按「选中操作栏显示多行注释」设置追加块注释按钮。[EditorSelection](../../legacy/app/src/main/assets/mods/editor/EditorSelection.lua) 和 [SelectMain](../../legacy/app/src/main/assets/mods/PreSelection/SelectMain.lua) 共用已有类名数据。原生按钮依赖 0.24.7 的菜单布局，无法识别时仍可走「代码 → 多行注释」。
- Sora 通过 [EditorAdapter](../../legacy/app/src/main/assets/mods/editor/EditorAdapter.lua) 一次替换并恢复选区方向。再次切换可去掉完整外层注释。若正文含长括号结束符，自动选用不冲突的等号层级。没有选区时「代码」菜单处理当前行，保留 CRLF。撤销一次还原。见[本批验证](./HOME_VALIDATION.md#2026-12-14-sora-选区与模块诊断)。
- Sora 按后缀选择块注释。`.lua` 和 `.aly` 保留长括号。C/C++、Java、Kotlin、Gradle、Groovy、JS/TS、CSS 和 JSONC 使用 `/*…*/`，标记文件及 Markdown 用 `<!--…-->`。仅剥离一个完整包裹，内部冲突、相邻注释或可能跨边界闭合时拒绝修改。严格 JSON、Shell、配置文件和未识别类型隐藏此按钮，菜单调用也不会插入 Lua 注释。该操作只检查选中文本，不解析选区所在的嵌套语言或上下文。
- 打开手机文件抽屉时，收起选区浮栏和诊断提示，保留正文选区。切换控件时移除旧的抽屉监听。

#### Sora 词表补全

在工作台试验包的 `.lua` 文件里输入 `ret`、`TextVi` 或 `math.ra`，候选在光标附近纵向排列，点击或键盘确认才替换当前前缀。词表与[工程成员](#模块成员补全与调用检查)共用[补全浮窗](#sora-光标浮窗)。工程模块优先，例如 `Tasks.lo` 可选择 `load`。没有工程候选时，内置包还要经过接收者检查，同名局部变量、动态写入、别名或环境不明时跳过。已有调用括号时不重复补括号。

- [EditorCompletion](../../legacy/app/src/main/assets/mods/editor/EditorCompletion.lua) 后台复用 LanguageLua 的关键字和名称、工作台回调、Android 类名、LuaActivity 方法及内置包列表。每个 Sora 控件独立构建 [LuaVocabulary](../../legacy/app/src/main/java/com/nekolaska/editor/LuaVocabulary.kt)，发布后只读。不复制 TextWarrior 当前缓冲的用户词，不把工程符号放进词表。最多收录 65,536 个名称、64 个包，每包最多 2,048 项。
- 词表由短文本插入触发。裸词前缀为 2 至 80 个字符，已知包名后的 `.` 或 `:` 可接空前缀。包名区分大小写，候选优先匹配所输入的大小写，再补充忽略大小写的结果。全局词最多 256 项，指定包内最多 2,048 项。只补 ASCII 名称。超出 524,288 个 UTF-16 单元或 40,000 个词元时跳过，注释、字符串、词中和无法分词的文本不出词表候选。
- 接入硬件键盘时，工作台仍保留文本输入连接，显式点按编辑区可能调起软键盘。组合输入、非空选区、查找栏打开或失焦时暂停候选。若输入法持续为整词加下划线，应用候选要等到组合结束才出现。换文件、换控件、移动光标和修改正文会使旧请求失效。替换前复核会话、修订、正文、前缀和光标，沿用一次范围替换并通知输入法。载入正文、撤销重做、格式化和候选自身的替换不触发新词表请求。见[验证范围](./HOME_VALIDATION.md#2026-12-14-sora-词表补全)。

#### Sora 光标浮窗

[SymbolBar](../../legacy/app/src/main/assets/activities/main/SymbolBar.lua) 把候选转为显示行，保留原始编辑数据。[CompletionPopup](../../ide/sora/src/main/java/com/nekolaska/ideprobe/CompletionPopup.java) 基于 Sora 的 `EditorPopupWindow`，在光标下方或上方显示可滚动列表，复用可见行，浮窗高度不限制可选总数。按可见编辑区和软键盘边界调整，滚动和折行时重算位置。LuaEditor 仍用原有工程成员栏。

- 点选或用上下键、Enter、Tab 确认。Esc 关闭。字段、方法、模块成员和词表用不同标记。窗口只回传行号，仍由 EditorCompletion 复核正文和工程版本。参数行只读，用颜色和粗体标出当前类型，不截获 Enter 或 Tab。
- 选区菜单、点按报错点、组合输入、失焦、切文件和抽屉打开时让出编辑区。关闭后同一次查询不重复打开。长签名可换行，多个重载在同一窗口分行展示。见[设备取样](./HOME_VALIDATION.md#2026-12-14-sora-光标浮窗)。

#### Sora Java 类名与导入路径

[LuaVocabulary](../../legacy/app/src/main/java/com/nekolaska/editor/LuaVocabulary.kt) 复用 `ClassesNames.top_classes`，在工作台的光标浮窗中用 C 标识完整类名。输入 `import "android.widget.Te"`、`luajava.bindClass("java.io.F")` 或可确认的限定名即可查询。显式导入可输入简名，同名类按完整路径区分。工程成员和已解析的 Java 成员优先。

[LuaClassPath](../../ide/editor/src/main/java/com/nekolaska/editor/LuaClassPath.kt) 只在分析副本补齐引号，排除普通字符串、注释、拼接及被遮蔽的接收者。正文上限 128 Ki 个 UTF-16 单元、12,000 个词元，路径前缀最多 256 个字符，显示最多 256 项。选择时只替换类名，保留引号和括号，一次撤销。接受后相同修订和光标位置不重开更长前缀的候选。[验证记录](./HOME_VALIDATION.md#2026-12-14-导入路径与联合构建)。

#### Sora Java 成员与参数提示

候选和参数签名通过[光标浮窗](#sora-光标浮窗)显示。[报错点浮窗](#sora-报错点提示)只显示诊断。

在工作台试验包的 `.lua` 编辑页，光标移到 `File.pathSep`、`f.getNa` 末尾或 `f.compareTo(这里)` 的参数位置即可查看候选。工程模块优先，其次是 Java，最后是原有词表。Java 候选不要求属于某个工程。手动移动光标也可查看，输入法组合期间暂停。

```lua
local File = luajava.bindClass "java.io.File"
local f = File("notes.txt")
local separator = File.pathSeparator
local name = f.getName()
local order = f.compareTo(File("draft.txt"))
```

- [LuaJavaReceiver](../../ide/editor/src/main/java/com/nekolaska/editor/LuaJavaReceiver.kt) 只分析当前缓冲区。支持显式 `import "java.io.File"`、`import F "java.io.File"`、单个局部变量接收字面量 `bindClass` 或 `luajava.bindClass`、直接构造或 `luajava.newInstance` 得到的实例，以及宿主 `activity` 和 `this`。未知来源、动态类名、变量重赋值、局部遮蔽、同名重复导入和环境不明时不推断原类型。不按短类名或通配导入猜测类，不分析工程 DEX。
- 对已知接收者，最多再追踪两次公开字段或方法的声明类型，可经过单一局部变量。例如 `local dm = activity.getResources().getDisplayMetrics()` 之后输入 `dm.widthP`。方法按实参数量筛选，只有剩余签名的返回类型一致才继续。遇到动态索引、数组、基本类型、可能转换为 Lua 值的常用包装类和字符串、`Object` 或 `Class` 时停止。结果不保证对象非空，也不推断运行时子类。
- [JavaCatalog](../../ide/editor/src/main/java/com/nekolaska/editor/JavaCatalog.kt) 通过宿主类加载器读取公开签名，禁止初始化目标类，不读字段值、不调用目标方法、不执行工程。范围为 `java`、`javax`、`android`、`androidx`、`org.json`、`com.google.android.material` 下可见的类及 `com.androlua.LuaActivity`。一次最多缓存 32 个类名，单类公开字段、方法及构造器总数超过 4,096 时略过。实际可见成员依赖宿主和系统版本。
- [LuaJavaCompletion](../../legacy/app/src/main/java/com/nekolaska/editor/LuaJavaCompletion.kt) 区分类的静态成员和对象的实例成员。字段显示类型，方法显示参数类型和返回类型。点击方法补括号，有参数时光标落在括号内，已有括号则只补名称。进入方法或构造器调用后切换为只读签名，按逗号位置强调当前参数，跳过嵌套调用、闭合表和字符串内的逗号。`luajava.newInstance` 的字面量类名不计入构造器参数。类型使用擦除后的简单名，重载分列，不承诺精确选中重载或恢复形参名。
- Sora 在正文或光标变化后合并请求，延迟 65 ms 触发，保留 250 ms 定时回退。相同绑定、修订、位置和提示前缀共用请求，回写前再检查版本。光标前 96 个 UTF-16 单元用于预筛，长调用可能没有提示。Java 分析上限为 131,072 个 UTF-16 单元、12,000 个词元，单类反射预算为 4,096 个成员。按前缀筛选后优先显示完整名称和大小写匹配的成员，空前缀时将 Object 通用方法排在后面。文件末尾缺失的调用右括号最多在分析副本补 8 个。切回 LuaEditor 后关闭这条 Java 提示路径。见[验证记录](./HOME_VALIDATION.md#2026-12-14-sora-java-成员与参数提示)。

### 左右方向键与选区

TextWarrior 默认按 UTF-16 码元移动。主编辑区的 `EnhancedLuaEditor.onKeyDown` 在左右方向键处理前检查未选中时的起点，处理后沿移动方向将落在代理对中间的光标移到边界。Shift 选区沿用原生锚点。[Utf16Caret](../../legacy/app/src/main/java/com/androlua/Utf16Caret.java) 只检查相邻两个码元，不扫描整份正文。范围限于硬件左右键及相应的按键事件，不含触摸拖选、组合输入或完整字素簇。见[设备对照](./HOME_VALIDATION.md#2026-12-14-左右方向键与代理对)。

## 页面与模块

| 模块 | 职责 |
|------|------|
| `main.lua` → `activities/home/HomeActivity.lua` | 启动首页、权限恢复、命名页面宿主 |
| `res/layout/home_layout.lua` | 四个目的地、颜色、原生壳接线 |
| `legacy/app/src/main/java/com/nekolaska/home/HomePages.kt` | 稳定页面键、item ID 与宽度策略 |
| `legacy/app/src/main/java/com/nekolaska/home/HomeShellView.kt` | 单个 ViewPager2、底栏/导航轨、可见页刷新合并 |
| `legacy/app/src/main/java/com/nekolaska/home/HomePageFragment.kt` | arguments 页面标识、视图重建与延后滚动恢复 |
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

### 控件适配与正文快照

`EditorUtil.adapter()` 按当前控件实例复用适配器。文件身份、修订和跨标签光标仍由 `EditorSession` 持有，磁盘版本、冲突保护与草稿由 `EditorUtil` 处理。加载文件和恢复草稿时由调用方确认绑定后观察正文，避免把新文件内容记入旧文件的修订。

- 快照带绑定、已观察的正文修订、未保存正文、活动光标和有序选区。偏移以 UTF-16 计，从 0 开始，选区右端不包含在内。写入选区时换算为原控件的起点与长度，恢复位置限制在当前文档内。光标或选区变化本身不增加修订。
- 定义、引用和调用检查在异步返回时还要求控件、活动光标和选区两端未变。即使活动端没动，仅拖动选区另一端也会取消旧跳转。历史仍只保存根目录、路径和偏移。成员补全先读光标前至多 96 个 UTF-16 单元，超过 512 Ki 单元不取样。
- 查找替换和成员插入共用带绑定检查的原生批量编辑。替换、格式化、撤销和重做后同步修订、清洁状态和缩略图。

### 输入变更与缩略图

`EnhancedLuaEditor.setEdited(true)` 在保留原控件行为的同时通知适配器。TextWarrior 自己的补全监听不变。直接输入、删除、粘贴和输入法组合替换触发该通知时，`EditorSession.invalidateBuffer()` 立即推进修订。即使用户在下一次读取前撤回输入，旧的异步结果也会失效。修订用于判断请求是否过期，不代表按键数或撤销次数。磁盘冲突仍比较保存基线和文件版本。

原生回调只标记变更，不在输入法处理期间复制正文。沿用 250 毫秒检查周期合并刷新，成员补全和查找可复用这一轮的正文。没有待处理输入时，不因控件一直处于未保存状态而重复读取全文。连续输入时缩略图推迟 320 毫秒更新。切文件清除未消费的刷新，控件重绑或页面销毁时解除监听。直接绕过控件修改文档且不调用 `setEdited(true)` 的代码仍需主动同步正文。

[MinimapViewport](../../legacy/app/src/main/java/com/androlua/MinimapViewport.java) 按从零起算的逻辑行描述可见范围，两端都包含在内。[TextWarriorViewport](../../legacy/app/src/main/java/com/androlua/TextWarriorViewport.java) 用可见首行、末行和中间显示行各自的偏移映射到源码，处理自动折行和部分可见行。拖动缩略图时按显示行中心插值并限制纵向滚动，保留横向位置。`LuaCodeMinimapView.attachToEditor` 保留，其他控件可经 `attachViewport` 接入同一套绘制与拖动逻辑。滚动更新无需复制全文，解除绑定后丢弃旧解析结果。

### 定义跳转与返回

「代码 → 跳转到定义」使用当前打开文件所属的工程，和文件面板浏览到的目录无关。光标在 `require "app.tasks"` 的模块名或已绑定的 `Tasks` 上时打开模块开头，在 `Tasks.load()` 的 `load` 上时定位导出的函数。「返回上一位置」恢复原文件和 UTF-16 光标，和系统返回、撤销、持久化的工作区位置分别处理。

- [MainActivity.lua](../../legacy/app/src/main/assets/activities/main/MainActivity.lua) 注册菜单，`activities/main/Actions.lua` 读取编辑器正文和光标，交给 [DefinitionNavigation.lua](../../legacy/app/src/main/assets/mods/editor/DefinitionNavigation.lua)。每次请求记录绑定、修订、项目根、光标和请求序号。切换标签后再切回、正文或光标变化、新请求及页面销毁都会使旧结果失效。成功跳转最多保留 32 个位置，不持久化正文；返回时保存失败保留记录，目标丢失移除失效项。
- [LuaDefinitions.kt](../../ide/editor/src/main/java/com/nekolaska/editor/LuaDefinitions.kt) 在后台复用 `LayoutSource.sourceTokens`，只读字面量和标识符，不执行工程代码。当前缓冲最多 512 Ki 个 UTF-16 单元，模块文件最多 512 KiB，词法扫描上限 40,000 个 token。查询当前文件目录和工程根下的 `.lua`，只接受唯一的工程内正常文件，拒绝符号链接和越界路径。跨文件先取 `FileMutationEngine.inspect` 的版本，再由 `EditorUtil.load` 校验目标、保存原缓冲并切换；同文件直接移动光标。
- [LuaChunk.kt](../../ide/editor/src/main/java/com/nekolaska/editor/LuaChunk.kt) 统一检查[声明作用域](#局部变量与遮蔽)、成员写入和模块返回。`local M = {}` 后的 `function M.f()`、`function M:f()`、`M.f = function()` 以成员名为落点，末尾需 `return M`。若顶层有唯一的 `local function read()`，`M.load = read` 或 `return { load = read }` 会定位到 `read` 的声明，公开名可与函数名不同。
- 直接返回表支持[匿名函数导出](#直接返回表中的匿名函数)，只接受可确定的具名字段。遇到表别名、动态键、重复写入、条件导出或可能的遮蔽时宁可不跳。该检查不做完整的作用域和运行时数据流分析。重命名后不自动映射旧历史。入口只在 IDE 使用，Standard 应排除 `com.nekolaska.editor`。

桌面测试：[LuaDefinitionsTest.kt](../../legacy/app/src/test/java/com/nekolaska/editor/LuaDefinitionsTest.kt)、[TestDefinitionNavigation.lua](../../tests/TestDefinitionNavigation.lua)、[TestEditorSession.lua](../../tests/TestEditorSession.lua)。设备证据见[早期光标取样](./HOME_VALIDATION.md#2026-12-12-编辑器与临时目录)和[完整 Debug 包验收](./HOME_VALIDATION.md#2026-12-13-编辑器完整-debug-包)。后者直接验证包内定义、引用、成员补全、调用检查和连续返回。

### 局部变量与遮蔽

[光标处的变量分析](./IDE_DEPENDENCIES.md#光标处的变量分析)区分已有的声明绑定、Java 接收者追踪和后续的控制流推断。

定义跳转、引用、补全和调用检查共用 [LuaScopes.kt](../../ide/editor/src/main/java/com/nekolaska/editor/LuaScopes.kt)。它将每个名字关联到生效的局部声明。以下三次调用中，第一处和第三处指向导入模块，第二处使用块内的新变量。

```lua
local Tasks = require "app.tasks"
do
  local Tasks = Tasks.load()
  Tasks.load()
end
Tasks.load()
```

- 普通局部变量从初始化表达式列表结束后生效，`local function` 支持递归。函数参数只在函数体内生效，`for` 的变量只在循环体内生效。各个 `if` 分支互不继承局部声明。`repeat` 的局部变量延续到 `until` 条件末尾。也处理 `try`、`catch(e)`、`finally` 和显式类导入别名。
- 闭包改写外层模块、把模块表传给别的变量、相同路径的另一个导入动态写入，都可能使整份文件对该模块的读取失效。冒号方法中的隐式 `self` 可能改写接收者，仅据此不推断调用对象。局部 `require` 或 `_ENV` 生效时不认定新的模块导入。
- 使用有界的括号和块配对，嵌套最多 128 层。未配对的正文、无法识别边界的简写等会跳过分析。编辑中的不完整语句可能暂时没有候选。未覆盖完整 LuaJ++ 方言或运行时别名。正反例见 [LuaScopeTest.kt](../../legacy/app/src/test/java/com/nekolaska/editor/LuaScopeTest.kt)。

#### 问号条件语句

`?` 在语句开头引出一条条件语句。每支只取一条语句，第二支可省略。要写多条语句或把局部声明限制在分支内，可以用 `do … end`。编辑器按仓库编译器的作用域查找引用，不预测运行时走哪一支。

```lua
local Tasks = require "app.tasks"
?Tasks.load() do
  local Tasks = preview
  Tasks.show()
end ` do
  Tasks.load()
end
Tasks.load()
```

- 示例中三处 `load` 都引用导入模块。第一支里的 `Tasks.show()` 属于局部表。第一支直接声明的局部变量也只在这一支有效。第二支直接写 `local Tasks = …` 则会遮蔽所在块后面的同名变量。此时既不能跳回旧模块，也不能把条件初始化当成确定的新导入。
- 反引号和 `else` 都能分隔两支。普通调用后紧跟的 `else` 归最近尚未配对的 `?`。如果 `else` 属于外层 `if`，可在调用后写分号。显式 `return`、条件表达式和返回值形式的 lambda 都会消耗自己的尾部分号。把整个表达式包在括号内再写分号，可让分号留在外层。
- 直接调用、简单赋值、局部声明、成对的块和嵌套条件语句都有测试。两支中的 `return` 属于所在函数或模块。可能提前返回、改写导出或通过捕获的变量写入模块时，继续保守处理。多目标赋值、缺失语句和无法配对的输入可能使文件跳过分析。见 [LuaQuestionStatementTest.kt](../../legacy/app/src/test/java/com/nekolaska/editor/LuaQuestionStatementTest.kt)。

#### 条件表达式

LuaJ++ 可以用 `if` 或前缀 `?` 给局部变量选值，两支用 `else` 或反引号分隔。下例初始化器中的三处 `Tasks.load()` 都引用外层模块。初始化结束后，同名局部变量生效，编辑器不会为 `Tasks.preview()` 推断模块成员。

```lua
local Tasks = require "app.tasks"
do
  local Tasks = if Tasks.load()
    Tasks.load()
  else ?fallback Tasks.load() ` preview
  Tasks.preview()
end
Tasks.load()
```

- 定义、引用、补全与调用检查都会看两支。分支可返回逗号分隔的多个值。要把后面的参数留给外层调用，可以用括号包住整个条件表达式。普通 `if … then … else … end` 仍按语句块处理。
- 只识别能确定起点、分隔符和两侧值的表达式。省略分支、中缀问号以及无法配对的表达式会保守跳过。由条件选择的模块或函数不作为唯一的静态绑定。任一分支的闭包可能改写模块时，仍会排除不可靠的引用。正反例见 [LuaConditionalScopeTest.kt](../../legacy/app/src/test/java/com/nekolaska/editor/LuaConditionalScopeTest.kt)。

#### switch 与 when 分支

定义跳转、查找引用、成员补全和调用检查按分支区分同名变量。下例第一个分支里的 `Tasks` 只在该分支内有效。下一条 `case` 从匹配值开始就能再次使用导入模块，`default` 也一样。

```lua
local Tasks = require "app.tasks"
switch mode
  case 1
    local Tasks = preview
    Tasks.load()
  case 2, Tasks.load()
    show(Tasks.load())
  default
    show(Tasks.load())
end
```

- 可省略 `default`。支持 `switch mode do`、`case 1, 2 then` 和嵌套分支。匹配值列表中的逗号分隔读取，分支体内的多目标赋值仍按可能写入处理。`case Tasks:load()` 中的冒号引出方法调用。分支标签末尾不加冒号。
- `local Tasks = when … end` 在整个初始化表达式结束后才绑定新变量。`when` 里的 `return` 给表达式提供值，顶层 `switch` 里的 `return` 则可能让模块提前返回。后一种情况下不推断唯一导出。也不会将分支里的条件写入当作固定导出。
- 孤立的 `case`、重复或非末尾的 `default`、缺失的分支值或无法配对的块可能使文件跳过分析。静态分析不执行分支条件，也不预测实际走哪个分支。正反例见 [LuaBranchScopeTest.kt](../../legacy/app/src/test/java/com/nekolaska/editor/LuaBranchScopeTest.kt)。

#### LuaJ++ 简写

以下代码中，只有循环头和最后一行的 `load` 属于导入模块。函数参数和循环变量各自遮蔽了同名导入。

```lua
local Tasks = require "app.tasks"
local preview(Tasks)
  Tasks.load()
end
for Tasks : Tasks.load()
  Tasks.load()
end
Tasks.load()
```

- `local preview(Tasks) … end` 的函数名在外层声明，函数体中可递归调用。`preview(items)` 是普通调用。模块通过 `M.load = preview` 或 `return { load = preview }` 导出时，跳转到简写函数的声明。
- 数值 `for`、遍历和 `while` 可以省略 `do`。遍历可写成 `for k,v in pairs(t)`、`for k,v pairs(t)` 或 `for k,v : t`。循环头按完整表达式确定边界，跨行、括号内的回调和循环体内另起的 `do … end` 各自处理。
- `for item : Tasks:load()` 中第一个冒号分隔变量和迭代器，第二个用于方法调用。点选补全、跳转和查引用使用相同的判断。测试见 [LuaShorthandScopeTest.kt](../../legacy/app/src/test/java/com/nekolaska/editor/LuaShorthandScopeTest.kt)。

#### Lambda 参数与返回值

编辑器识别 `lambda` 及反斜杠简写。参数可以加括号，空参数写作 `()`。下例中，`a` 的两个调用都使用参数，`b` 只有第一个调用使用参数，`c` 直接读取外层模块。

```lua
local Tasks = require "app.tasks"
local a = lambda Tasks -> Tasks.load() or Tasks.load()
local b = lambda Tasks => Tasks.load() or Tasks.load()
local c = \() -> Tasks.load()
```

- `->` 和参数后的 `:` 接返回表达式列表，未加括号时逗号也可以属于函数体。`pass(lambda T -> T.one(), T.two())` 的两个调用都在函数里。将第一个实参写成 `(lambda T -> T.one())` 后，第二个调用才使用外层的 `T`。`lambda row: Tasks:load(row)` 的第二个冒号是方法调用。
- `=>` 接单条语句。直接调用后的 `or` 属于外层表达式，赋值右侧或 `return` 后的 `or` 仍在函数内。支持直接调用、简单赋值、带值返回和配对的 `do`、`if` 块。多目标赋值、空函数体及其他未能确定范围的形式保守跳过。
- 直接绑定的局部 lambda 可跳到声明。`M.load = lambda x -> x` 定位到公开名，`local read = lambda x -> x` 再通过 `M.load = read` 或 `return { load = read }` 导出时定位到 `read`。若绑定值还取决于外层逻辑运算，则不认定为直接函数。捕获模块后的写入仍会影响外层读取。测试见 [LuaLambdaScopeTest.kt](../../legacy/app/src/test/java/com/nekolaska/editor/LuaLambdaScopeTest.kt)。

#### 直接返回表中的匿名函数

```lua
local function read() return 2 end
return {
  save = read,
  load = function(item)
    return function() return item end
  end,
}
```

跳转到 `Tasks.load()` 的定义时落在公开名 `load`，而 `Tasks.save()` 仍落在局部声明 `read`。表字段的逗号和分号都可用。扫描器直接跳到配对的函数末尾，函数里面的返回值、表字段或同名函数不参与模块导出。查引用、补全和调用检查复用同一结果。

重复键只让该键失效，其他已确认的函数仍可补全。含重复键或非函数值时，模块调用检查会标为不完整，不据此推断缺失成员。计算键、条件值、立即调用和缺少配对的函数不作直接导出。证据见[第三批验证](./HOME_VALIDATION.md#2026-12-14-sora-变量配色与匿名导出)。

### 跨文件引用查找

把光标放在 `Tasks.load()` 的 `load` 上，或放在导出端 `function M.load()`、`M.load = read`、`return { load = read }` 和 `return { load = function() end }` 的公开名 `load` 上，选择「代码 → 查找引用」。列表显示工程相对路径、行和列（从 1 开始）。包含当前调用，排除导出声明。选择一项定位到成员名开头，使用「返回上一位置」回到发起查找的位置。打开或取消列表不会保存文件或新增历史。

- [LuaReferences.kt](../../ide/editor/src/main/java/com/nekolaska/editor/LuaReferences.kt) 在后台按唯一模块路径和公开名查找。当前文件用编辑器正文替代磁盘版本，包括尚未保存的导出。其余文件通过 `FileMutationEngine.inspect` 读取。只认局部变量直接绑定的字面量 `require` 和 `.`、`:` 成员读取，允许块内导入和不同文件用不同变量名。不会把别处的同名函数、注释或字符串当成引用。
- `LuaChunk.memberReads` 按声明区分同名变量。重绑定、动态索引、表逃逸或对所查成员的写入都可能排除该文件中较早的读取。运行时修改、间接导入、模块内部自引用和一般局部变量引用未覆盖。结果为空表示在支持的形式中没有命中。
- 沿用单文件和分词上限。除当前缓冲和导出模块外，最多遍历 2,048 个目录项、检查 256 个 Lua 文件、读取 4 MiB，最多列出 128 处。达到限制而漏扫、读取或分词失败时提示查找不完整。扫描不执行工程、不跟随项目内符号链接、不写入索引。
- 点选前后由 `DefinitionNavigation` 核对请求、工程、绑定、修订和光标。后台重查两端的模块路径及磁盘导出版本，跨文件再由 `EditorUtil.load` 保存源缓冲并校验结果文件版本。失败不增加历史。设备条件见[引用查找验收](./HOME_VALIDATION.md#2026-12-13-跨文件引用查找)。

### 模块成员补全与调用检查

在当前工程的 Lua 文件中写下 `local Tasks = require "app.tasks"`。输入 `Tasks.` 后，Sora 在光标附近、LuaEditor 在符号栏上方列出清单模块的 `load` 和 `save`。输入 `Tasks.lo` 可按大小写缩小范围。点选只补齐名称，保留已有括号，撤销一次还原。也支持 `:`。选中文本、打开查找栏、光标在单词中间、注释或字符串内时，不提供工程候选。

- [EditorCompletion.lua](../../legacy/app/src/main/assets/mods/editor/EditorCompletion.lua) 复用 [Init.lua](../../legacy/app/src/main/assets/activities/main/Init.lua) 的 250 ms 检查周期，Sora 另有输入和光标回调。先看光标前至多 96 个 UTF-16 单元。工程查询有成员前缀才取正文，后台同时只处理一个请求，前缀最多 80 个字符，候选上限为 4,096 项。[SymbolBar.lua](../../legacy/app/src/main/assets/activities/main/SymbolBar.lua) 按控件分发候选，工程符号不写入共享词表。
- [LuaModuleResult](../../ide/editor/src/main/java/com/nekolaska/editor/LuaModuleResult.kt) 和 [LuaModuleChain](../../ide/editor/src/main/java/com/nekolaska/editor/LuaModuleChain.kt) 按需跟踪最多四个提供文件。支持局部函数直接转发、`return B.make(x)`、`return require("b").make(x)` 与纯模块 `return require("b")`。每段最多展开四层局部包装函数。末端取所有返回表共有、值类型可确认且非 nil 的字段。冒号只列出各路径均为函数的成员。调用方取未保存正文，提供方读取工程内磁盘快照，点选时从各自导入文件重新解析路径并检查每个版本。遇到循环、重复导入、歧义路径、动态键或可能逃逸的结果时不提示。此传播仅用于补全。
- [LuaMembers.kt](../../legacy/app/src/main/java/com/nekolaska/editor/LuaMembers.kt) 从当前缓冲的直接导入定位唯一文件，复用 `LuaChunk` 的导出表、`LuaDefinitions` 的路径及快照。直接对模块名补全时只包含能定位定义的公开函数。如 `M.load = read` 只出现 `load`。直接列举模块导出时只读一个模块，不遍历工程。光标停留时不持续监视磁盘，点选后重查模块路径和版本，核对编辑器绑定、修订、正文及光标，再用 `EditorUtil.replaceBufferRange` 改动缓冲，不自动保存。
- 「代码 → 查找未导出的模块函数」检查当前缓冲中的直接 `Tasks.load()` 或 `Tasks:load()`，仅报告静态函数导出表中缺少的名称。工作台试验包另在 Sora 的[报错点提示](#sora-报错点提示)中显示。点选按行列定位当前文件的成员名，支持「返回上一位置」。保留原「检查错误」的语法检查。模块找不到、同名多候选、导出表有未知值等情况不报缺失。检查结果区分未发现问题、没有可检查调用和检查不完整。
- 每次检查最多解析 16 个不同导入路径、列出 64 处，候选和诊断的成员名最长 128 个字符。表逃逸、动态键或成员写入可能使整个导入被忽略。一般数据流、间接调用、动态模块、参数与类型匹配均未覆盖。静态缺失不等同于运行失败。

桌面测试见 [LuaMembersTest.kt](../../legacy/app/src/test/java/com/nekolaska/editor/LuaMembersTest.kt)、[TestModuleCompletion.lua](../../tests/TestModuleCompletion.lua)、[TestDefinitionNavigation.lua](../../tests/TestDefinitionNavigation.lua)。[设备验证](./HOME_VALIDATION.md#2026-12-13-模块成员补全与调用检查)单独记录测试宿主与覆盖范围。

### 帮助目录与阅读页

首页「帮助」与编辑器「帮助」共用 `mods/help/DocCatalog.lua` 和 `mods/help/DocList.lua`。目录可按标题、说明、标签或分类搜索，也可按分类筛选；清除关键词不会取消分类筛选。

目录提供中文、英文和日文。点文章后由 `HelpActivity` 打开；Agent 的 `help, "agent"` 直接显示文章，不创建目录。日文界面优先打开有英文版的文章，仅有中文版的文章继续走原文件。阅读页只加载随应用分发的已知文章，支持内部锚点和语言链接；外部 HTTP／HTTPS 链接交给浏览器，读取失败可重试或返回。回到原列表时保留关键词、分类和滚动位置；从编辑器打开帮助不会发出文件跳转请求。给内置 Agent 和外部 MCP 的开发约定以[随包文档索引](../../legacy/app/src/main/assets/res/doc/agent_docs.md)为入口。

## 工程改名与数据保护

`ProjectPersistence` 为顶层工程改名保存单个 durable journal，迁移工作区、会话工程归属、最近打开、Agent 根目录别名和出站 MCP 工程权限，**最后才移动工程目录**。新路径合并原有 MCP 限制，服务器或工具在任一路径禁用就保持禁用；权限写入失败保留旧目录，可从日志重试。原工作区、会话快照及存储文件保留；多文件迁移不宣称事务性。

显式前台重试通过 `ProjectMenu.resumePendingRename()` 检查占用后执行。后台扫描只读 `pendingRename()`；不能在 IO 刷新时擅自继续改名。返回的 `detail` 包含阶段、错误、可重试性与完成状态；最终日志清理失败可能 `ok=false` 但 `completed=true`，不能伪报全部成功。

已知占用的工程先关闭编辑器再改名，避免标签闭包/自动保存写回旧路径。跨 Activity 检查保守阻止可见的活动编辑器，但当前 registry 只公开最新实例，不是完整多窗口/跨进程租约。

Agent 根存储通过别名保留，**不自动改写旧 ChangeSet 内嵌绝对路径、scope 或未定义的子目录哈希桶**。旧文件撤销历史不能承诺在改名后继续重放；日志/备份暂无自动垃圾回收，应在确认恢复前保留。

编辑器文件列表的粘贴、剪切、删除和普通文件／文件夹改名与编辑器保存、Agent 写入共用原生写入锁。改名前保存受影响的活动文件，成功后按新路径恢复标签；正文未变时保留撤销历史。操作按实际结果统计，只关闭已确认移除的源标签。粘贴独占创建目标；剪切在目标副本已存在且核对剩余源内容后才继续删除，失败可在原粘贴目录重试。手动大目录仍可操作，这类操作不进入 Agent 的有限快照历史。

### 工程树和目录视图

工作区按屏幕上的顺序保存同一工程的文件标签。恢复时只读取活动文件的正文，在原位置选中并滚动到该标签。重新展开目录时先显示已有内容，再从父到子复核仍展开的分支。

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

编辑器的日志反馈，以及 API、资源、日志与备份和导入分析的复制确认，用当前页面的 Material Snackbar。复制使用对应完整数据；大文件预览如已截断，按钮明确只复制已展示部分。导入分析先保存当前文件，读取成功后只把正文传给 `LuaLexer`。读取错误不会作为第二个构造参数。零勾选不写剪贴板。详情关闭后再显示页面提示。「关于」里的 QQ 跳转失败直接显示在弹窗内。创建完成立即退出、换色后重建页面时仍用系统 Toast；Lua 服务、vConsole 和未接入页面反馈的日志调用也保留 Toast。

## 验证边界

Lua 套件验证实际模块与宿主替身，JVM 测试覆盖页面身份/宽度策略等纯逻辑；它们不证明 TalkBack 播报、真实 FragmentManager 恢复、滚动流畅度或 Material 视觉效果。当前没有自动草稿，保存失败后的未落盘正文仍在内存，不保证进程死亡后恢复。

性能回归用操作计数而非桌面耗时冒充真机性能：`TestHomeRows` 检查不变快照零绑定/通知及随机区间回放；`TestHomeProjects` 检查不变刷新零额外 View/占位图创建；`TestHomeConversations` 用大量索引行检查局部更新；`TestHomeShell` 检查帮助壳的加载次数不随目录条目数增长。磁盘扫描/索引读取和线性快照比较仍会执行，首次绑定与设置页布局也不是零成本；冷启动的类名预加载尚未在真机定位。本轮没有设备帧时间、内存或提速百分比保证，采样步骤见 [HOME_VALIDATION.md](./HOME_VALIDATION.md)。
