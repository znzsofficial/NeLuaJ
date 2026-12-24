# NeLuaJ+ 文档索引

## 新版 NeLua

新版从 `apps/ide`（`:native-ide`）进入，IDE 内置运行和打包。维护同一项内容时只更新下表对应的正文，其他页面链接到该处。

| 要做什么 | 入口 |
| --- | --- |
| 写应用、查配置与示例 | [开发者手册](./manual/README.md) · [Agent / MCP 参考](./ai/README.md) |
| 了解候选版本、更新日志与已知限制 | [NeLua IDE 0.1 Preview](./PREVIEW_0_1.md) |
| 压缩后接手、核对环境与授权 | [开始提示词](OPENCODE.md#压缩后开始提示词) · [开发交接](./HANDOFF.md) · [本地包与 CI 范围](language-runtime/06-validation.md#当前开发检查点) |
| 下一批原生开发入口 | [收整 ui 与 LuaDrawable](language-runtime/26-native-ui.md#原生入口收整) · [响应式设计稿](language-runtime/26-native-ui.md#推荐的响应式写法) · [L4 受控 View 验收](language-runtime/06-validation.md#l4-受控绘制-view) |
| B5 原生手册与测量 | [正文迁移](language-runtime/14-ide-product.md#离线手册原生正文) · [重跑测量方案](language-runtime/21-runtime-optimization.md#b5-与-l6-单文件重跑) · [源码与回归入口](HANDOFF.md#本次压缩后的源码入口) |
| 核对原始技术目标 | [十项对照](language-runtime/24-post-a8-plan.md#原始架构十项目标对照) · [任务取舍](DEVELOPMENT_ROADMAP.md#评审后的四项取舍) · [受控子类原型范围](language-runtime/10-host-interop.md#受控子类首个验证场景) |
| 界面与草稿恢复 | [两轮 UI](language-runtime/14-ide-product.md#新版-ide-界面改进) · [恢复源码](language-runtime/14-ide-product.md#b5-多标签草稿恢复) · [设备重开与同文修复](language-runtime/06-validation.md#b5-设备重开与同文草稿) |
| 核对原生页面与 Java 桥 | [返回与菜单](language-runtime/15-android-pages.md#c1-返回与宿主转发) · [外部 Activity](language-runtime/15-android-pages.md#通用外部-activity-结果) · [属性读取](language-runtime/10-host-interop.md#原生属性读取与菜单形参) · [ProbeL4](../tests/runtime/pipeline/README.md#原生列表与详情) |
| 核对原生页面异步 | [组合等待](language-runtime/04-async.md#原生页面的-taskgather) · [超时与主动取消](language-runtime/04-async.md#整组超时与主动取消) · [ProbeL5](../tests/runtime/pipeline/README.md#原生异步函数组合) |
| 核对 Lua 语法与类型 | [列表与字典](language-runtime/03-language.md#lua-容器标注) · [列表迭代推断](language-runtime/03-language.md#列表迭代推断) · [回调与返回元组](language-runtime/03-language.md#函数签名与返回元组) · [跨文件类型](language-runtime/03-language.md#跨文件类型) |
| 查阅三批架构调整 | [兼容展开](language-runtime/05-compiler.md#分析与兼容展开) · [绑定类型](language-runtime/05-compiler.md#结构化类型与绑定-ir) · [JVM 发射](language-runtime/05-compiler.md#jvm-调用计划与发射) |
| 核对编译与执行 | [同步泛型循环](language-runtime/16-execution.md#同步泛型循环) · [同步 defer](language-runtime/16-execution.md#同步-defer) · [同步 try](language-runtime/16-execution.md#同步-try) · [循环外数值输入](language-runtime/16-execution.md#循环外数值输入) |
| 维护 Java 混编 | [P1–P5](DEVELOPMENT_ROADMAP.md#java-编译平台-p1p5) · [平台实验](language-runtime/25-java-platform.md) · [B3 原排期与后续](DEVELOPMENT_ROADMAP.md#b3-分批与完成条件) |
| 核对调试器与剩余事项 | [B2 实现](language-runtime/14-ide-product.md#调试工作台现状) · [B2.5 验证](language-runtime/06-validation.md#b25-调试架构收尾) · [跨阶段待办](DEVELOPMENT_ROADMAP.md#跨阶段待办与暂缓项) |
| 复核产品差距、交给 OpenCode | [A8 后复盘](language-runtime/24-post-a8-plan.md) · [OpenCode 提示词](./OPENCODE.md) |
| 确定工作顺序、完成条件与后置事项 | [开发路线图](./DEVELOPMENT_ROADMAP.md#当前工作顺序) |
| 对照最初语法设计与当前写法 | [新增 10 项与旧写法 12 项](language-runtime/03-language.md#最初需求逐项对照) · [后续语言工作](language-runtime/03-language.md#原案之外的语言工作) |
| 查语言、编译器、宿主和工作台实现 | [研发索引](./language-runtime/README.md) |
| 构建 IDE、运行测试 | [单包复现](language-runtime/09-project-build.md#单包复现) · [测试清单](../tests/README.md) · [按需验证](HANDOFF.md#按需验证) |
| 核对 APK、设备条件与实测结果 | [验证索引](language-runtime/06-validation.md#验证索引) · [工作台操作对照](language-runtime/design/b2.md) |
| 判断能否公开发布 | [首版发行条件](language-runtime/07-preview.md#发布前仍需闭环) |
| 新版完成后发布 Lua 与编译器依赖 | [JitPack 候选产物、依赖隔离与消费验证](language-runtime/09-project-build.md#新版完成后的-jitpack-库发布) |

## 工程与历史资料

[工程结构与迁移记录](./STRUCTURE.md) · [Legacy 77 与独立 Builder](./legacy/README.md)

## 文档维护规则

- 新版随包内容以 `manual/`、`ai/` 的手册正文及 [api.json](ai/api.json) 为源。运行 `pwsh -File tools/render-nelua-help.ps1` 生成六份章节 JSON，追加 `-Check` 校验同步。生成文件不单独编辑。
- 用户 API 和操作说明放应用内帮助；模块内部设计放研发文档。历史记录标明批次，排期只在路线图维护。
- 手册后续按工程与布局、页面与异步、数据与 Android、打包与迁移四类逐步拆分。各节给出操作、预期结果、适用宿主和失败处理；完整示例只维护一份，契约另按接口检索。
- 修改工具、套件、模块或文档文件时，同步相关索引并运行 `tests/check_documentation_inventory.ps1`；不要在介绍中手写易过期的测试/工具总数。
- 不删除其他人的未提交内容，不为整理文档批量改代码或移动运行时资源。项目设计背景 [PRODUCT.md](../PRODUCT.md) 不是 API 或兼容性契约。
