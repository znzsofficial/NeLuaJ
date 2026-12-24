# NeLuaJ+ 压缩后接手提示

2026-12-24。NeLua 0.1 Preview 内部开发。**接续 [B5 工程效率与 L6 测量](language-runtime/21-runtime-optimization.md#b5-与-l6-单文件重跑)**。[正式路线图](DEVELOPMENT_ROADMAP.md#当前工作顺序)维护排期，[原始十项目标](language-runtime/24-post-a8-plan.md#原始架构十项目标对照)记录取舍。

## 压缩后开始提示词

```text
继续 NeLuaJ+ 的 NeLua 0.1 Preview，从 B5 工程效率与 L6 单文件重跑测量开始。先读 AGENTS.md、docs/HANDOFF.md 开头和「本次压缩后的源码入口」、docs/DEVELOPMENT_ROADMAP.md 的「当前工作顺序」，以及 docs/language-runtime 下 06-validation.md 的「当前开发检查点」、21-runtime-optimization.md 的「B5 与 L6 单文件重跑」、24-post-a8-plan.md 的「原始架构十项目标对照」。

核对主仓和同级 NeLuaJ+Builder 的 HEAD、分支、工作树、暂存区、stash 和未跟踪文件。主仓在 bfdd52fd 之后有两轮 UI、B5 恢复和文档的独立检查点；以实际 HEAD 和对应的 Android CI 为准，不重复提交。Builder 基线 6470bda。保护同文草稿转干净时的导航匹配、磁盘冲突与另存保护。不要重做已验阶段。

直接做第一组测量：隔离工程、固定设备和本地 Debug 摘要，从纯 VM 无改动对照开始，修改一个非当前 Lua 模块的未保存草稿再运行，撤销重跑。记录快照、进程、编译复用、装载与首次可验证交互，对照用户代码摘要、界面结果及磁盘原件。优先复用 BuildReport，缺什么再补什么。再加资源变化、依赖删除、自动与显式选编。未测前不做跨进程磁盘缓存或调整默认 AOT。

测量后先做 B5 六本离线手册正文全原生化，见 14-ide-product.md 的「离线手册原生正文」。目前仍为 HTML + 受限 WebView，保留 Markdown 源稿、旧锚点、搜索、复制和续读。再按路线图推进受控自定义 View 小样、C1 余项、C2/C3 多页应用和独立安装升级，ARM64 由用户复核。保留 Lua 动态性、VM/JVM 双路径与原生控件写法，Java 混编按需维护。JitPack 后置，发行暂停。

C1 高频入口、L4 和 L5 已做分批验收，无需重跑或重新规划。独立任务用同模型子代理并行，主会话复核合稿后串行做最少必要验证，失败只补受影响范围。Windows 优先 PowerShell 7，经 tools/with-test-temp.ps1 使用 D 盘临时目录。涉及 Android 行为再复用 D 盘只读镜像，隐藏窗口和控制台，API 26 暂停，ARM64 由用户另测。中文更新验证记录和交接。保护两仓未提交及未跟踪文件、版本目录、wrapper、测试资产和用户工程。未经授权不清理、不改版本、不签名、不提交推送、不发布。
```

## 工作区与接续规则

主目录是 `C:\Users\NekoLaska\AndroidStudioProjects\NeLuaJ+`，同级 NeLuaJ+Builder 仅供 Legacy 对照。先读根目录 [AGENTS.md](../AGENTS.md)、[交接开头](HANDOFF.md#压缩后先读)、[单文件重跑](language-runtime/21-runtime-optimization.md#b5-与-l6-单文件重跑)和[源码与反例入口](HANDOFF.md#本次压缩后的源码入口)。按需查[验证索引](language-runtime/06-validation.md#验证索引)。旧批次、旧 OpenChamber 待办只供追溯，无需重建工作树。

先查两仓分支、HEAD、暂存区、未跟踪文件、工作树。旧基线仅供追溯，提交号与新增文件以实际工作区为准。不得切到干净副本覆盖当前工作区，不做 reset、clean、stash、批量恢复或格式化。保留版本目录、wrapper、测试资产和私有工程。未经明确授权不签名、改版本、提交、推送、归档或发布。只在新版 native-ide、内置 pack-ui、runtime-template 及对应共享模块上开发。

目录已迁移，[保留的快照](STRUCTURE.md#当前入口与验证范围)只覆盖迁移前状态。新版路径为 `apps/ide`、`ide/packager`、`apps/runtime-template`，旧应用在 `legacy/app`。接手时检查是否还有新的未跟踪实现。

1. L1 [跨文件类型](language-runtime/03-language.md#跨文件类型)按模块和导出名区分身份。工程检查重连草稿，类型导入不触发运行时加载。
2. L2 [同步 try](language-runtime/16-execution.md#同步-try)与 L3 [循环外数值输入](language-runtime/06-validation.md#l3-循环外数值输入)已定向验收。[L4 前的架构整理](DEVELOPMENT_ROADMAP.md#l4-前的架构整理)已定向验收，保留动态回退、源码行号和主线程限制。
3. C1 与 L4 沿用[原生控件、宿主回调](language-runtime/15-android-pages.md#c1-返回与宿主转发)和逐次按值选择重载。L5 的 [Task.gather](language-runtime/04-async.md#原生页面的-taskgather) 支持原生页组合、整组超时与主动取消，保留 Task.all 宿主请求语义。
4. [Java 平台](language-runtime/25-java-platform.md)按实际需求恢复。保留 ECJ 与 D8，不把未核准的 SDK 文件或衍生产物放进 IDE、用户包或仓库。其他事项见[待办归属](DEVELOPMENT_ROADMAP.md#跨阶段待办与暂缓项)。

保持单 IDE、三档 Runtime 和全 VM、自动部分 AOT、显式选编。不要重启独立 Builder、Agent/MCP 移植、完整泛型或性能微调。私有手写工程只用授权副本，训练数据不上传、不入仓。ARM64 由用户另测，API 26 已暂停，中文输入法用户已确认。

Windows 使用 PowerShell 7。JDK 21、SDK、D8、ECJ、AVD、测试日志位置和离线命令见 docs/HANDOFF.md。构建和设备任务串行，经 tools/with-test-temp.ps1 使用 D:/NeLuaJ-Test。按影响选 JVM 测试，涉及 Android 行为再集中用已有 AVD。检查 BUILD SUCCESSFUL 和 XML 报告，区分历史证据、增量复用与本轮实测。不要把内测 Debug 与旧 RC 混用。改手册后同步离线帮助。

请节省额度，缩小搜索输出，不重复跑全量验收。用中文简述改了什么、证据、仍有风险的边界和下一步。只更新相关文档与验证索引，不重复写整套规划。
