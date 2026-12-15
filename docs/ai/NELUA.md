# NeLua 代码生成速查

目标为新版 NeLua 手机工程。每个使用扩展的 `.lua` 文件第一行独占 `--!nelua`。沿用 Lua 的 local、Table、多返回、1 起始序列、then、do、in、end 和 `~=`。禁止假设存在 LuaJ++ 的 activity、luajava、xTask、loadlayout 或通配符导入。缺失宿主 API 时先查工程，避免生成虚构调用。

## 布局

新模板的 main.lua 用 `local layout = require("res.layout.main")`，在返回的页面函数中调用一次 `ui.render(layout)`，之后用 `ui.click("save", function() ... end)` 和 `ui.text("title", "完成")`。res/layout/main.lua 首行写 --!nelua，随后只写 `return {"Column", padding=16, gap=8, {"Text", id="title", text="编辑"}, {"Button", id="save", text="保存"}}`。控件名是字符串，仅 Column、Row、Box、Text、Button。ID 唯一，事件写在页面逻辑中。勿套用旧版 loadlayout 属性或全局控件变量。

## 表达式与声明

```lua
--!nelua
type Item = { name: String, price: Int, note: String? }
local item: Item = {name = "Tea", price = 8}
local {name = title, price} = item
local subtotal = (n, count = 1) => n * count
local note = item?.note ?? "无"
local group = if price > 5 then "A" else "B"
return $"{title} {subtotal(price)} {note} {group}"
```

- 类型可省略，标注和 LuaDoc 需一致。类型检查不验证运行时外部数据。不要生成泛型、任意联合类型或 class 声明。
- `?.` 逐级保护 nil，不能安全写入。`obj?.f(x)` 点调用不传 self。`??` 右结合，优先级低于 or，保留 false，返回单值。
- 默认参数只在缺参或 nil 时计算。箭头函数可写成 `x => x * 2` 或 `() => do return 1 end`。字符串插值用美元符号和双引号，双花括号转义。
- 解构只声明新局部量，右侧一个值。`local [x,y] = point` 读取索引 1 和 2。避免解构可空中间表。
- 支持 `+=`、`-=`、`..=` 和 continue。`when code case 200,201 then true default false end` 必须有 default。不要使用 ++ 或 -- 自减。
- `apply(obj, f)`、`also(obj, f)` 返回 obj，`let(obj, f)` 保留回调多返回。三者都把 obj 显式传给 f，包括 nil。

## 页面任务

```lua
--!nelua
local async function read(path)
    local request = Task.request("asset.read", path)
    return await Task.timeout(3000, request)
end
try
    local text, err = await read("data/title.txt")
    if text == nil then return nil, err end
    return text
catch(e)
    return nil, e
end
```

- 在可挂起入口或 async 函数中使用 `await f()` 或 `await pending`。不要写成 `await(pending)`。异步函数调用返回一次性任务，必须等待、组合或启动。同步事件回调内用 `Task.launch(f())`，保存句柄并按需 `Task.cancel(handle)`。
- `Task.delay(ms)`、`Task.request(key, ...)`、`Task.timeout(ms, request)` 均需启动。`await Task.all(a, b)` 按输入顺序取各自首值，不能保留每项的第二个错误返回值。
- `try ... catch(e) ... finally ... end` 处理抛错。另行检查 nil 和错误返回。取消不进 catch。`defer do ... end` 在当前块退出时逆序执行。finally 和 defer 内不用 await、return 或跳出外部循环。
- 共享状态任务避免阻塞。独立 Worker 不共享页面闭包和表。

## 依赖

- 文件开头写 `import "java.util.Date" as JDate`，需显式授权 trustedJava。使用宿主 java.bind 和 java.call 前核对目标签名。
- 工程内仅用静态 `require("dir.module")`。工程资源使用相对 assets 的路径，`asset.read` 读取最多 256 KiB UTF-8 文本。不要生成绝对路径。
- 先做预览及工程检查。不要假设所有语法均可直接编译成 JVM Class。
