# NeLua 语言入门

在 IDE 中新建 `.lua` 文件，第一行单独写 `--!nelua`。每段示例都可以单独放进一个文件，用 NeLua 预览检查。示例用 `return` 展示结果，直接运行页面不会自动显示返回值。使用新版工程入口运行，旧 LuaJ++ 引擎无法执行这些扩展。

## 从新建工程到布局预览

选择 NeLua 模板，打开工程根目录下的 `./res/layout/main.lua`，修改标题后点布局助手。预览直接读取编辑器中的文字，不保存、不执行工程，也不触发按钮事件。下面是可以替换布局文件的示例，保留两个交互控件的 ID，运行原来的 main.lua 仍可计数。

```lua
--!nelua
return {
    "Column", padding = 24, gap = 12,
    { "Text", text = "今日练习", textSize = 24, bold = true },
    { "Row", gap = 12,
        { "Text", id = "value", text = "0", textSize = 24, weight = 1 },
        { "Button", id = "increment", text = "+1" },
    },
}
```

第一项是控件名。Column 纵排，Row 横排，Box 允许子项叠放。根 Column 支持滚动。padding 和 gap 用 dp，gap 仅用于横排和纵排。子项 width、height 接受整数 dp 或 "match"、"wrap"。weight 是线性容器子项的正整数权重。Text 和 Button 支持 text、textSize（sp）、bold 和 textColor。除 Button 外可设 background，颜色写成 #RRGGBB 或 #AARRGGBB。

每页只调用一次 `ui.render(layout)`。布局 ID 不能重复。把点击事件放在 main.lua 中，通过 `ui.click("increment", function() ... end)` 绑定，再用 `ui.text("value", "1")` 更新文字。预览仅接受单个 return 字面量表。动态布局请在受信任的工程中运行查看。

## 从一个显示名称开始

```lua
--!nelua
type User = { name: String, nickname: String? }
local function label(user: User?): String
    return user?.nickname ?? user?.name ?? "访客"
end
local owner: User = {name = "小林"}
return label(owner), label(nil)
```

两个结果依次是“小林”和“访客”。`User` 描述普通 Lua 表的字段。`nickname` 后的类型允许 nil，可以省略这个字段。参数类型 `User?` 允许整个用户缺失。类型标注参与静态检查，运行时仍需自行验证外部数据。可以省略标注，也可以在已有 LuaDoc 上补充一致的类型声明。

- `?.` 只保护当前一步。多级访问写成 `user?.profile?.name`。接收者为 nil 时，`obj?.f(arg())` 也不会计算参数。这里调用的是 `obj.f`，不会隐式传入 self。
- `??` 只在左侧为 nil 时求右侧，结果只有一个值。保存开关配置时，`false ?? true` 保留 false，`false or true` 则会得到 true。

## 函数、解构和文本

```lua
--!nelua
local function caption(item, unit = "元")
    local {name = title, prices = [first, second]} = item
    local total = first + second
    return $"{title}共 {total}{unit}"
end
local double = x => x * 2
return caption({name = "车票", prices = {3, double(3)}})
```

结果是“车票共 9元”。`name = title` 从字段 name 读取值并绑定到新变量 title。序列从 1 开始。解构仅用于声明局部变量，嵌套前要保证中间的表存在。缺参或显式传 nil 才会计算默认值。

箭头右边可以直接写表达式。需要多条语句时使用 `(x, y) => do ... end` 并显式 return。插值中用 `{{` 和 `}}` 输出字面花括号。

## 跳过条目并分类

```lua
--!nelua
local total = 0
for i = 1, 4 do
    if i == 2 then continue end
    total += i
end
local size = if total > 5 then "大" else "小"
local parity = when total % 2 case 0 then "偶数" default "奇数" end
return total, size, parity
```

得到 8、“大”和“偶数”。条件表达式只计算选中的分支。when 只计算一次选择值，必须提供 default。复合赋值也可以写到表字段或下标上，接收者和键各计算一次。

## 分开处理错误与退出清理

```lua
--!nelua
local log = ""
do
    defer do log ..= "C" end
    try
        error("读取失败")
    catch(e)
        log ..= "A"
    finally
        log ..= "B"
    end
end
return log
```

结果为“ABC”。catch 处理抛出的错误，finally 在离开 try 时运行，defer 在外层 do 块退出时运行。同一块中的多个 defer 后注册的先执行。`defer release(item)` 会在清理时读取 item 的当前值。清理函数应保持同步，避免等待任务或在清理块中 return。

## 在页面上读取工程资源

这个示例需要新版页面宿主。准备 `assets/data/title.txt` 后，在可挂起的页面入口等待结果。

```lua
--!nelua
local async function loadTitle()
    local text, reason = await Task.request("asset.read", "data/title.txt")
    if text == nil then return "暂不可用", reason end
    return text, nil
end
return await loadTitle()
```

调用异步函数会得到一次性任务。用 await 等待它，或通过 `Task.launch` 启动并保存句柄以便取消。普通读取失败会返回 nil 和原因，需要检查返回值。取消会执行退出清理，不会进入 catch。页面任务共享 Lua 状态，密集计算请交给独立 Worker。

## Java 和模块

在已授权 `trustedJava` 的工程中，单类导入放在文件开头。同名类可以取不同的别名。

```lua
--!nelua
import "java.util.Date" as JDate
import "java.sql.Date" as SqlDate
return JDate, SqlDate
```

工程内的 Lua 模块使用静态路径，例如 `local format = require("tools.format")` 对应 `tools/format.lua`。不要拼接模块名或使用通配符导入。预览仅检查当前文本，运行前还要做工程检查，确认依赖存在。

更多边界见[语法状态](../language-runtime/03-language.md)和[异步任务](../language-runtime/04-async.md)。给代码助手使用的[简明参考](../ai/NELUA.md)可单独复制。
