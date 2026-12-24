# NeLua AI 参考

## 按调用检索

[api.json](api.json) 是工具可读取的接口契约。按 `apis[].id` 精确查找，重载用 `Task.launch#task` 和 `Task.launch#callback` 区分。取出目标记录及它引用的 contexts、kinds、sources 即可，不需要把整本手册塞入上下文。字段 schemaVersion 描述文档结构版本，未命中表示未收录。

例如查询 `Task.background` 时，先看 contexts 和 kind，再按 thread、returns、errors 判断调用位置、返回句柄和失败回调。example 是可阅读的代码片段，不能脱离页面配置直接运行。source 对应仓库内的实现路径，symbol 用于核对实现。

生成页面代码时，先核对 `nelua.json` 的页面模式和 Runtime，再检索相关接口。原生控件方法按 Android 类的可用签名核实，可参考[列表详情与解绑](../../tests/runtime/pipeline/ProbeL4/main.lua)。`page.open` 处理工程路由；原生页可处理[外部 Activity 结果](../manual/language.md#原生页面的外部-activity-结果)、[系统返回](../manual/language.md#原生页面的系统返回)和[选项菜单](../manual/language.md#原生页面的选项菜单)。

| 目标 | 建议联查的 ID | 使用前提 |
| --- | --- | --- |
| 按 ID 更新控件 | `ui.render`、`ui.update`、`ui.onText`、`ui.clearChange` | 使用已挂载的 ID，回写输入值不会再次触发变化回调 |
| 获取控件对象 | `ui.inflate`、`widget.getText`、`widget.setOnClickListener` | widget 代表返回表中的一项，使用点号调用。不要生成全局 widget |
| 原生页面 | `screen.show`、`screen.show#options`、`screen.title`、`screen.toolbar`、`loadlayout`、`onResume`、`onPause`、`onDestroy` | 每页只安装一次。hook 由宿主调用，顶层声明同步函数 |
| 系统返回 | `onBackPressed` | 原生页初始化时定义无参全局同步函数，在函数内按状态判断，首值为布尔 `true` 才消费 |
| 同时等待多项 | `Task.gather`、`Task.all`、`Task.timeout`、`Task.launch#callback`、`Task.cancel`、`Task.isActive` | [原生页组合](../manual/language.md#原生页面同时等待多个异步函数)用 `Task.gather` 保留各 Lua 异步函数的全部返回值，可设置整组超时。异步事件用 `await`，需要取消句柄用双参数 `Task.launch`。两种页面都可用 `Task.all` 取各宿主请求的首值 |
| 外部 Activity 结果 | `page.external`、`Task.launch#callback`、`file.pick` | 仅原生页传真实 Intent，按结果码判断。不要生成 `onActivityResult` 或手工请求码。选择文档供 `file.read` 使用时走 `file.pick` |
| 选项菜单 | `onCreateOptionsMenu`、`onOptionsItemSelected`、`screen.toolbar` | 原生页初始化时在顶层声明各带一个参数的同步函数。优先使用自带工具栏，创建返回值忽略，选择首值为布尔 `true` 才消费 |
| 原生窗口与主题 | `theme.color`、`theme.isDark`、`window.insets`、`window.applyInsets`、`window.edgeToEdge` | 仅限可信同步页面，窗口尺寸与遮挡量使用像素 |
| 列表与分页 | `ui.onItem`、`ui.keyedRow`、`ui.showRows`、`ui.pages`、`ui.commitRows` | 行号从 1 开始，分页偏移从 0 开始。整表替换和分批提交是两种操作 |
| 资源与主题 | `res.string`、`res.color`、`res.dimen`、`res.drawable`、`ui.theme` | resource 是按键读取的值。用 `res.string.title` 或 `res.string[key]`，切换主题后重新读取 |

同一页面只挂载一次根布局。生成消费者应按 `kinds` 中的定义处理新增种类，遇到未识别的 kind 不应默认生成函数调用。

IDE「参考 → 运行时 API」展示同一数据，每个条目末尾可复制独立 JSON。「参考 → Agent 与 AI 编码」可复制全部记录。供外部 Agent 或 MCP 服务读取时，直接使用仓库中的 JSON，按版本及 ID 建索引。本批没有启用 MCP 服务或授予工程访问权限。

直接复制 [NELUA.md](NELUA.md) 给代码助手。IDE 帮助中的「NeLua AI 速查」由同一文件生成。它面向新引擎，旧工程仍查对应发行版的内置参考。

## 按需补充上下文

| 任务 | 当前可靠来源 | 后续提取范围 |
| --- | --- | --- |
| 生成布局 | [模板与属性](../manual/language.md#从新建工程到布局预览) | 控件、属性类型、父子约束、事件归属 |
| 读取 Android 对象属性 | [属性与事件](../manual/language.md#原生控件的属性与事件) · [菜单形参](../manual/language.md#原生页面的选项菜单) | 核对同名成员、无参 getter、文本转换及 `MenuItem` 类型 |
| 核对运行使用的源码 | [标签与草稿恢复](../manual/phone-project.md#文件草稿与恢复) · [源码备份](../manual/phone-project.md#备份与移机) | 区分打开标签、关闭后保留的草稿和磁盘文件 |
| 生成 Lua 类型声明 | [列表与字典](../manual/language.md#列表与字典) · [回调与多返回值](../manual/language.md#回调与多返回值) · [跨文件类型](../manual/language.md#跨文件复用结构类型) | 区分 Lua 表与 Java 数组、首值与精确结果数量、纯类型导入与运行时模块加载 |
| 编写异步逻辑 | [任务契约](../language-runtime/04-async.md) | 签名、返回值、取消和失败分支 |
| Android 调用与打包 | [手机工程](../manual/phone-project.md) · [编译边界](../language-runtime/16-execution.md#java-源码接入边界) | 授权、工程字段、资源路径、宿主差异与 Java 限制 |
| 定位运行错误 | [运行输出](../manual/phone-project.md#第一次运行) · [脚本调试](../manual/phone-project.md#调试当前脚本和工程模块) | Android 与 Java 错误查运行输出，隔离脚本调试只使用本次 Lua 源码快照 |

核心速查保持短小。专题资料随对应开发者章节提取，只收录可用调用、禁止假设和最小示例。新增专题需接入示例检查和 IDE 目录，避免把规划接口混入代码生成上下文。

在仓库根目录执行 `python -I -B tests/check_nelua_api.py .` 可独立检查接口契约。它核对 TaskApi、ViewMethod、已收录的 LuaUi 公共方法签名及来源符号，不运行示例。修改后用 `./tools/render-nelua-help.ps1` 再生离线资产，再用 `-Check` 检查一致性。
