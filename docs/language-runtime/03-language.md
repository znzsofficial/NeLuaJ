# NeLua 语法状态与设计

**原案核对 · 2026-12-22。** 以项目保留的[最初草案逐项对照](#最初需求逐项对照)为基准，统计手机工程里能直接写出的核心形式。每项只计一次，不把编辑器、VM、AOT 与打包覆盖混入一个百分比。

| 口径 | 已有 | 差异 |
| --- | --- | --- |
| 新增 10 项 | 第 1–9 项均有核心写法，第 10 项有库函数 | `apply(button, fn)` 可用；草案的 `button:apply(fn)` 通用扩展未实现。第 3 项可在原生页用 `Task.gather` 组合异步函数任务，`Task.all` 只接收宿主请求 |
| 旧写法 12 项 | 6 项保留，导入改为单类 | 通配导入未开放；其余 5 项用新版写法迁移，继续由 Legacy 兼容旧源码 |
| 首发 11 组 | 每组都有实现入口 | 包含基础控制流、异常清理等重组项；逐项限制见[实现表](#现代语法试验)，交付依据见[完成条件](#每项扩展的完成条件) |

**读法示例**：`local u: User?` 和 `u?.name ?? "访客"` 可组合；`u?.name = value` 尚未开放。`local [x, y] = point` 是局部解构，`local rows: User[] = {}` 是 Lua 列表标注。NeLua 的 `x => x * 2` 可用；工程 `.java` 中的 Lambda 另走 [Java 编译链](16-execution.md#java-源码接入边界)。

[总览](README.md) · [异步任务](04-async.md)

NeLua 直编表达式先取左操作数再求右侧，先确定表接收者再计算下标。若 bump 改写 a，`a + bump()` 仍使用调用前的 a。若 swap 改写 t，`t[swap()]` 仍访问原表。保留的是引用，不复制表内容。旧源码展开路径可能延迟读取局部变量，跨路径移植时用显式局部变量保存原值。

**保留 Lua 的函数、表、多返回和元表语义。** 新能力优先做成库。确实需要语法支持时，每个用途只推荐一种写法。先查当前能力，再看首发目标和后续草案。实现边界以 [APPLICATION 绑定](../../compiler/application/src/main/kotlin/com/nekolaska/compiler/CompilerInput.kt) 和 [类型检查器](../../language/frontend/src/main/kotlin/com/nekolaska/language/ModernTypes.kt) 为准。

## 列表迭代推断

开发版对未遮蔽的内置 `ipairs` 做保守推断。直接传入同构的列表字面量，或传入仅供直接迭代使用且没有逃逸的稳定局部列表时，索引为整数，元素沿用已确认类型。例如：

```lua
type Row = { title: String }
local first: Row = {title = "第一题"}
local second: Row = {title = "第二题"}
local rows = {first, second}
for index, item in ipairs(rows) do
    print(index, item.title)
end
```

若 `ipairs` 被遮蔽或改写，元素异构、列表经别名修改或传给其他调用，分析不承诺元素类型。推断只用于分析和提示，真实调用仍以当前环境为准。同步迭代的执行边界见[后端说明](16-execution.md#同步泛型循环)。

## 原始规划对照

### P0 到 P3 进度

按 A8 后的手机工程能力复核。这里的优先级描述语言能力，IDE 的工作顺序见[开发路线图](../DEVELOPMENT_ROADMAP.md#当前工作顺序)。

| 原优先级 | 已可使用或验证 | 还缺什么 |
| --- | --- | --- |
| P0 · Lua 基础与兼容 | 共享 AST，新版工程默认 NeLua。Legacy 独立封存 | [应用标准库](#应用基础能力复核入口)已补字符串重复、受保护调用及 Lua 表元表操作。旧工程完整迁移尚未验证。三方言切换已退出新版计划 |
| P1 · 现代语法 | 复合赋值、异常与清理、类型标注和结构类型、空安全、默认参数、插值、单类导入别名、结构类型导入导出 | 安全写入和完整跨模块推断尚未实现 |
| P2 · 异步、Lambda 与解构 | 同步和异步箭头、局部解构、`async/await`。原生点击等待文件选择和读取、回到原 View 更新，已通过[两端设备验证](06-validation.md#2026-12-18-原生异步事件) | 即时返回值、绘制和生命周期保持同步。`Task.all` 仅接收 1 至 16 个独立宿主请求；原生页使用 [Task.gather](04-async.md#原生页面的-taskgather) 保留每项多返回值 |
| P3 · 编译 | 保留全 VM，自动部分 AOT 已验证执行生成的 JVM 方法，支持[受守卫的数值特化](16-execution.md#函数级-aot-与直接调用) | 通用泛型、通用联合类型与完整静态编译后置。混合变体仍限内部验证 |

### 最初需求逐项对照

2026-12-18 按用户提供的最初草案复核。设计目标是 **Lua 的轻量、Luau 的类型分析、Kotlin 的 Android 开发体验**。本节保存原意和差异；[首发清单](#现代语法的实施顺序)用于界定版本范围，[发布前检查](07-preview.md#发布前仍需闭环)用于判断能否交付。Git 基线 `d6456cd` 与本次复核时的首发清单均为 11 行，逐行相同。草案的 10 项新增能力与这 11 行分组方式不同，不能相加或换算成发布百分比。

| 最初希望新增的能力 | 当前手机工程能用的写法 | 仍需区分的边界 |
| --- | --- | --- |
| 1. 可选类型 | 局部变量、参数、返回值和 `String?` | 静态检查，可擦除；未标注代码保持动态。普通具名函数用 `local function` 或先声明局部名 |
| 2. 空安全 | `user?.profile?.name ?? fallback`、`obj?.method()` | 只对 nil 回退，保留 false；每层单独保护，不支持安全写入 |
| 3. 原生异步 | `async function`、异步箭头、协程页 `await`、请求组 `Task.all` | [原生 View 的显式异步点击](15-android-pages.md#原生异步事件的验收约定)已通过两端验证；原生页后续支持 [Task.gather 及整组超时](04-async.md#整组超时与主动取消)，设备范围见[分批记录](06-validation.md#b5-前的压缩点核对) |
| 4. 字符串插值 | `$"计算结果：{a + b}"` | 表达式按顺序求值，保留双花括号转义 |
| 5. 简洁 Lambda | `x => x * 2`、`v => do ... end` | 箭头语法可用，绑定 Java 事件仍受返回值和页面线程约束 |
| 6. 解构 | `local {name = username} = user`、`local [x, y] = point`、嵌套模式 | 目前限局部声明、一个右值；已有变量重新解构未支持 |
| 7. 默认参数 | `local function greet(name: String = "Guest")` | 缺参或显式 nil 才取默认值，可引用前序参数 |
| 8. Java 导入别名 | `import "java.util.Date" as JDate` | 模块头部单类导入，使用时需 Java 授权；不接受通配符 |
| 9. 数据结构类型 | `type User = { name: String, age: Int }` | 开放表，可检查必填字段；使用 `export type` 显式公开结构 |
| 10. 作用域函数 | `apply(button, v => v.setText("确定"))`、`also`、`let` | 已提供显式接收者的库函数。草案里的 `Button(activity):apply(...)` 没有通用扩展方法支持 |

早期记录的 8 项统计早于原生异步点击联验。现已验证显式 `async` 的 void 点击事件，立即返回值的回调仍同步。草案示例迁移时，网络使用小写 `http.get` 和配置的端点名，页面与 Worker 均可直接使用 [JSON](../manual/language.md#json-与文本导出)，控件从页面绑定表取得。

**最初列出的 12 项旧写法**：

- 新版保留 6 项：复合赋值、`continue`、`try/catch/finally`、`defer`、`if` 表达式、`when`。
- 导入 1 项改变范围：新版接受单类和别名，草案的 `import "android.widget.*"` 未开放。是否增加通配导入需另评估名称冲突、补全和依赖解析。
- 其余 5 项由封存版承接：`lambda x -> ...`、符号逻辑运算、关键字省略、问号条件语句、简写函数声明。新版分别使用 `=>`、`and/or/not`、完整关键字、`if` 和普通函数声明。迁移只在副本上进行。

**兼容边界**：页面设置里的三种 Java/线程组合与早期设想的三种语言模式相互独立。保留 Lua 的块结构与可选类型，未计划强制分号、花括号块、自增自减、第二套 Lambda 或完整 Java 式类系统。

### 应用基础能力复核入口

应用从 [LuaTaskHost.newState](../../runtime/host/src/main/java/com/nekolaska/host/LuaTaskHost.java) 创建基础状态。核对 [ApplicationLibraries](../../runtime/core/src/main/java/org/luajvm/lib/ApplicationLibraries.java)、[ApplicationText](../../runtime/core/src/main/java/org/luajvm/lib/ApplicationText.java)、[ApplicationNames](../../language/frontend/src/main/kotlin/com/nekolaska/language/ApplicationNames.kt)、[TaskApi](../../language/frontend/src/main/kotlin/com/nekolaska/language/TaskApi.kt)、[编译器绑定](../../compiler/application/src/main/kotlin/com/nekolaska/compiler/CompilerInput.kt)和[编辑器词表](../../ide/editor/src/main/java/com/nekolaska/editor/NativeCompletionCatalog.kt)。分别验证运行时是否安装、源码能否绑定、提示是否准确，以及内置与独立应用是否一致。

- 应用与 Worker 安装 `string.rep`、`pcall`、`xpcall`、raw 系列及 Lua 表的元表操作。隔离脚本调试不扩大权限。既有 15 文件旧工程还包含 `io.open` 写模式、`xTask` 和导入，迁移时须核对写入目标与变量边界。
- 普通未声明全局名、显式 `_ENV`、`_G`、动态 `require`、`package`、`io`、`os` 和动态加载涉及绑定、模块清单或宿主权限。逐项决定范围，不批量开放底层 VM 的完整库。
- 优先补异步箭头、闭包捕获、多返回值、异常和清理跨挂起点的组合证据；同步检查编辑器残缺输入、格式化幂等和源码定位。现有实测见[验证记录](06-validation.md)，本次盘点没有重跑测试。

## 方言选择

| 入口 | 目标 | 边界 |
| --- | --- | --- |
| Lua | 以 5.5.1 为候选标准基线 | 标准源码无需开启扩展。新关键字不得抢占标准模式的合法标识符 |
| LuaJ++ | Legacy 77 存量工程 | 旧宿主已封存。新版只提供源码迁移评估 |
| NeLua | 新版 IDE 的全部工程模块 | 默认支持现代语法，沿用 Lua 的 then、do、in 和 end |

新版 IDE、Sora、格式化、布局助手和 APPLICATION 编译入口统一处理 NeLua。旧文件里的 `--!nelua` 只是普通注释，无需批量改文件。没有工程方言开关，也不通过重试解析器猜测语法。

独立标准 Lua 入口由调用方选择。手机 APPLICATION 前端只接受已绑定的子集。编辑器认识某个语法节点并不保证它能打包。

## 现代语法试验

| 已实现 | 边界 |
| --- | --- |
| `local user: app.User?`、`local function title(u: User?): string` | [类型检查](../../language/frontend/src/main/kotlin/com/nekolaska/language/ModernTypes.kt) 合并 LuaDoc 和显式声明，检查直接赋值、具名字段写入、简单单返回值和稳定局部函数的结果。按词法绑定区分遮蔽。 |
| 表结构与 nil 收窄 | LuaDoc class/field 描述开放结构，检查字面量中的必填字段及已知类型，允许额外字段。对稳定局部量和形参识别双向判空、not、短路条件、elseif、条件表达式和 while。分支合并时只保留所有可继续路径均能证明的非空信息。含标签的代码跳过分支后传播。 |
| 按位取反 | APPLICATION 将 `~x` 绑定为独立的一元运算。VM 与动态 Class 保留 `__bnot` 分派，二元 `a ~ b` 仍为异或。 |
| `obj?.field` | 接收者求值一次，仅 nil 跳过本次字段访问。下一层需另写 ?.。`obj?.method(args)` 在接收者为 nil 时跳过参数和调用，非 nil 时使用点调用并保留返回数量。不支持安全写入。 |
| `a ?? b` | 右结合，优先级低于 or。只在 a 为 nil 时计算 b，保留 false，结果调成单值。含变参的空安全表达式暂时拒绝。 |
| 十六进制数 | APPLICATION 的整数按 Lua 规则保留低 64 位。支持 `0x1.8`、`0x1.8p+1` 等浮点写法，`0xFe+2` 中的加号是运算符。 |
| 可变参数 | APPLICATION 支持具名、匿名及方法声明中的 `...`。裸变参在参数、赋值、返回列表和表构造的末尾展开，括号或非末位只取首值。工程顶层、嵌套闭包及 try、defer 等隐式闭包内不能直接读取外层变参。 |
| 预声明函数 | APPLICATION 允许 `local even, odd` 后分别写 `function even(n) ... end` 和 `function odd(n) ... end`。按词法作用域写入已有局部变量，支持相互递归与外层捕获。未声明的裸函数名仍会被拒绝。 |
| 复合赋值 | APPLICATION 支持局部变量、字段与下标上的 `+=`、`-=`、`*=`、`/=`、`//=`、`%=`、`^=`、`..=`、`&=`、`&#124;=`、`<<=`、`>>=`。接收者、键、旧值与右值依次求值一次。 |
| 模块、函数与控制流 | 静态 require、匿名函数、闭包、具名和计算键、序列表、长度、冒号方法、多赋值、if、while、数值及通用 for、repeat、break、continue。repeat 不允许 continue 跳过本层局部声明进入其作用域。 |
| Java 单类导入 | 模块开头支持 `import "java.util.Date" as JDate`，可省略别名。通过宿主 java.bind 绑定，仍需启用 trustedJava。拒绝通配符与同名冲突。 |
| 默认参数与箭头函数 | 缺参或显式 nil 时惰性求值，可读前序参数。支持 `x => x * 2`、`(a,b=1) => a+b` 和 `() => do ... end`。异步箭头 `async x => await fetch(x)` 与 `async (v) => do ... end` 在普通调用时返回一次性任务。`async => async` 仍是单参数同步箭头。 |
| 字符串插值 | `$"总计 {a + b}，{{字面花括号}}"`。按顺序求值，每处取一个值，使用宿主提供的 Lua tostring。支持嵌套表达式和字符串。 |
| 局部解构 | `local {name = title, address = {city, point = [x,y]}} = user`。右侧一次求值，嵌套路径按书写顺序逐层读取，数组从 1 开始。嵌套数组写成 `[ [x,y] ]`，避免触发 Lua 长字符串。拒绝同层重复键、重复绑定和已知可空的中间节点。暂不支持已有变量解构赋值或多个右值。 |
| 作用域函数 | `apply(button, v => v.setText("确定"))` 和 `also(button, log)` 都调用一次回调并返回原对象。`let(value, transform)` 保留回调的完整返回列表，包括零返回和尾部 nil。接收者显式传入，nil 也会传入。 |
| 分支表达式 | `if ready then value else fallback` 和 `when code case 200,201 then "ok" default "error" end`。when 选择值仅计算一次，必须有 default。条件和分支惰性求值，仅返回单值。 |
| 异常 | `try ... catch(e) ... finally ... end` 至少有 catch 或 finally。catch 接收 Lua 错误对象，只在处理器内可见。finally 在正常退出、抛错、return、break、continue 或协程关闭时执行。返回值先求值，保留 nil 和多返回值。 |
| 延迟清理 | `defer release(item)` 或 `defer do ... end` 在当前词法块退出时逆序执行。函数与参数均在清理时求值，读取捕获变量的当前值。清理失败仍运行更早注册的清理，新的错误可替代原错误。 |
| Java 与任务 | 显式授权后可用 `java.bind` 和 `java.call`。支持 `local async function f()`、匿名 async 函数及表字段声明。裸名 `async function f()` 隐式局部，当前作用域重名时报错。暂不支持冒号声明。 |
| 等待任务 | `await f()` 和 `await pending` 按名称、成员或调用链等待一次性任务。带括号的 `await("操作名", ...)` 保留原调用语义。宿主请求与并发组合见[异步任务](04-async.md#现代方言的异步任务)。 |

在协程页的可挂起上下文和原生页的显式异步事件里，try 与 catch 内可以调用宿主 await。取消挂起任务会关闭协程并执行清理，取消本身不会进入 catch。finally 和 defer 不能直接 await、return 或跳到外部循环。清理调用链应保持同步，编译器尚未分析间接调用的挂起效果。新版内置运行和独立 Runtime 都需要配套的清理辅助函数，旧双包模板只作历史对照。

[解析器](../../language/frontend/src/main/kotlin/com/nekolaska/editor/LuaAstParser.kt) 保留原始树和类型标注范围。[绑定 IR](../../compiler/application/src/main/kotlin/com/nekolaska/compiler/CompilerInput.kt) 直接表示 SafeRead 和 Coalesce，活跃量分析在原函数内处理短路。直接 VM 与动态 Class 从绑定 IR 发射指令。等长投影用于编辑与类型提示；兼容文本用于预览和源码对照。兼容文本和映射按需生成，见[实际调用链](05-compiler.md#分析与兼容展开)。

### 类型声明现状

文件顶层可写 `type User = { name: String, age: Int, avatar: String? }`。类型声明擦除后保留源码行号，与 LuaDoc 共用字段提示和检查。普通声明仅在文件内可见，公开结构见[跨文件类型](#跨文件类型)。内建别名包括 String、Boolean、Number、Int、Integer、Float、Table、Function。Int 表示 Lua 整数，Float 表示 Lua 浮点数，Number 允许两者，均不指定 Java 位宽。未标注代码保留动态语义。

局部变量、函数形参和返回值可标注类型，例如 `local n: Int?`、`local function label(user: User?, fallback: String = "访客"): String`。稳定的同文件调用会检查已知实参；可空形参、默认值和必填表字段参与检查。`Function` 只标识函数类别。点分类型名可解析，但名称本身不能证明 Java 类可用或赋值兼容。

现有语法由[结构化类型节点](05-compiler.md#结构化类型与绑定-ir)表示。`Int?[]` 的元素可空，`Int[]?` 的列表本身可空。`Integer` 与 `Int` 共享规范名，编辑器保留声明拼写。标注不改变运行时表、函数或多返回语义。通用泛型、通用联合类型尚未开放。

**后续兼容规则。** 表字面量允许额外字段；可变容器中已链接的具名结构保留模块与导出名身份。二者分别约束字段检查和写入兼容。Java 名义继承按实际类与加载环境单独核对。位宽转换留在 Java 边界，沿用 Lua 64 位整数和双精度浮点。`type(x)`、实例判断与别名传播的进一步收窄先验证重赋值、遮蔽、动态写入与多分支合并，未知时保留动态行为。任务类型见[静态提示范围](04-async.md#静态提示与后续范围)。

### 函数签名与返回元组

[回调与多返回值](../manual/language.md#回调与多返回值)沿用现有注解范围和擦除路径。`LuaSignature` 从结构化回调与元组节点读取参数和结果，`ModuleResults.Sequence` 保存固定槽与开放尾项。旧 `: T` 约束首值，`: (T)` 限定一个结果，`: ()` 与 `: (nil)` 分别对应零槽和一个 nil 槽。尾部 nil 占一槽。裸尾调用在实参、赋值和返回列表末尾展开，括号调用强制取一个值，零返回在单值位置调整为 nil。

已知同步回调会核对形参能否接收约定输入、返回值能否满足约定。默认参数允许传 nil；实参数量沿用建议级诊断。函数类型支持嵌套和可空后缀，暂不声明变长签名或异步签名。已知返回数量和类型不符会定位到返回表达式；开放尾项只检查已知前缀，复杂控制流不保证检查出所有缺失路径。跨模块仅对可移植的类型逐槽提示，不按名称比较局部结构或回调签名。

### Lua 容器标注

见[手机手册示例](../manual/language.md#列表与字典)。列表 `T[]` 和字典 `Map<K,V>` 只在类型位置解析，支持嵌套及 `?`，共用 64 层深度限制。`Map` 仍可用作普通变量名。按原位置擦除，不改运行时表身份、下标、尾调用展开与行列。`T?[]` 与 `T[]?` 的可空层不同，Map 的键不能是 `nil` 或可空类型。LuaDoc 仍只消费原有简单类型。

[LuaContainer](../../language/frontend/src/main/kotlin/com/nekolaska/language/LuaContainer.kt) 从结构化容器节点读取键、值与列表标志。可变容器之间按规范化的类型参数检查；直接表构造逐项检查已知键值，空表允许初始化。列表检查整数键，字典点号字段按字符串键处理。读取可能缺项，赋 nil 允许删除。`ipairs` 遍历标注列表、`pairs` 遍历标注字典时推断循环变量；动态来源仍由运行时决定，标注不插入运行时守卫。未知函数、动态写入和别名链没有全程序安全保证。

Java 实参分析只把整个 Lua 容器当作表，不推导成 Java 数组。跨模块可比较内建类型和已链接的导出结构组成的容器，保留对文件局部结构名的隔离。已知类型不匹配的下标、参数、返回值和构造字段按原源码位置报告。最后一个序列项是裸调用时检查已知展开槽；括号包裹时只取首值。

高亮和定义跳转共用 `ModernLua.Parsed.visitAnnotationNames`，直接读取解析时保留的标注范围。限定名 `pkg.Row` 不绑定到文件内同名结构。未闭合循环中的成员补全使用独立恢复样本，原稿的语法诊断和 UTF-16 偏移保持不变。

### 跨文件类型

`export type Row = { points: Int }` 与 `import type "cards.Row" as Item` 是顶层声明。省略 `as` 使用导出名。模块使用 `ApplicationModules` 的点分名；`cards.lua` 或 `cards/init.lua` 对应 `cards`。导入不生成 `require`、宿主 API 或值绑定。见[手册示例](../manual/language.md#跨文件复用结构类型)。

[ModuleShapes](../../language/frontend/src/main/kotlin/com/nekolaska/language/ModuleShapes.kt) 以模块和导出名共同标识结构。缓存只保存单文件声明和检查点，每次工程检查对当前草稿重新链接。检查可确定的构造字段、读取、写入、形参、返回值及列表和字典中的结构身份。保留开放表语义，额外字段不报错。缺失模块、同名冲突和未导出的名称会给出提示；不把这些提示升级为运行时依赖。

[ImportedTypes](../../ide/editor/src/main/java/com/nekolaska/editor/ImportedTypes.kt) 在补全请求内读取导出结构，使用草稿覆盖和文件版本复核，支持同一模块内嵌套的公开结构。私有类型不绑定到使用方的同名声明。暂不递归补全第三方模块中的嵌套类型，也不保证追踪任意表别名、动态写入和未标注的中间值。

### 跨文件调用检查

[ModuleContracts](../../language/frontend/src/main/kotlin/com/nekolaska/language/ModuleContracts.kt) 在一次显式工程检查内收集签名和调用点，复用文件分析的词法绑定、类型标注、LuaDoc 和参数数量规则。扫描完单个文件便可释放其 AST。按 APPLICATION 模块名匹配，调用方与被调用方的扫描次序不影响结果。

导出函数返回新表或只为返回而创建的局部表时，工程检查会比较各条返回路径上同名字段的基本类型。例如各分支都返回整数 `profile.id` 时，`local name: String = api.load().profile.id` 会提示类型不符。支持直接读取、只读局部接收和实参检查。A7 已移除四层路径、单表 32 项及结果 64 键的提前截断。路径受解析器深度限制，摘要按访问、路径和复制成本计费。动态键、重复键、字段类型不一致、表被修改或传给未知代码时不推断对应字段。中间表被单独取出时，不再沿该路径推断子字段。支持点号和静态字符串下标混读，`row["profile.name"]` 是单个键，和 `row.profile.name` 分开分析。

`ModuleContracts.returnFields` 可按返回序号、异步标记和字段路径查询结构摘要或已链接的导出结构。工程检查可以先收集所有模块，最后解析转发和多返回值。编辑时仅沿能证明的模块绑定读取所需文件，现代模块的字段提示优先覆盖直接调用的首个结果，例如 `local u=await api.load()` 后输入 `u.profile.`。候选应用前重新检查路径和缓冲版本。文件和同名目录的 init.lua 同时存在时停止提示。

显式标注可空类型的局部量和形参，在没有被闭包捕获时可通过直接赋值收窄。例如 `if u == nil then u = {} end` 后，两条路径均能证明 u 非空。先检查右侧表达式，再更新赋值目标。未知写入、循环和跳转会清除相应信息，含标签或 defer 的文件跳过这项赋值传播。

模块调用的返回值也可用于检查另一个调用的实参。可跟踪只读局部别名、显式 `await` 和跨模块转发。例如 `return true, source.read()` 从第二项起保留 read 的多返回值，`return true, (source.read())` 只保留其首值。每个返回位置最多检查 32 步，循环转发、模块被改写或异步结果尚未等待时跳过不确定的推断。

例如 `local u = require("user")` 调用 `u.load(false)`，而 `user/init.lua` 导出的 load 声明参数为 Int，工程报告会给出调用行和实际类型 boolean。支持直接返回字段表、稳定局部函数和模块表的直接字段定义。[ModuleResults](../../language/frontend/src/main/kotlin/com/nekolaska/language/ModuleResults.kt) 跟踪稳定局部初值，按路径合并前 32 个可确定的返回位置。检查局部声明、普通赋值、尾部返回、括号截断及显式 await，遇到可变捕获、动态尾值或冲突分支时不推断。Worker 入口按模块返回的函数签名检查。

别名逃逸、动态或重复写入等使模块身份不确定时放弃对应的值推断。不同文件的同名结构不自动等同。Lua 模块契约尚无重载声明或全工程自动补全。工程契约建议在显式检查时关联，运行和打包跳过该扫描。Java 调用另有重载查询。

## 原案之外的语言工作

[路线图 B4](../DEVELOPMENT_ROADMAP.md#阶段-b-手机开发与调试)按使用场景推进。下列各项尚未承诺具体拼写或发布版本。

| 场景 | 已可依赖 | 尚待决定或实现 |
| --- | --- | --- |
| 列表与配置 | Lua 序列、开放表、静态字段路径、部分结构收窄、列表和字典标注、有限循环推断 | 复杂别名、动态写入和闭包副作用 |
| 函数与模块 | 参数、默认值、同步回调、精确返回元组、跨文件字段摘要、结构类型导入导出 | 变长及异步签名、跨模块回调签名比较 |
| 原生事件 | 显式异步点击、宿主请求组、原生函数组合、首错清理、整组超时和主动取消 | 更完整的异步父位置与作用域 API；保留同步回调的返回约定 |
| 表达式与解构 | 安全读取、空值合并、局部嵌套解构 | 安全写入、空值合并赋值、解构默认值与参数解构先评估求值顺序 |

**复核入口**：语言层 [ModernTypesTest](../../language/frontend/src/test/kotlin/com/nekolaska/language/ModernTypesTest.kt)、[DestructureTest](../../language/frontend/src/test/kotlin/com/nekolaska/language/DestructureTest.kt)、[ModernAsyncTest](../../language/frontend/src/test/kotlin/com/nekolaska/language/ModernAsyncTest.kt)；编译层 [ScopeFunctionsTest](../../compiler/vm/src/test/java/com/nekolaska/compiler/ScopeFunctionsTest.java)、[OwnerAsyncEventTest](../../compiler/vm/src/test/java/com/nekolaska/compiler/OwnerAsyncEventTest.java)；编辑器和设备见[验证索引](06-validation.md#验证索引)。这些入口供追查实现，测试运行范围按对应记录读取。

## 现代语法的实施顺序

下表是设计决定，发布范围见[首次预览](07-preview.md)。每一行都须覆盖严格编译与编辑器残缺输入。

| 批次 | 写法 | 需要固定的行为 |
| --- | --- | --- |
| 首发基础 | 数值与通用 for、repeat、break、continue | 每个循环有独立跳转目标。repeat 的 continue 必须满足 until 条件处的局部可见性，禁止跳入未初始化作用域 |
| 首发基础 | `-=`、`*=`、`/=`、`..=` 与 `+=` | 先实现局部名称，再覆盖成员和下标，须保证接收者、索引、旧值和右值各求值一次 |
| 首发类型 | `type User = { name: string, age: Int, avatar: string? }` | 与 LuaDoc 共用字段模型，保留普通 `type(x)`。开放表允许额外字段，未知来源不伪造保证 |
| 首发空安全 | `obj?.method(arg())` | 仅接收者为 nil 时跳过取值、实参和调用。非 nil 时保留点调用及缺失方法错误。安全写入不开放 |
| 首发 Java | `import "java.util.Date" as JDate` | 单类导入，无别名时绑定短名，同作用域冲突报错。沿用可信 Java 开关，编辑器不加载工程类。通配导入留给旧模式 |
| 首发函数 | `name: string = "Guest"` | 缺参或 nil 时从左到右惰性求值，允许引用前序参数，保留 false 与 0 |
| 首发文本 | `$"姓名 {user.name}"` | 表达式从左到右各取一个值，遵循 Lua 字符串转换，双花括号表示字面花括号。保留原始位置 |
| 首发回调 | `x => x * 2`、`(a, b) => do ... end` | 词法捕获同普通函数，表达式体按 Lua return 列表规则，块体显式 return。旧 lambda 仅用于兼容 |
| 首发控制流 | `try/catch/finally`、`defer` | VM 通过受保护调用和 Lua 的作用域关闭机制完成清理。动态 Class 支持[同步 defer](16-execution.md#同步-defer)和[同步 try](16-execution.md#同步-try)。轻量任务后端暂不接收这组语句 |
| 首发异步 | `async function`、`await expr`、`Task.all`，原生页另有 `Task.gather` | 普通 Java 回调保持同步。原生页可从普通监听器双参数启动组合，见[异步设计](04-async.md#整组超时与主动取消) |
| 首发表达式 | 局部解构、if 表达式、when 与作用域函数 | 读取顺序和多值语义见上表。作用域函数通过宿主标准库提供，不扩展运算符或修改元表 |

旧工程的符号逻辑运算符、问号语句、关键字省略、简写函数和旧 Lambda 继续走兼容路径。NeLua 推荐 Lua 的 and、or、not 和明确的 then、do、in、end。不新增强制分号、花括号块、自增自减、第二套新 Lambda 或完整 Java 类系统。通用泛型、通用联合类型后置；现有数值特化不改变 Lua 动态语义。

## 语法片段（依赖宿主和局部上下文）

```lua
import "java.util.Date" as JDate
import "java.sql.Date" as SqlDate

type User = { name: string, age: Int, avatar: string? }
local function display(user: User?): string
    return user?.name ?? "访客"
end
```

- 类型先用于静态检查，可擦除。区分 Lua 整数、Java int 和装箱对象。JSON 解码结果、动态键写入和未知回调都可能破坏推断，不能把标注直接当成运行时保证。新增语法与方法调用的冒号、普通 `type(x)` 及旧问号语法都要有反例。
- `getUser()?.name ?? fallback()` 只调用一次 getUser。nil 才触发默认值，false 和 0 原样保留。非 nil 的字段访问继续走正常元方法。不能简单展开为 and/or。
- 默认参数在缺参或显式 nil 时触发，保留 false。若需要区分两者，继续使用现有可变参数语义。在函数体首行之前完成参数初始化。

```lua
local title = $"用户：{display(user)}"
local {name, age} = user
local double = x => x * 2
```

插值需要处理花括号转义、嵌套字符串和残缺输入。解构要规定字段读取顺序和元方法副作用。Lambda 要定义捕获、单值与多返回规则。若不能解释清楚，保留普通 Lua 写法。

## 每项扩展的完成条件

同一组样例覆盖正常输入、残缺输入、旧方言冲突、展开语义和报错位置。同步更新格式化、高亮、绑定、重命名和 Builder 能力检查。转换生成的临时变量避免捕获用户名称。无法可靠定位或保持语义时，返回明确的未支持诊断。
