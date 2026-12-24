# IDE 迁移、调试与插件

[开发总览](08-framework.md) · [新版工作台](14-ide-product.md#android-工作台现状) · [旧版编辑器](../legacy/HOME.md) · [旧核心退出条件](02-compatibility.md#旧核心的维护与退出条件)

当前恢复路径详见 [B5 多标签草稿恢复](14-ide-product.md#b5-多标签草稿恢复)。本页保留 E、J 的早期分工。目标是让工程数据、文件恢复和编辑器分析在页面脚本出错时仍可工作。IDE 和用户工程分别持有运行状态与模块缓存。

**Legacy 77 图片预览。** 旧版图片预览已由 IDE 内的 [ZoomImageView](../../legacy/app/src/main/java/com/nekolaska/widget/ZoomImageView.kt) 接管，图片加载沿用宿主的 Coil 管线。[ImageViewport](../../legacy/app/src/main/java/com/nekolaska/widget/ImageViewport.kt) 独立处理缩放焦点、平移边界和尺寸变化。双击在适应窗口与放大之间切换，支持双指、拖动和鼠标滚轮。升级只清理 IDE 私有目录中长度和 SHA-256 都匹配旧发行文件的 PhotoView.dex，用户工程不受影响。

## 原生编辑器工作流

- [工作台](14-ide-product.md#android-工作台现状)支持在文件树或标签间切换，未保存修改保留为私有草稿。重开工程时恢复标签。检查、运行和打包读取所有打开的修改，不写回工程。 预览、跳转、引用及补全也读取相关草稿。运行与打包共用最近一次输出，点按结构化错误可定位，长按查看详情。
- 常用编辑操作按可用宽度展示，放不下的命令进入「更多操作」。短屏时工具行收起，编辑器设置可关闭底部符号栏。文件切换后只列出当前文件适用的命令。
- 首页「修复」读取恢复后的配置缓冲。工程检查、运行、打包和布局预览失败时可定位到当前修订的错误，跨文件核对磁盘版本或草稿指纹。修复提示在编辑后放弃旧错误位置，重试重新获取快照。运行仍需确认，保存由用户决定。
- 工程检查、直接试运行与导出均校验 `jvmModules` 中的文件。定位、布局预览和问题列表使用 UTF-16 偏移。
- `res/layout` 中的布局模块支持点按补全。候选根据父控件、已有属性和字段类型筛选。预览解析静态布局，不调用用户函数。文件问题与工程检查分别处理当前修订和工程快照。 可从预览或布局树打开属性表单，查看差异后把单个属性修改应用到源码。操作路径见[手机工程手册](../manual/phone-project.md#布局助手和编辑器设置)。
- 离线手册覆盖手机工程、语言、布局和 AI 参考。支持按章节搜索正文与代码，查询中的空格分隔多个同时匹配的关键词。阅读器只打开打包的章节，禁止外部网络和文件加载。

## 模块归属

- `:workspace-core` 持有文件事务、文档树、配置读写和锁。纯 JVM 测试随模块维护，Android 端使用系统 JSON。Standard 沿用原有源码排除范围。
- `:host-contract` 持有布局和 Java 匹配规则。独立宿主 JAR 自带规则，内嵌宿主通过模块依赖获得同一实现。
- `ide-editor` 按 main 和 android 分开编辑服务与宿主交互，`ide-workspace` 持有首页目录、历史、迁移和模板逻辑。两者是共用源码目录，暂时保留宿主内的 Kotlin 可见性。
- `ide-sora` 承载 Sora 适配与许可，`ide-content` 承载模板、编辑资源、索引和离线帮助。旧脚本适配 SoraPane、SoraViewport 和 MinimapViewport 留在 app。两宿主直接编译所需源码根，原生 IDE 只单独生成 AI 参考资产。

## 迁移顺序

下表记录旧入口迁移和退出条件。当前排期见[开发顺序](08-framework.md#接续位置)，界面见[工作台设计](14-ide-product.md)，功能取舍见[Legacy 对照](13-ide-inventory.md)。

[native-ide](../../apps/ide/build.gradle.kts) 是单独安装的 Debug 应用。ProjectsActivity 负责选择工作区与新建、迁移、导入导出。EditorActivity 通过 EditorSession 串行处理文件与私有草稿。SourcePane 接受类型化编辑命令和补全结果，旧脚本由 SoraPane 等适配器承接。新应用所有模块统一使用 APPLICATION 前端，工程检查复用同一份现代语法分析。入口详见[手机工程手册](../manual/phone-project.md)。

原生工程设置现已支持在当前缓冲中编辑可选权限。声明列表取自 ProjectConfig，表单应用时仍走一次可撤销的局部编辑，未保存前不修改工程文件。[HomeProjectDirectory](../../ide/workspace/src/main/java/com/nekolaska/home/HomeProjectDirectory.kt) 已接管首页工程目录扫描、配置探测、旧缓存失效标记和手动选目录校验。最近工程按打开顺序匹配扫描快照，去重后最多显示五项，保留有效的外部目录。HomeProjectHistory 继续读写 LuaKV 兼容记录。原生 IDE 的最近列表只接受当前工作区的直接子目录，共享目录的旧记录只读。

| 阶段 | 实施范围 | 允许清理旧实现的条件 |
| --- | --- | --- |
| 工程入口 | 先迁移工程识别、设置与配置编辑。底层复用文件版本、原子写入和冲突恢复 | 缺少旧配置时仍能打开新工程；旧工程迁移写入副本，取消和失败保留原件 |
| 原生工作流 | 已有多文档和设置，接下来联动原生控件类型、事件与生命周期提示 | 进入、返回、旋转、离页取消和异常恢复通过，页面无需直接访问 LuaActivity |
| 首页与编辑器 | 命令、会话、诊断和补全逐步改用原生数据对象。按功能拆分 Actions、Init 和全局状态 | Sora 独立完成打开、编辑、格式化、撤销、保存、定位与恢复，未保存缓冲和跨文件版本检查继续有效 |
| 启动与更新 | 在独立构建中以新宿主启动，直接读取预编译模块和只读资源。仅对确需真实路径的资源按需提取 | 冷启动、升级、中断恢复均不依赖旧解压目录，不覆盖用户数据 |
| 发行隔离 | 核对 IDE、Builder、Runtime 和导出 APK 的实际类、权限、资源、许可证及签名 | 两仓干净检出能完成相应构建，工具与用户应用无需旧 VM 启动 |

应用启动、文件和会话服务、Sora 集成由 Kotlin 或 Java 负责。适合脚本的工具页面可用 NeLua。迁移以完整功能为单位，避免仅为统一语言改写已有实现。

### 已有基础

- 新工程设置由 [NeLuaSettings](../../ide/editor/src/android/java/com/nekolaska/editor/NeLuaSettings.kt) 和 [ProjectSettingsDraft](../../ide/editor/src/main/java/com/nekolaska/editor/ProjectSettingsDraft.kt) 负责。表单只依赖原生宿主和文本快照。共享 JSON 检查器记录顶层值的 UTF-16 范围，编辑时保留未知字段、嵌套值和未修改的原始拼写。配置损坏时回到源码。旧版首页和编辑器通过 Lua 导航，原生版直接校验编辑修订并应用变更。旧工程继续使用原设置页。

- [EditorCompletion](../../ide/editor/src/main/java/com/nekolaska/editor/EditorCompletion.kt) 和 [NeLuaEditorTasks](../../ide/editor/src/android/java/com/nekolaska/editor/NeLuaEditorTasks.kt) 已分离部分旧桥接。补全 UI、菜单和其他旧回调仍需清点。布局补全样例见[控件与属性](11-layout-resources.md#控件与属性)。
- 保留自研前端、AST、IR、作用域和数据流分析、Sora 适配、[文件变更引擎](../legacy/FILE_MUTATIONS.md)、工程快照、签名及 APK 验证。历史设备记录继续标明对应版本。

## 旧实现退出清单

下表用于安排替换，不能据此直接删除文件。每次清理都要检查 Lua 字符串调用、反射、模板和构建脚本中的引用。

| 对象 | 去向与前置条件 |
| --- | --- |
| LuaJ++、编译器覆盖 JAR、旧动态类增强器 | Legacy 留存。新宿主和 Builder 独立运行后再移除。先验证[接口与类重写](10-host-interop.md#接口与类重写)的真实调用点 |
| LuaActivity、LuaApplication、全局控件表 | 按服务和页面拆解。注销监听、释放代理和回收页面后才能取消旧桥接 |
| task、xTask、Ticker 与旧 Adapter | 调度器、分页和控件注册接管调用方。核对同步返回、回调线程与列表复用 |
| LuaEditor、TextWarrior、旧编辑器试验变体 | 先完成 Sora 的关键操作及恢复对照。保留具有独立回归价值的探针 |
| 旧工程配置、IDE 底包导出 | 保留只读识别与迁移说明。按[配置兼容矩阵](09-project-build.md#工程配置)核验，禁止失败后换引擎重跑 |
| 零散 DEX、手工 JAR、旧工具库 | 按使用方清点来源、许可和替代依赖。先覆盖真实用途，再逐项移除。构建工具升级与功能迁移分开验证 |

## 调试与扩展

**先把错误带回正确的源码。** 统一运行、异步任务、Java 回调与构建错误的文件、行列、阶段及原因。保留原始错误、源码修订和后端映射。位置失效时显示错误文本，不盲跳其他文件。复用已有导航返回历史。

隔离 VM 已支持断点、栈帧、局部变量、有界 Table 展开、步入、越过、步出与停止确认。参见[工作台现状](14-ide-product.md#调试工作台现状)和[定向验证](06-validation.md#b25-调试架构收尾)。Java 与原生页面使用运行输出，只展示已有映射能证明的位置。条件断点、表达式求值与性能工具后置。

插件优先复用工程、编辑器和命令接口。先用一个可注册、可注销的内部命令验证生命周期、权限和版本边界，再考虑对外 API。插件不直接持有 Activity、控件或 VM 内部对象。旧二进制插件按[兼容策略](02-compatibility.md)处理。
