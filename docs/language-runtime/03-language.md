# NeLua 语法状态与设计

[总览](README.md) · [异步任务](04-async.md)

**保留 Lua 的函数、表、多返回和元表语义。** 新能力优先做成库。确实需要语法支持时，每个用途只推荐一种写法。先查当前能力，再看首发目标和后续草案。实现边界以 [APPLICATION 绑定](../../compiler/src/main/kotlin/com/nekolaska/compiler/CompilerInput.kt) 和 [类型检查器](../../language/src/main/kotlin/com/nekolaska/language/ModernTypes.kt) 为准。

## 方言选择

| 配置 | 目标 | 边界 |
| --- | --- | --- |
| Lua | 以 5.5.1 为候选标准基线 | 标准源码无需开启扩展。新关键字不得抢占标准模式的合法标识符 |
| LuaJ++ | 继续打开和构建存量工程 | 保留旧引擎和已接受写法，逐条记录编译、运行差异，不自动改写文件 |
| NeLua（暂名） | 试验少量高价值扩展 | 显式启用，暂不改变新建工程默认值。优先沿用标准 Lua 的 then、do、in 和 end |

当前按文件首行明确选择现代试验语法。工程级默认方言和依赖声明后续单独设计。禁止依靠尝试多个解析器来猜测方言。方言、语法版本和正文修订变化时，相关分析缓存失效。方言选择不能证明二进制兼容。

三种模式是设计目标。当前 IDE 仍保留正式 LuaJ++ 路径，NeLua 使用显式实验入口。标准 Lua 目标编译器可接收标准文本，手机 APPLICATION 前端只接受已绑定的子集。编辑器认识某个语法节点并不保证它能打包。

## 现代语法试验

[试用说明](../HOME.md#nelua-文件试用)适用于 Sora 与工程编译入口。`--!nelua` 必须独占第一行，可有 UTF-8 BOM。常规 LuaJ++ 与单文件 vm/jvm 入口不自动识别该标记。

| 已实现 | 边界 |
| --- | --- |
| `local user: app.User?`、`local function title(u: User?): string` | [类型检查](../../language/src/main/kotlin/com/nekolaska/language/ModernTypes.kt) 合并 LuaDoc 和显式声明，检查直接赋值、具名字段写入、简单单返回值和稳定局部函数的结果。按词法绑定区分遮蔽。 |
| 表结构与 nil 收窄 | LuaDoc class/field 描述开放结构，检查字面量中的必填字段及已知类型，允许额外字段。对没有写入的局部量识别 if 判空、else 与提前返回。未知调用和动态字段保留未知，无运行时强制检查。 |
| `obj?.field` | 接收者求值一次，仅 nil 跳过本次字段访问。下一层需另写 ?.。`obj?.method(args)` 在接收者为 nil 时跳过参数和调用，非 nil 时使用点调用并保留返回数量。不支持安全写入。 |
| `a ?? b` | 右结合，优先级低于 or。只在 a 为 nil 时计算 b，保留 false，结果调成单值。含变参的空安全表达式暂时拒绝。 |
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

try 与 catch 内可以调用宿主 await。取消挂起任务会关闭协程并执行清理，取消本身不会进入 catch。finally 和 defer 不能直接 await、return 或跳到外部循环。清理调用链应保持同步，编译器尚未分析间接调用的挂起效果。以上语法需要同批的 IDE 和 Builder 宿主，旧模板没有清理辅助函数。

[解析器](../../language/src/main/kotlin/com/nekolaska/editor/LuaAstParser.kt) 在显式方言下保留带类型标记的原始树。[绑定 IR](../../compiler/src/main/kotlin/com/nekolaska/compiler/CompilerInput.kt) 直接表示 SafeRead 和 Coalesce，活跃量分析在原函数内处理短路，动态 Class 独立发射指令。等长投影仅用于定位和编辑提示。VM 最终发射与展开预览仍使用保留行数的兼容文本，匿名函数有额外分配和调用成本。

文件顶层可写 `type User = { name: String, age: Int, avatar: String? }`。声明在 VM 发射时擦除，保留源码行号，与 LuaDoc 共用字段提示和检查。尚无跨模块类型导入。内建别名包括 String、Boolean、Number、Int、Integer、Float、Table、Function。Int 表示 Lua 整数，Float 表示 Lua 浮点数，Number 允许两者，均不指定 Java 位宽。未标注代码保留动态语义。

### 跨文件调用检查

[ModuleContracts](../../language/src/main/kotlin/com/nekolaska/language/ModuleContracts.kt) 在一次显式工程检查内收集签名和调用点，复用文件分析的词法绑定、类型标注、LuaDoc 和参数数量规则。扫描完单个文件便可释放其 AST。按 APPLICATION 模块名匹配，调用方与被调用方的扫描次序不影响结果。

例如 `local u = require("user")` 调用 `u.load(false)`，而 `user/init.lua` 导出的 load 声明参数为 Int，工程报告会给出调用行和实际类型 boolean。支持直接返回字段表、稳定局部函数和模块表的直接字段定义。检查已知基础类型、参数数量及直接赋值或返回位置的首结果，异步函数在显式 await 时核对结果。Worker 入口按模块返回的函数签名检查。

别名逃逸、动态或重复写入等使模块身份不确定时放弃提示。不同文件的同名结构不自动等同。未实现跨模块结构类型导入、方法重载推断或全工程自动补全。建议只出现在工程检查中，运行和打包跳过此扫描。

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
| 首发控制流 | `try/catch/finally`、`defer` | VM 通过受保护调用和 Lua 的作用域关闭机制完成清理。独立 Class 和轻量任务后端暂不接收这组语句 |
| 首发异步 | `async function`、`await expr`、`Task.all` | 先确定任务结果、错误和取消传播。普通 Java 回调保持同步，优先显式启动页面任务，见[异步设计](04-async.md) |
| 首发表达式 | 局部解构、if 表达式、when 与作用域函数 | 读取顺序和多值语义见上表。作用域函数通过宿主标准库提供，不扩展运算符或修改元表 |

旧工程的符号逻辑运算符、问号语句、关键字省略、简写函数和旧 Lambda 继续走兼容路径。NeLua 推荐 Lua 的 and、or、not 和明确的 then、do、in、end。不新增强制分号、花括号块、自增自减、第二套新 Lambda 或完整 Java 类系统。泛型、通用联合类型和类型特化后置。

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
