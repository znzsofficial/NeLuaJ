# NeLuaJ+ 压缩后接手提示

2026-12-24。内部开发，公开发行暂停。[执行顺序](DEVELOPMENT_ROADMAP.md#当前工作顺序) · [工作区和源码](HANDOFF.md#压缩后先读) · [原生入口与响应式设计](language-runtime/26-native-ui.md) · [验收证据](language-runtime/06-validation.md#当前开发检查点)。

## 压缩后开始提示词

```text
继续 NeLuaJ+ 的 NeLua 0.1 Preview 开发，中文交流。先读 AGENTS.md、docs/OPENCODE.md、docs/HANDOFF.md 的开头、源码入口与本机环境、docs/DEVELOPMENT_ROADMAP.md 的当前工作顺序、docs/language-runtime/26-native-ui.md 和 06-validation.md 的当前开发检查点。无需重新规划。

先核对两仓实际 HEAD、分支、工作树、暂存、stash、未跟踪文件和跟踪差异。主仓 main 527b9d6e 的 CI 51566990012 已通过；同级 NeLuaJ+Builder main 6470bda。此后的开发检查点包含 B5 分段测量、原生手册、Legacy 资产迁移和 L4 自绘 View。核实当前 HEAD 与对应 CI，不重复提交，保留后续本地改动与新增文件。按各批记录复用验收结果。

直接做第一批：收整原生开发入口，复用 PageDrawable 补 LuaDrawable(function(canvas, paint, width, height) ... end)，兼容双参数。保留 ui.drawable(function(canvas, width, height) ... end) 的原回调顺序、协程页调度、旧建树和列表入口。优先 activity、loadlayout、screen.show、真实控件属性与事件。先核对实际调用和权限，按原生页与协程页区分推荐和兼容，不批量删 API。补 IDE 提示、手册、AI 契约、生成与定向验证。

后续依次做 Java 属性元数据首批、C1 生命周期与分享及 URI 授权、C2 前最小响应式原型、C2 真实应用对照、按证据深化类型与继承、C3、D。响应式拟用局部别名 local state, bind = screen.state, screen.bind，普通函数返回原生布局表，按属性单向更新，挂起前合并、关页解绑。尚未实现，不提前写入公开契约。保留 VM/JVM 双路径和 Lua 动态语义，不引入 Compose、虚拟树、全量 SSA、第三后端，不改默认 AOT 或新增磁盘缓存。JitPack 留到新版主体完成后。

独立改动优先同模型子代理并行，主会话复核合稿后串行做最少必要验证。Windows 用 PowerShell 7 和 tools/with-test-temp.ps1，D 盘已有只读 Android 镜像，隐藏窗口与控制台，API 26 暂停，ARM64 由用户复测。每批同步交接、路线图和验证记录。保护两仓工作、版本目录、wrapper、测试资产和用户工程。未经新授权不清理、不改版本、不签名、不提交推送、不打标签或发布。
```

## 工作区与接续规则

主目录是 `C:\Users\NekoLaska\AndroidStudioProjects\NeLuaJ+`，同级 NeLuaJ+Builder 仅供 Legacy 对照。先读根目录 [AGENTS.md](../AGENTS.md)、[交接开头](HANDOFF.md#压缩后先读)、[原生开发入口](language-runtime/26-native-ui.md#原生入口收整)和[源码与反例入口](HANDOFF.md#本次压缩后的源码入口)。按需查[验证索引](language-runtime/06-validation.md#验证索引)。旧批次、旧 OpenChamber 待办只供追溯，无需重建工作树。

先查两仓分支、HEAD、暂存区、未跟踪文件、工作树。旧基线仅供追溯，提交号与新增文件以实际工作区为准。不得切到干净副本覆盖当前工作区，不做 reset、clean、stash、批量恢复或格式化。保留版本目录、wrapper、测试资产和私有工程。未经明确授权不签名、改版本、提交、推送、归档或发布。只在新版 native-ide、内置 pack-ui、runtime-template 及对应共享模块上开发。

目录已迁移，[保留的快照](STRUCTURE.md#当前入口与验证范围)只覆盖迁移前状态。新版路径为 `apps/ide`、`ide/packager`、`apps/runtime-template`，旧应用在 `legacy/app`。接手时检查是否还有新的未跟踪实现。

1. L1 [跨文件类型](language-runtime/03-language.md#跨文件类型)按模块和导出名区分身份。工程检查重连草稿，类型导入不触发运行时加载。
2. L2 [同步 try](language-runtime/16-execution.md#同步-try)与 L3 [循环外数值输入](language-runtime/06-validation.md#l3-循环外数值输入)已定向验收。[L4 前的架构整理](DEVELOPMENT_ROADMAP.md#l4-前的架构整理)已定向验收，保留动态回退、源码行号和主线程限制。
3. C1 与 L4 沿用[原生控件、宿主回调](language-runtime/15-android-pages.md#c1-返回与宿主转发)和逐次按值选择重载。L5 的 [Task.gather](language-runtime/04-async.md#原生页面的-taskgather) 支持原生页组合、整组超时与主动取消，保留 Task.all 宿主请求语义。
4. [Java 平台](language-runtime/25-java-platform.md)按实际需求恢复。保留 ECJ 与 D8，不把未核准的 SDK 文件或衍生产物放进 IDE、用户包或仓库。其他事项见[待办归属](DEVELOPMENT_ROADMAP.md#跨阶段待办与暂缓项)。

保持单 IDE、三档 Runtime 和全 VM、自动部分 AOT、显式选编。不要重启独立 Builder、Agent/MCP 移植、完整泛型或性能微调。私有手写工程只用授权副本，训练数据不上传、不入仓。ARM64 由用户另测，API 26 已暂停，中文输入法用户已确认。

Windows 使用 PowerShell 7。JDK 21、SDK、D8、ECJ、AVD、测试日志位置和离线命令见 docs/HANDOFF.md。构建和设备任务串行，经 tools/with-test-temp.ps1 使用 D:/NeLuaJ-Test。按影响选 JVM 测试，涉及 Android 行为再集中用已有 AVD。检查 BUILD SUCCESSFUL 和 XML 报告，区分历史证据、增量复用与本轮实测。不要把内测 Debug 与旧 RC 混用。改手册后同步离线帮助。

请节省额度，缩小搜索输出，不重复跑全量验收。用中文简述改了什么、证据、仍有风险的边界和下一步。只更新相关文档与验证索引，不重复写整套规划。
