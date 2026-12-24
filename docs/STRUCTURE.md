# 工程结构与 Legacy 归属

## 当前入口与验证范围

### 2026-12-23 阶段复核

|阶段|当前结构|保留边界|
|---|---|---|
|R2|[旧宿主](../legacy/README.md)移至 `legacy/app`。共享运行器独立，14 个测试文件迁入新版 IDE|旧方言和宿主集成留在旧模块；[七份模板样本](../tests/fixtures/legacy-templates/README.md)单独保留|
|R3|新版按六个领域归组，保留逻辑模块名与包名|独立实验入口 `apps/runner-experiment` 经 `neluaHostJar` 启用，共享实现位于 `runtime/runner-shared`|
|R4|默认加载 `:native-ide`；`-PneluaNativeIde=false` 关闭 IDE。旧版通过 `:app:` 任务、`-PneluaLegacy=true` 或隔离探针启用|两版同跑需显式开启新版；旧版构建仅手动触发，日常 CI 保留离线帮助检查|
|R5|[历史文档](legacy/README.md)集中至 `docs/legacy`。旧版版本文件、18 个发布目录文件与 9 个签名输出文件已和快照逐件核对|旧发布基线独立保存，未删除旧源码。来源不明的本地参考资料留原地|

同级 Builder 维持原仓。手动对照工作流用 [legacy-builder-inputs.ps1](../tools/legacy-builder-inputs.ps1) 向空目录提供旧版所需的 VM 输入，`neluaCheckout` 指向该目录。已在本机核对 73 份指纹输入和宿主 JAR 与 `nelua-phone-builder.jar` 内标记一致；未启动已取消的两仓联建，未跑远程 CI。

`D:/NeLuaJ-Test/structure-20261222-230326/` 的 snapshot 和 restore 已按 SHA-256、文件数与 Git 状态核验（主仓 45065、Builder 8633）。经授权清理试恢复副本，保留 snapshot 和校验清单。仅供本机恢复，不上传。

`ref/` 归类为本地不可分发参考资料，继续由 Git 忽略，无构建入口。`classes.jar` 含 AndEngine、Mozilla、LuaJ、jsoup、AndroLua 等多个包，未见归档内 LICENSE、NOTICE 或 pom.properties，不能据包名认定授权。六份 Java 中仅 `LuaC.java` 与 `LuaString(2).java` 有 Luaj.org 版权头。七份原件的摘要见本地 `NeLuaJ+.sha256`，未确认来源前不复制进可分发目录。

2026-12-23 R6：`D:/NeLuaJ-Test/preview-1218/stageA-r6.log` 中语言、编译器、runtime-core、runtime-host、phone-build、embedded-runner、pack-ui 测试和 IDE Debug 组装完成，IDE 单测 434 项中 8 项失败。修复帮助路径、整数类型预期并拆分方言测试后，`stageA-r6-focus.log` 构建成功，XML 核对 NativeCompletionTest 15、HelpBookTest 5、LegacyModuleCompletionTest 2 全通过，零跳过。旧版无标记 Lua 转发仍由 Legacy 覆盖，新版验证直接模块返回契约。Debug APK 复用已有产物。未重跑全部 IDE 测试，未实测配对 CI、设备内打包与安装。

### R6 目录收尾验证

2026-12-23，`D:/NeLuaJ-Test/preview-1218/` 下 `stageA-default-ide.log` 确认默认注册 `:native-ide`、不注册 `:app`，Debug 组装与编译器 JAR 任务成功。迁入旧测试后修正模板路径、16 标签边界、诊断格式与方言断言。`stageA-structure-jvm.log` 中 Legacy 三组定向测试 12 项通过；新版剩一处旧文案断言，改为验证 `await file.save(name, text)` 和二进制迁移提示。`stageA-structure-final.log` 默认入口新版 IDE 全部 537 项通过。两套 XML 均零失败、零错误、零跳过。

工作树源码审计、文档清单 1360 处引用、离线帮助与 API 同步检查通过，打包和发布审计工具测试 15 + 4 项通过。未执行索引一致性检查、Legacy 全套构建、历史 Builder 联建或远程 CI。下方设备记录来自本轮旧目录隔离前，未重复执行。

### R6 独立应用复测

2026-12-23 Android 16 只读模拟器通过。第一次样例直接引用未提供的全局 `activity`，`main.lua:2` 构造按钮时 Context 为空。按[同步按钮实验](manual/language.md#同步按钮实验)设置 `trustedJava`、`experimentalSyncUi` 并在返回函数中使用 `ui.activity()`。IDE 内置打包后取出 APK，停止 IDE，通过 ADB 安装，从应用抽屉点击 R6Mobile，按钮从 `R6 Ready` 切换为 `R6 Passed`。未改运行时代码。证据：`D:/NeLuaJ-Test/preview-1218/r6final.log` 和 `auto-aot/stageA-55306ec4-e3ed-4091-b726-20d952ae4975/`。本次未验证系统安装器界面、升级或历史 Builder 配对 CI。

## 迁移前记录

以下直到文末均为 2026-12-22 的 R1 历史清单，包括当时的建议、未完成事项和恢复预案。迁移、试恢复和授权清理的实际结果见[当前入口](#当前入口与验证范围)及[工作区交接](HANDOFF.md#目录与-legacy)。不要按本节再次搬迁、备份或清理。

2026-12-22，修改本文与交接前。主仓 `main@96725f1`（修改 249、删除 112、未跟踪 1006），Builder `main@cf3e54e`（13、2、24）。两仓各一个工作树，暂存区为空；本地 `legacy` 分支分别指向 `aea3f5e`、`8613a45`。见[发布基线](language-runtime/legacy-freeze.md)。尚未备份当前工作树。下表 M/D/U 为修改、删除、未跟踪文件数，省略零项；忽略文件另列。目标均为建议，尚未搬迁。

## 主仓路径表

验证列用当前模块名：J 为对应模块 `test`，A 为 `testDebugUnitTest`，I 为 `native-ide` 单测、Debug 组装与运行，P 为内置打包并安装独立应用，L 为旧 `app` 单测与 Standard/Debug 组装。第一轮保留包名与逻辑模块名。消费者包含直接读取源码、资源或测试输入的情况。

|路径|状态|归属、职责与消费者|建议目标及验证|
|---|---|---|---|
|`native-ide`|U236|新版 IDE，依赖嵌入运行、编辑器、打包器|`apps/ide`，I，核对 CI 产物路径|
|`runtime-template`|U5|新版独立应用壳，pack-ui 按配置取用|`apps/runtime-template`，P，保留宿主源集|
|`ide-editor`|U83|共享分析与布局，app、Standard 部分、native-ide|`ide/editor`，I/L，先移测试|
|`ide-workspace`|U10|共享工程操作，app、native-ide|`ide/workspace`，I/L|
|`ide-sora`|U25|共享编辑器适配及声明，两 IDE|`ide/sora`，I/L，核对 NOTICE|
|`ide-content`|U39|共享模板、资源，两 IDE 及 compiler 输入|`ide/content`。B5 后手册分属 `apps/ide/src/main/assets/res/doc`（原生 JSON）和 `legacy/app/src/main/assets/res/doc`（旧版 HTML 与目录）|
|`pack-ui`|U47|新版打包界面，由 native-ide 使用|`ide/packager`，A/P，保留本地 libs|
|`language`|M26 U16|共享词法和语言前端，IDE、编译链、Standard|`language/frontend`，J/L|
|`application-frontend`|M1 U6|共享应用前端，IDE、编译链和 app|`compiler/application`，J/I|
|`compiler`|M20 D6 U54|新版编译与多后端验证，读取模板和示例|`compiler/vm` 暂定，J，先核对非 VM 职责|
|`class-compiler`|U15|新版 Class/AOT，compiler 使用|`compiler/jvm`，J|
|`java-compiler`|U12|新版 Java 编译，phone-build 条件使用|`compiler/java`，J/P，复核 ECJ/D8 开关|
|`phone-compiler`|M1 U17|新版手机编译，IDE、Class 与构建链|`compiler/phone`，J/I|
|`phone-build`|U15|新版产物编排，pack-ui、运行器|`compiler/android`，J/P|
|`resource-linker`|U5|新版资源链接，pack-ui、运行器|`compiler/resources`，J/P|
|`runtime-core`|M32 D2 U16|新版 VM，宿主、compiler、Android 源集|`runtime/core`，J，保留许可资源|
|`runtime-host`|M28 D1 U87|共享宿主，运行器、模板、app 布局与配置|`runtime/host`，J/I/P/L|
|`runtime-android`|U7|新版宿主产物，运行器与模板|`runtime/android`，I/P，检查 ART 输入|
|`runtime-async`|M2|新版异步，宿主与轻任务|`runtime/async`，J|
|`light-task`|U4|新版轻任务，宿主与 compiler|`runtime/light-task`，J|
|`embedded-runner`|M2 U4|共享内置运行器，native-ide、可选 app Debug|`runtime/runner`，A/I，先处理共享 Activity|
|`nelua-runner`|M3 U2|共享运行源码及条件独立入口|先保留，抽出 `runtime/runner-shared` 后验证两入口|
|`workspace-core`|U25|共享文件事务，IDE、app、Standard|`core/workspace`，J/I/L|
|`project-config`|U2|新版工程配置，运行器与打包器|`core/project`，I/P|
|`host-contract`|U26|共享宿主协议，编译器、运行时、两 IDE|`core/host-contract`，J/I/P|
|`app`|M73 D103 U33|Legacy 宿主及共享能力回归测试|原地保留，见下，L|
|`ref`|忽略|未确认，未发现明确构建路径引用|原地保留，查来源、许可和摘要|
|`samples`|M1 U19|新版 lua-cards 为 IDE 输入，lua-releases 为编译测试输入|保留，I、compiler J|
|`tests`|M25 U46|共享，旧 Lua 套件、运行时 ART 与 Android 探针|保留，区分旧脚本和运行时验证|
|`tools`|M3 U110|共享，运行审计、Java 平台与探针、帮助生成|保留，核对脚本路径及 `render-nelua-help.ps1 -Check`|
|`docs`|M26 U33|共享，manual、ai、language-runtime 及历史记录|保留，链接与离线帮助检查|
|`gradle`|U3|共享，wrapper、版本目录、手机工具链和旧 runtime-patch|保留，核对工具链配对、旧补丁任务|
|`.github`|M1 U3|共享，两条构建链、上传路径|保留，核对任务、报告、APK 路径|
|`.git`|本地|版本历史和索引|不移动，核对分支与状态|
|`.idea`、`.vscode`|忽略|本地编辑器配置|不移动，重新导入检查|
|`.gradle`、`.kotlin`、`build`|忽略|本机构建状态与输出|不清理，产物另核对|

根文件：`.gitattributes`、`.gitignore`、两份 README、`settings.gradle.kts` 已改，`AGENTS.md` 未跟踪。保留根构建、wrapper、许可证、产品与变更记录及本地 `local.properties`。`language`、`compiler` 先逐项移模块文件到新子目录，避免把父目录移进自身；排除本地构建输出。路径变更与引用更新同批落地。

## R2 之前的证据和边界

- `app` 的 103 个删除项按文件名查当前树：ide-editor 41、ide-sora 22、ide-content 12、workspace-core 10、runtime-host 1、app 内改路径 16、已退役 PhotoView.dex 1。排除多候选模板和翻译 7 项及 DEX 后，95 项唯一同名文件按行比较只有 21 项文本相同，74 项有差异。未判定行为等价。图片替代见 [IDE 工具](language-runtime/12-ide-tools.md) 与 `RetiredBundledAssetsTest`。
- `app` 新文件 33 个：legacyEditor 的 EditorDialect 与新版同名，保留分开；main 的 LegacyBufferParser、LegacyNavigation、12 个布局实现、ImageViewport 和 ZoomImageView；test 的 16 项中，优先检查 EditorTextTools、LayoutAssistance、LayoutEdits、NativeCompletion、NativeJavaProfile、NeLuaConfig、ProjectSettingsDraft、HomeProjectDirectory、HomeProjectHistory、LegacyProjectCopy、NeLuaTemplate；其余 4 个 Layout 测试和 ImageViewport 先随原实现。73 项修改还涉及旧 Lua 页面、补全与解析测试、宿主、构建；按实际导入拆分测试，保留依赖旧方言、资源、宿主的用例。新测试须在新版入口独立运行后才考虑停旧任务。
- `settings.gradle.kts` 默认含 `:app`，`neluaNativeIde` 控制 IDE 组，`neluaEmbedded` 可单开内置运行器，`neluaHostJar` 注册独立运行器和样例。未见新版模块直接依赖 `:app`。`app/build.gradle.kts` 反向使用共享源码和可选内置运行器。`.github/workflows/android.yml` 仍有旧任务和产物上传；`tests/run_tests.ps1`、多份 Lua 用例及 `tools/runtime-audit` 仍引用旧路径。先隔离旧任务，再改默认入口。
- `embedded-runner` 清单注册 `RunActivity`，`SupportRunActivity` 引用 `RunPage`；与 `RunnerResources` 一起核对，不能按独立模块是否启用判断可删。`runtime-android` 直接编入 core、async、host、`tests/runtime/art`；模板和内置运行器也读 host 的 Android 源码。核对 `projectDir` 之外的相对路径、根路径、脚本和 CI。
- `.gitignore` 忽略整个 `ref/`，本地路径日志无记录。`LuaC.java` 与 `LuaString(2).java` 有 Luaj.org 版权头，其余四份 Java 和 `classes.jar` 的来源与分发许可未确认。保留原件，不纳入发布。另有 `app/src` 的 `.bak`、`pack-ui/libs/apksig.jar`（当前构建声明 Maven 依赖）、两仓 `app/release`、各模块输出和 `tests/out`，都不可按 Git 状态推断可清理。

## 同级 Builder 和恢复要求

Builder 保持独立。`app` M7 D2 U16 为旧应用；`native-builder` U6 为条件模板入口；`bundle-runtime` M3 为条件桌面实验；`.github` U1、`gradle` U1、`docs` M1、`.gitignore` 与 `settings.gradle.kts` 各 M1。其余本地目录同主仓，另保留版本目录和生成包。只核对工作树与历史，不改其构建。

授权后在 D 盘独立私有目录分仓保存 HEAD、分支、索引状态、删除清单、已跟踪与未跟踪文件及上述忽略资产。先核空间与重解析点，版本目录、签名产物和测试证据单列，私有工程及凭据不外传。逐文件校验路径、大小、SHA-256，独立目录试恢复，对照删除状态及未跟踪清单，确认源未变化再迁移。任何遗漏先停；不覆盖原仓，不用发布标签还原工作树。
