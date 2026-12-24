# NeLua 开发者手册

IDE「参考」与编辑器「光标处帮助」共用手册。维护正文请修改本目录的 Markdown。首次执行 `./tools/render-nelua-help.ps1 -Install`，之后通过 `./tools/render-nelua-help.ps1` 离线更新资产，使用 `-Check` 运行生成器测试并检查同步状态。需要 Python 3.10+，用户手机无需安装。

六本手册由原生控件离线显示。代码和宽表格可横向滚动，「复制代码」保留原始缩进。运行时 API 的单个条目可复制对应的 JSON 契约。「继续阅读」会返回最近的章节和阅读位置。

生成工具从本目录的四份正文、[AI 速查](../ai/NELUA.md)和 [API 契约](../ai/api.json)生成六份带版本的 JSON，放在 `apps/ide/src/main/assets/res/doc/`。旧 `.html#…` 标识保留给书签和章节链接。只维护源稿，更新后连同生成文件一起核对。

迁移已有工程可直接查 [Legacy LuaActivity 和全局 API 对照](legacy-api.md)，包括原生控件、页面回调、线程、网络、文件和暂缺工具。

使用原生预览版时，从[在手机上开发 NeLua 工程](phone-project.md)开始。原生页面异常见[第一次运行](phone-project.md#第一次运行)，断点、步进与变量树见[调试当前脚本和工程模块](phone-project.md#调试当前脚本和工程模块)。重新打开工程时查看[标签与草稿恢复](phone-project.md#文件草稿与恢复)，换机前查看[源码备份](phone-project.md#备份与移机)。

适用于新版 NeLua 工程。先读[语言入门与布局预览](language.md)，以新建工程中的计数器为起点。手机打包使用 IDE 内置打包器，导出的 APK 可独立安装。旧 LuaJ++ 工程见[发行记录](../legacy/RELEASE_NOTES.md)。

处理一组数据时，Lua 表的类型标注、缺项与删除见[列表与字典](language.md#列表与字典)；调用 Java 时的数组、List 和从 0 开始的下标见[数组和列表](language.md#数组和列表)。同步循环的选编范围见[指定 JVM 模块](phone-project.md#指定-jvm-模块实验)。

编写布局时可查[控件属性参考](layout-reference.md)。先按控件名找可用属性，再看[父容器如何决定子项尺寸](layout-reference.md#子项尺寸)，最后核对[属性值、资源和样式](layout-reference.md#属性值与资源)。

跨模块复用数据结构见[导出类型与别名](language.md#跨文件复用结构类型)。函数参数和结果数量见[回调与多返回值](language.md#回调与多返回值)。处理失败、返回和资源释放见[错误与退出清理](language.md#分开处理错误与退出清理)。

使用真实 Android 控件时，先看[原生页面入口](language.md#原生页面入口)和[多方法监听器](language.md#原生滑块与多方法监听器)。[列表详情示例](../../tests/runtime/pipeline/ProbeL4/main.lua)演示 `ListView`、文本重载、换绑和解绑。工程子页之间传值见[页面跳转与进度保存](language.md#页面跳转与进度保存)。

## 接口契约与布局助手

需要查返回值、线程或异常时，直接使用 IDE「参考 → 运行时 API」。该参考由[结构化契约](../ai/api.json)生成。入门章节提供完整场景，接口参考只陈述调用约束与示例。布局助手中可按 ID、控件或内容查找节点，按中文或属性名筛选字段。在确认改动前点「预览」可查看候选布局，只有「应用到源码」会修改当前缓冲。

## 原生页面常用操作

- [读取和写入 Java 属性](language.md#原生控件的属性与事件)：何时使用 `getX`、`isX` 或显式方法。
- [系统返回与工具栏返回按钮](language.md#原生页面的系统返回) · [创建菜单和处理点击](language.md#原生页面的选项菜单)。
- [获取外部 Activity 结果](language.md#原生页面的外部-activity-结果) · [选择和读取文档](language.md#页面请求)。
- [同时等待多个异步函数并设置整组超时](language.md#原生页面同时等待多个异步函数) · [用双参数 Task.launch 启动和取消组合](language.md#用普通监听器启动和取消组合)。
