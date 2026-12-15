# NeLuaJ+ 文档总索引

## 先选工程版本

| 使用场景 | 入口 | 维护范围 |
| --- | --- | --- |
| 新版 NeLua 工程（开发中） | [开发者手册](./manual/README.md) | 从模板到运行，按任务讲解，标明实验能力 |
| 给代码助手提供上下文 | [AI 参考](./ai/README.md) | 可复制的最小示例、限制和常见误用 |
| 已发布的 LuaJ++ 工程 | [版本与签名](./RELEASE_NOTES.md) · [本地封存记录](language-runtime/legacy-freeze.md) | 以发行提交内的文档为准。下方旧 API 只适用于旧宿主 |
| 维护编译器和运行时 | [架构与验证](./language-runtime/README.md) | 语义、实现边界、测试证据与发布门槛 |

新版手册和 AI 参考的 Markdown 是 IDE 内置页的源文件。用 `pwsh -File tools/render-nelua-help.ps1` 生成，再加 `-Check` 校验同步。旧文档保留原路径，避免破坏历史链接。开发次序只在路线图维护，APK 哈希与验证条件只在对应验证记录维护。

## 当前版本与后续开发

| 想了解什么 | 从这里开始 |
|---|---|
| 本体 77、Standard 77 和 Builder 1.3.4 | [更新日志](../CHANGELOG.md) · [发版说明](./RELEASE_NOTES.md) · [签名与哈希](./HOME_VALIDATION.md#2026-12-14-本体与-standard-77-签名构建) |
| Runtime 是否含 Agent、MCP 或 Sora | [签名版底包对照](./RUNTIME_INVENTORY.md#签名版-77-的底包边界) |
| 共享前端、新编译器和 JVM 内核 | [语言与运行时、语法及首次预览目标](./language-runtime/README.md) · [验证入口](./MAINTENANCE.md#语言模块与运行时) |
| 变量、作用域和 AST 做到哪一步 | [现有分析能力与后续顺序](./IDE_DEPENDENCIES.md#光标处的变量分析) |
| 后续可能使用的开源库 | [候选和选用条件](./IDE_DEPENDENCIES.md#后续选型) |
| 恢复开发 | [路线图当前基线](./DEVELOPMENT_ROADMAP.md#压缩后从这里开始) · [按改动范围验证](./MAINTENANCE.md#编辑器按改动范围验证) |

## 使用 IDE、编写 Lua 应用

- [首页与工程管理（中文）](../app/src/main/assets/res/doc/home_zh.html) / [Home and projects (English)](../app/src/main/assets/res/doc/home_en.html)：创建、打开、搜索、会话、保存失败和改名恢复。
- [应用内 API 文档完整目录](../app/src/main/assets/res/doc/agent_docs.md)：LuaJ++、Java 互操作、资源、布局、网络和组件。HTML 在应用帮助页或本地浏览器阅读，GitHub 可能仅显示源码。
- [工程开发约定](../app/src/main/assets/res/doc/project_development.md)：供内置 Agent 与外部 MCP 共用的入口、模块、验证和打包参考。
- [LuaLayout AI 编写规范](../app/src/main/assets/res/doc/layout_ai.md)：单位、父容器、绑定表与布局检查的边界。
- 用户 Lua 工程的 APK 打包需要配套 Builder，不等同于构建 IDE 自身；见 [Builder 交接](./BuilderHandoff.md)。

## 构建、维护与验收

| 任务 | 入口 | 文档性质 |
|------|------|----------|
| 从源码构建 IDE、找 APK、维护版本号 | [BUILDING.md](./BUILDING.md) | 当前构建配方 |
| 修改前确认兼容性底线和验证范围 | [MAINTENANCE.md](./MAINTENANCE.md) | 维护约束 |
| 跑 Lua/JVM 测试、添加套件、查宿主桩限制 | [tests/README.md](../tests/README.md) | 测试说明与清单 |
| 验证首页、返回、主题重建、TalkBack 与分屏 | [HOME_VALIDATION.md](./HOME_VALIDATION.md) | 模拟器记录与剩余设备清单 |
| 更新内置二进制、核对来源与接管过滤 | [app/libs/README.md](../app/libs/README.md) | JAR 清单、未知来源与更新步骤 |
| 核对用户 APK、运行时依赖和独立底包前提 | [RUNTIME_INVENTORY.md](./RUNTIME_INVENTORY.md) · [盘点工具](../tools/runtime-audit/README.md) | R0 同条件实测、能力矩阵及回退方案 |

## 当前实现

| 文档 | 内容 |
|------|------|
| [HOME.md](./HOME.md) | 首页、编辑器交接、列表加载、状态恢复、工程改名与数据安全边界 |
| [PROJECT_TEMPLATES.md](./PROJECT_TEMPLATES.md) | 独立模板、生成器接口、扩展规则与产物验收 |
| [AIAgent.md](./AIAgent.md) | Agent 模块、工具注册与批准策略、协议、上下文、会话存储 |
| [TOOL_TASKS.md](./TOOL_TASKS.md) | 工具任务状态、超时取消、父子身份、迟到文件结果及诊断 |
| [FILE_MUTATIONS.md](./FILE_MUTATIONS.md) | 统一文件修改服务、版本校验、恢复日志、编辑器草稿与可靠性边界 |
| [MCP_SERVER.md](./MCP_SERVER.md) | 对外 MCP 服务、USB／无线 ADB、工程授权、代码搜索／读取、静态检查和事务工具 |
| [LuaLayout.md](./LuaLayout.md) | 布局表加载、属性解析、AI 静态工具与布局助手复用 |
| [LuaActivity.md](./LuaActivity.md) | 脚本宿主、独立 Globals、生命周期、平台 helper |
| [LuaJRuntime.md](./LuaJRuntime.md) | Java/Kotlin 桥接、动态加载、UTF-8、IO 与 runtime ABI 约束 |
| [BuilderHandoff.md](./BuilderHandoff.md) | IDE 与独立 Builder 的跨应用协议 |
| [AGENT_REFACTORING_MASTER.md](./AGENT_REFACTORING_MASTER.md) | Agent 重构范围、已实现机制、验证边界和开发接续 |

实现说明中的“后续方案”只表示候选工作，不因写在文档里就成为已交付能力。源码和针对当前版本的测试是核实依据；测试成功也不替代真机验收。

## 开发接续

- [编辑器实现](./HOME.md#sora-工作台试验)说明默认 Sora 与 LuaEditor 回退。[验证记录](./HOME_VALIDATION.md)按日期保留工程、设备、产物和未验范围。
- [工作台与 Builder 早期交接](./AGENT_REFACTORING_MASTER.md#工作台与-builder-交接)保留早期实现记录。版本和后续工作以本页顶部入口为准。
- [Agent／MCP 开发接续](./AGENT_REFACTORING_MASTER.md#下一轮接续)：四协议、工具目录、检查点、入站授权及代码阅读工具的当前基线；[下一轮优先项](./AGENT_REFACTORING_MASTER.md#下一轮优先项)记录真机验收范围。
- MCP 显示失败后仍等待时，按[入站回包](./MCP_SERVER.md#工具失败后助手仍在等待)或[内置 Agent 回合](./TOOL_TASKS.md#内置-agent-的工具与回合状态)的对应入口排查；[本地 APK](./AGENT_REFACTORING_MASTER.md#本地-apk)列出各验收包的构建时间。

## 历史设计与记录

以下文件保留原路径供旧链接和讨论引用，不作为当前实现规范，不按其中示例恢复已移除架构：

- [AGENT_REFACTORING_PLAN.md](./AGENT_REFACTORING_PLAN.md)：原始 Agent 重构目标。
- [AGENT_REFACTORING_RECORD.md](./AGENT_REFACTORING_RECORD.md)：阶段记录；其中早期“100%”等结论已由文件顶部警告限定。
- [PHASE_1_REFACTORING_SPEC.md](./PHASE_1_REFACTORING_SPEC.md)：第一阶段草案，部分示例并未落地。
- [PHASE_2_REFACTORING_SPEC.md](./PHASE_2_REFACTORING_SPEC.md)：已替代的混合容器方案，不能据此恢复旧消息容器。

## 文档维护规则

- README 负责项目介绍和导航；本文负责总索引；构建命令以 BUILDING 为主，兼容与验收约束以 MAINTENANCE 为主。
- 用户 API/操作说明放应用内帮助；模块内部设计放本目录；历史目标不能覆盖当前行为。
- 修改工具、套件、模块或文档文件时，同步相关索引并运行 `tests/check_documentation_inventory.ps1`；不要在介绍中手写易过期的测试/工具总数。
- 不删除其他人的未提交内容，不为整理文档批量改代码或移动运行时资源。项目设计背景 [PRODUCT.md](../PRODUCT.md) 不是 API 或兼容性契约。
