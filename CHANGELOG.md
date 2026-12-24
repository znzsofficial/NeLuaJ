# NeLuaJ+ 更新日志

## 77 · 2026-12-14

- 光标停在局部变量上时，Sora 高亮同一声明的引用。查找引用可区分声明、读取、写入和读写，显示可确定的类型与简单赋值来源。
- 补全局部表的字段和函数，支持局部别名、Java 对象传递和简单函数返回值。
- 设置页新增 Sora 分组，可调整惯性滚动、边缘回弹、双指缩放、行高、光标宽度与闪烁间隔。光标动画默认关闭。
- 支持缩进参考线、括号配对高亮、行号和当前行高亮开关。可分别调整数字、函数名、运算符和变量引用背景颜色。
- Tab 键可改用制表符，回车缩进和 Lua 格式化遵循同一设置。
- 改进选区格式化与撤销，修复导入分析时 LuaLexer 参数不匹配导致的报错。调整行高、光标和 Tab 宽度后，设置页保留原滚动位置。
- 「检查模块调用」更名为「查找未导出的模块函数」，用于定位 `Tasks.loda()` 这类拼错或已移除的导出函数。

## 76 · 2026-12-14

### 编辑与导航

- 默认启用 Sora Editor 0.24.7。在「代码 → 切换 · LuaEditor」可切回原编辑器。切换前先保存，保存冲突时保留当前正文。切换成功后重置撤销历史。
- 支持跳转到定义、返回原光标位置、查找跨文件引用及模块成员补全。分析使用当前未保存的正文，能区分局部遮蔽和同名模块。动态路径和不确定的写入会限制分析结果。
- 在光标旁查看 Java 类名、导入路径、实例成员、字段、重载和参数。点按波浪线查看报错详情。
- 增加作用域配色、回车缩进、块注释、常见源码和配置文件高亮及 JSON 语法检查。减少长文件连续输入时的重复全文读取。

### 打包与兼容

- 提供独立的 Standard Runtime 76。它与本体共用运行时，排除了 Sora、Agent、MCP 和 IDE 专用编辑器实现。
- 配合 [Builder 1.3.4](https://github.com/znzsofficial/NeLuaJ-Builder/blob/main/CHANGELOG.md)，可在打包设备上安装并选择 Standard。默认底包仍为 IDE，导出应用会继承其 DEX。两种底包都要求工程最低 API 至少为 26。
- 升级前核对签名。切回 LuaEditor 不会改变底包内容。详见[发布说明和许可](./docs/legacy/RELEASE_NOTES.md)与[签名记录](./docs/legacy/HOME_VALIDATION.md#2026-12-14-本体-76-与-builder-134-签名构建)。

### English summary

Sora is now the default editor. Use **Code → Switch · LuaEditor** to return to the previous editor. This version adds cross-file navigation, references, Lua module completion, Java member and parameter hints, inline diagnostics and more file types. Standard Runtime is an optional API 26 base without Sora, Agent or MCP. Builder still selects the installed IDE by default.
