# NeLuaJ+ 压缩后接手提示

2026-12-24。NeLua 0.1 Preview 内部开发，发行暂停。**L5 原生页面组合、超时和主动取消已定向验收，接续 B5 多标签草稿恢复。** [正式路线图](DEVELOPMENT_ROADMAP.md#当前工作顺序)维护排期。

## 压缩后开始提示词

```text
继续 NeLuaJ+ 的 NeLua 0.1 Preview。先读 AGENTS.md，核对主仓与同级 NeLuaJ+Builder 的分支、HEAD、工作树、暂存区、stash 和未跟踪文件。阅读 docs/HANDOFF.md 开头及「本次压缩后的源码入口」、docs/DEVELOPMENT_ROADMAP.md 的「当前工作顺序」、docs/language-runtime/14-ide-product.md 的「B5 多标签草稿恢复」及 06-validation.md 的「B5 前的压缩点核对」「阶段 A8 MaterialLive」。

核对两仓 main 的 B5 前开发检查点，已提交的内容不要重复提交。直接开始 B5 第一批。先写定向反例。A8Live 曾在外部改写 main.lua 后从 16 个标签恢复为 15 个，补开后再次重启恢复 16 个，尚未证实丢稿。用隔离副本保留首次重开前的私有状态和磁盘基线。对照干净重启、混合未保存草稿、外改当前项和非当前项，区分旋转重连与进程重启。逐路径核对标签顺序、当前文件、选区、草稿正文、磁盘版本、冲突提示和另存结果。沿 EditorSession、DocumentDeck、DeckHistory、EditorDocuments、DraftJournal、DraftCopies、DocumentBinding、EditorTabs 定位根因。不要为凑齐 16 项放宽版本和覆盖保护。新版完成后再处理 JitPack 的 Lua 运行时和编译器库发布，方案见 docs/language-runtime/09-project-build.md。

C1 高频入口、L4 和 L5 已做分批验收，无需重跑或重新规划。独立任务用同模型子代理并行，主会话复核合稿后串行做最少必要验证，失败只补受影响范围。Windows 优先 PowerShell 7，经 tools/with-test-temp.ps1 使用 D 盘临时目录。涉及 Android 行为再复用 D 盘只读镜像，隐藏窗口和控制台，API 26 暂停，ARM64 由用户另测。中文更新验证记录和交接。保护两仓未提交及未跟踪文件、版本目录、wrapper、测试资产和用户工程。未经授权不清理、不改版本、不签名、不提交推送、不发布。
```

## 工作区与接续规则

主目录是 `C:\Users\NekoLaska\AndroidStudioProjects\NeLuaJ+`，同级 NeLuaJ+Builder 仅供 Legacy 对照。先读根目录 [AGENTS.md](../AGENTS.md)、[交接开头](HANDOFF.md#压缩后先读)、[B5 恢复设计](language-runtime/14-ide-product.md#b5-多标签草稿恢复)和[源码与反例入口](HANDOFF.md#本次压缩后的源码入口)。按需查[验证索引](language-runtime/06-validation.md#验证索引)。旧批次、旧 OpenChamber 待办只供追溯，无需重建工作树。

先查两仓分支、HEAD、暂存区、未跟踪文件、工作树。阶段提交前的基线分别为 96725f1 和 cf3e54e，当前提交号以实际工作树和远端为准。不得切到干净副本覆盖当前工作区，不做 reset、clean、stash、批量恢复或格式化。保留版本目录、wrapper、测试资产和私有工程。未经明确授权不签名、改版本、提交、推送、归档或发布。只在新版 native-ide、内置 pack-ui、runtime-template 及对应共享模块上开发。

目录已迁移，[保留的快照](STRUCTURE.md#当前入口与验证范围)只覆盖迁移前状态。新版路径为 `apps/ide`、`ide/packager`、`apps/runtime-template`，旧应用在 `legacy/app`。接手时检查是否还有新的未跟踪实现。

1. L1 [跨文件类型](language-runtime/03-language.md#跨文件类型)按模块和导出名区分身份。工程检查重连草稿，类型导入不触发运行时加载。
2. L2 [同步 try](language-runtime/16-execution.md#同步-try)与 L3 [循环外数值输入](language-runtime/06-validation.md#l3-循环外数值输入)已定向验收。[L4 前的架构整理](DEVELOPMENT_ROADMAP.md#l4-前的架构整理)已定向验收，保留动态回退、源码行号和主线程限制。
3. C1 与 L4 沿用[原生控件、宿主回调](language-runtime/15-android-pages.md#c1-返回与宿主转发)和逐次按值选择重载。L5 的 [Task.gather](language-runtime/04-async.md#原生页面的-taskgather) 支持原生页组合、整组超时与主动取消，保留 Task.all 宿主请求语义。
4. [Java 平台](language-runtime/25-java-platform.md)按实际需求恢复。保留 ECJ 与 D8，不把未核准的 SDK 文件或衍生产物放进 IDE、用户包或仓库。其他事项见[待办归属](DEVELOPMENT_ROADMAP.md#跨阶段待办与暂缓项)。

保持单 IDE、三档 Runtime 和全 VM、自动部分 AOT、显式选编。不要重启独立 Builder、Agent/MCP 移植、完整泛型或性能微调。私有手写工程只用授权副本，训练数据不上传、不入仓。ARM64 由用户另测，API 26 已暂停，中文输入法用户已确认。

Windows 使用 PowerShell 7。JDK 21、SDK、D8、ECJ、AVD、测试日志位置和离线命令见 docs/HANDOFF.md。构建和设备任务串行，经 tools/with-test-temp.ps1 使用 D:/NeLuaJ-Test。按影响选 JVM 测试，涉及 Android 行为再集中用已有 AVD。检查 BUILD SUCCESSFUL 和 XML 报告，区分历史证据、增量复用与本轮实测。不要把内测 Debug 与旧 RC 混用。改手册后同步离线帮助。

请节省额度，缩小搜索输出，不重复跑全量验收。用中文简述改了什么、证据、仍有风险的边界和下一步。只更新相关文档与验证索引，不重复写整套规划。
