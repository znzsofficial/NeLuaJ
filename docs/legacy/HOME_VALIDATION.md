# 首页与编辑器交接验收

本页覆盖首页、编辑器、布局助手和 Builder。已取得的证据单独列在运行记录；其余条目是待执行的验收配方。维护命令与各层证明范围见 [MAINTENANCE.md](./MAINTENANCE.md)。

新内核的双引擎对照、编译器、Android 宿主及手机打包证据已移至[语言与运行时验证记录](../language-runtime/06-validation.md)。

## 2026-12-16 NeLua 原生工程设置

后续[表单联验](../language-runtime/06-1216-runtime.md#2026-12-16-表单事件与工程图片)已从首页工程菜单打开设置。在版本号后用数字键追加 2，应用后编辑区显示 12，磁盘仍为 1。单次撤销后切回入口运行，配置文件与导出包仍为 1。见 smoke/settings.png、draft.png、applied.png、after-undo.json 和 pack.png。配置冲突、旋转和取消仍待设备验证。

内置运行 Debug `app-77-2026-12-16_11_23_48.APK`（`D:/NeLuaJ-Test/runtimeFramework/bridgeLayout/ide-settings.apk`），SHA-256 `d30c5a414c55b6a7d089dc76bf0ef8602b700d6dda0b2010b242ce7d9250f644`。已核对 Debug 签名、原生表单类、布局和 APK 中的四份导航与编辑脚本。

JVM 定向 36 项通过，含原文替换、转义键、BOM、CRLF、嵌套同名键、可选版本字段和非法输入。Lua 的 TestMcpServerUi、TestPendingNavigation、TestProjectRename、TestEditorAdapter、TestSettingsAccessibility 通过，包含模拟切换文件后拒绝写入、首页跳转及失败清理。本轮未启动 AVD。下次合并核对首页和编辑器入口、旋转、软键盘、取消、应用后单步撤销、外部改写冲突与修正后打包。

## 2026-12-16 配置草稿与定位

[配置流程](../language-runtime/09-project-build.md#错误定位与重试)。内置运行 Debug `app-77-2026-12-16_11_18_49.APK`（`D:/NeLuaJ-Test/runtimeFramework/bridgeLayout/ide-config.apk`），SHA-256 `07c81cbbc3dc210b233ed39e26cf88507857c0c01b139072e0854dcf7384fbc3`。已验证 Debug 签名及 APK 中的配置异常类和草稿检查入口。

定向 JVM 33 项通过，覆盖转义键、嵌套同名字段、CRLF 与 emoji、缺失页面模块、快照变化和重试。Lua 的 TestMcpServerUi、TestHomeProjects、TestTemplateGenerator 通过，含模拟保存冲突、过期回调、配置版本失配和修正后重试。没有重新安装应用。下次设备集成检查配置草稿出错时保留输入、点按跳转和修正后运行与打包。

## 2026-12-16 Android 14 长列表与图片回归

只读 NeLuaJ_UI，证据在 `D:/NeLuaJ-Test/runtimeFramework/bridgeLayout/smoke/`。从旧安装升级到下节 Debug，升级前私有目录 PhotoView.dex 的 SHA-256 匹配清理清单，启动后已移除。实际打开 PNG，双击放大、拖动、再次双击复位正常。未测多指、滚轮和旋转。

在新建工程临时文件使用 NeLua 导入别名和 File 实例。滚动长列表后按 Tab，原先误插入屏幕外的 canExecute()。修复后 `ide-scroll.apk`（Debug `app-77-2026-12-16_11_10_44.APK`，SHA-256 `93d50c6679c2e076452ce7655b67ba4a0a41919c352f469b99147ae4b65c5dba`）定向 JVM 66 项通过。实测滚动后高亮与 Tab 插入均为 getTotalSpace()，补全成合法语句后未使用变量和重复键均有波浪线。见 fixed.png、accepted.png。尚未验证中文输入法、诊断修复撤销和只读签名滚动。

## 2026-12-16 长候选列表与图片预览

内置运行 Debug `app-77-2026-12-16_11_03_45.APK`，SHA-256 `4323eaaf69c7450f384123551059bf289e96fbf3a34a0d5d90f0f0a3b4562a6f`。Debug 签名验证通过。检查 APK 确认包含 ZoomImageView、对应布局与补全脚本，不含 PhotoView.dex。升级清理指纹与仓库原件一致。

- 9 组定向 JVM 测试共 65 项通过，覆盖 Java 成员与重载、词库与 400 个包方法、模块、浮窗定位、图片变换和保留同长度自定义 DEX 等。Lua 的 TestJavaCompletionBar 和 TestModuleCompletion 通过，含第 300 项回调映射。
- 未连接设备。下次集中验证长列表触摸滚动、键盘选择、只读签名、图片双指缩放与复位、换图及覆盖升级。回调测试没有模拟 Android 列表触摸。

## 2026-12-16 NeLua 实时诊断与表键补全

[使用说明](HOME.md#实时诊断与表键补全)。内置运行 Debug `app-77-2026-12-16_10_44_22.APK`，SHA-256 `a449b0ac7888e05334b16de3b84ac634755db965da0766f5da0d3096cb2a560e`。Debug 签名验证通过，未修改 Legacy 标签和发行版本。

- language 68 项和 app 选测 59 项通过。包含遮蔽、闭包、默认参数、插值、拼写建议冲突、跨行重复键、类型与 LuaDoc 表键候选、嵌套成员、失效条件和诊断级别。TestModuleCompletion、TestEditorSelection、TestSettingsAccessibility 通过，覆盖忙时合并请求、偏好传递与设置重置。
- 待设备集成时验证中文输入法提交、快速连打和不同延迟档位。检查键名插入、撤销、波浪线和问题列表在切换文件与设置后保持同步。尚无手机弹窗响应时间或触屏验证数据。

## 2026-12-15 Lua 语法诊断与问题列表

证据目录 `D:/NeLuaJ-Test/errors78/`。本体 Debug `app-77-2026-12-15_15_58_25.APK`，SHA-256 `b81c0efd516b9941398d6537e65f36edeb6572859217b0bf065c39faad34cc19`，与 `installed-final.log` 中的安装哈希一致。正式版本仍为 77。

- 离线 Debug 构建通过。编辑器、Sora 和布局共 414 项 JVM 测试通过，无跳过。另通过 TestEditorAdapter 和三个 Lua 文件的语法检查，见 `verify.log`、`adapter.log`、`syntax.log`。
- Android 14 只读临时模拟器 NeLuaJ_UI，英文浅色，使用 NavCheck 副本。保留 `pre-final` 和 `before.lua`，未执行工程代码。打开「代码 → 检查错误」，列表同时定位到第 1 行第 11 列、第 2 行第 16 列、第 3 行第 8 列、第 5 行第 7 列，选择末项跳至函数头。见 `start.png`、`list.png`、`jump.png`。
- 逐项点按卡片插入 `end`、`]`、逗号和 `)`，每次仅消除对应错误，最后恢复折叠。连续撤销四次后四处标记恢复，保存前另存 `pre-save.lua`，保存后拉取的 `after.lua` 与初始样本 SHA-256 相同。见 `endfixed.png`、`bracket.png`、`comma.png`、`paren.png`、`fixed.png`、`undo.png` 和 `content.log`。
- 本轮未覆盖真机、深色、中文和日文界面、Release 或 CI。恢复范围和修复条件见 [Sora 报错点提示](./HOME.md#sora-报错点提示)。

## 2026-12-15 结构导航、折叠和诊断卡片

证据目录 `D:/NeLuaJ-Test/fold78/`。本体 Debug `app-77-2026-12-15_15_42_56.APK`，SHA-256 `eb56b05a8fe4a18eda10635d77a1985e4f286ff4a534b863d6de3c7ae0239ad9`，与 `installed-final.log` 中的安装哈希一致。正式版本仍为 77。

- `verify.log` 与 JUnit XML 记录离线编辑器、Sora 345 项通过，无失败、错误或跳过。Debug 构建成功。TestDefinitionNavigation、TestEditorSession、TestModuleCompletion 通过，`syntax.log` 记录本批 Lua 及语言文件编译检查。覆盖嵌套折叠行映射、AST 续行缩进、名称筛选和声明行、导航失效、重复键与冗余初始化边界。
- Android 14 只读 NeLuaJ_UI，英文浅色界面，LatinIME，未开启自动换行。先备份 Projects 到 `pre-final`，只打开 NavCheck 独立样本，不运行工程。点击第 1 行箭头后从第 1 行直接显示第 5 行，见 `layout.png` 和 `fold.png`。点击折叠后的第 7 行警告，卡片显示冗余 nil 的原因和操作。点按后只移除初始化并展开，见 `warning.png` 和 `fixed.png`。一次撤销后点第 9 行重复 id，`duplicate.png` 显示首次出现行号，没有删除操作。
- `format.png` 记录函数中赋值续行的额外一级缩进。撤销格式化后，通过搜索栏选项进入文件大纲。`outline.png` 列出 sum 和 config，`jump.png` 和 `return.png` 记录从第 9 行跳到第 1 行并返回。再次折叠后保存，见 `collapsed-again.png` 和 `expanded.png`。保留 `before.lua`、`pre-save.lua` 和 `after.lua`，回读与原文 SHA-256 一致。
- [实现边界](./HOME.md#文件大纲与折叠) 依赖 Sora 0.24.7 的不换行布局。嵌套折叠只做了行映射单测。未覆盖深色、大字体、中文输入法、长文件滚动及三包发行验证。

## 2026-12-15 变量卡片、重命名与快速修复

证据目录 `D:/NeLuaJ-Test/cards78/`。工作区 Debug `app-77-2026-12-15_15_32_57.APK`，SHA-256 `c6fb9d6e6c6f24418e83a378267025aea9afb4d4fd8af50fad7864e9d51b20f9`。安装哈希一致，见 `installed-final.log`。当前正式版本仍为 77。

- `verify.log` 和同目录 XML 记录离线编辑器与 Sora JVM 测试 333 项全部通过，零失败、错误和跳过，Debug 构建成功。[局部编辑用例](../../legacy/app/src/test/java/com/nekolaska/editor/LuaLocalEditsTest.kt) 核对隐式导入、捕获、重名冲突、同名字段、字符串、UTF-16、上限和残缺输入。`lua.log` 记录 TestModuleCompletion 通过，`syntax.log` 记录 10 份 Lua 文件编译检查通过。
- Android 14 只读 NeLuaJ_UI、英文浅色界面、LatinIME。先备份 Projects 到 `pre-final`，保存 NavCheck 的原始 `before.lua` 和保存前 `pre-save.lua`，只编辑这份副本，未运行工程。变量卡片（`card.png`） 显示 total、number、来源 count、读操作和声明行。点击 Rename 后输入 totalSum，预览（`preview.png`） 列出第 2、3 行，确认后两处更新（`renamed.png`），一次撤销恢复。
- 点击第 9 行 unused 的黄色波浪线，Sora 原生诊断（`warning.png`） 显示未使用警告。执行修复后变为 `local _unused=42`，警告消失，见 `fixed.png`。一次撤销后保存，回读文件与 `before.lua` 哈希一致，见 `content.log`。
- 当前[范围和限制](./HOME.md#局部变量重命名与未使用提示)只涉及本文件显式局部变量。未验证深色、大字体、其他语言和中文输入法。未重跑三包、Release 或 CI。

## 2026-12-15 分析会话与变量浮窗

证据目录 `D:/NeLuaJ-Test/hints78/`。最终工作区 Debug `app-77-2026-12-15_15_18_43.APK`，SHA-256 `ceb690570dddb234d8c4fccb12a26871a80cc4bd5dc2fe06b6b6587cc77798bb`。安装后核对 base.apk 哈希一致，见 `installed-final.log`。本轮未升版。

- `checked.log` 记录修正后的离线编辑器和 Sora JVM 测试及 Debug 构建。328 项通过，无失败、错误或跳过，XML 与 APK 同目录。[会话回归](../../legacy/app/src/test/java/com/nekolaska/editor/LuaAnalysisSessionTest.kt) 覆盖并发读取、预算隔离、等长注解修改、局部遮蔽、直接来源、重赋与残缺输入。Lua 的 `TestModuleCompletion` 及三份改动脚本的编译检查通过，见 `lua.log` 和 `syntax.log`。
- 第一次设备取样使用 `app-77-2026-12-15_15_14_11.APK`，SHA-256 `2ade1ff90124b065e7e8ab455569fa0f626b3dae08a960724d581f37d336bda0`。在该只读 AVD 的应用私有副本临时记录回调，`tap-trace.log` 显示 LatinIME 把已有词标记为组合输入后清除了提示。修复后只允许单条不可选的局部信息在点按期间保留，正文改动立即清除。可插入的候选继续受组合输入保护。
- 最终复测重新启动 Android 14 只读 NeLuaJ_UI，沿用系统 LatinIME，未加载临时跟踪脚本。两轮均先备份 Projects（`pre-conflict`、`pre-final`），只打开独立 NavCheck 副本，未运行工程。`total-final.png` 展示 total 的 number 类型、第 2 行声明和来源 count。`count-final.png` 展示切换后第 1 行声明，旧来源已消失。`global-final.png` 展示点按 print 后提示收起。回读 main.lua 与取样前 SHA-256 一致，见 `content.log`。
- 设备样本未覆盖其他输入法、中文组合输入、诊断同位置竞争及大型文件耗时。尚未做 Release、Standard 或 Builder 复测。

## 2026-12-15 语义分析、注解与模块转发

证据目录 `D:/NeLuaJ-Test/types78/`。工作区 Debug `app-77-2026-12-15_15_06_06.APK`，SHA-256 `94e8838e7748ce200455c61eb1db72353519b51da774722d098f88ad4d8a1962`。版本码仍为 77，未更新正式包。

- `verify.log` 记录离线 `:app:testDebugUnitTest`（编辑器及 Sora）和 `:app:assembleDebug` 成功。322 项 JVM 测试全部通过，无失败、错误或跳过。APK 和 JUnit XML 与日志同目录。随包语料仍为 215 份范围内文件全部解析通过，局部绑定对照无差异，`vConsole.lua` 超出词元预算。
- [语义用例](../../legacy/app/src/test/java/com/nekolaska/editor/LuaSemanticTypesTest.kt) 覆盖标量表达式、联合类型、形参传播、固定位置多返回值、静态原型、Java 参数和重载顺序。[赋值路径](../../legacy/app/src/test/java/com/nekolaska/editor/LuaAssignmentFlowTest.kt) 覆盖嵌套、连续重赋、提前返回和超限退出。首轮 `combined.log` 暴露分散在不同注释段的行数未累计，已修复并验证超限后不保留部分注解。
- [模块用例](../../legacy/app/src/test/java/com/nekolaska/editor/LuaModuleChainTest.kt) 在隔离工程内测试未保存调用方、两侧局部函数包装、四层转发、任意一层版本变化、路径冲突、遮蔽与循环。只做静态读取，不执行工程代码。
- 本轮未做设备复测。模块依赖只在本次补全期间跟踪，不建立持久工程索引。循环内写入、任意动态元方法、泛型及跨文件 LuaDoc 未推断。具体边界见[变量类型与函数传播](./HOME.md#变量类型与函数传播)。

## 2026-12-15 AST 共用与局部重解析

证据目录 `D:/NeLuaJ-Test/tree78/`。工作区 Debug `app-77-2026-12-15_14_56_21.APK`，SHA-256 `602c68cd44b7814ea3aae2aca09f9c55962ace249389a7dfbaf35fa05dc47690`，版本码仍为 77。

- 离线执行 `:app:testDebugUnitTest`（编辑器及 Sora）和 `:app:assembleDebug`，`final.log`、JUnit XML 和 APK 同目录保存。共 300 项测试通过，无失败、错误或跳过。
- [随包语料](../../legacy/app/src/test/java/com/nekolaska/editor/LuaAstCorpusTest.kt) 共 216 份 Lua 文件。215 份在预算内，编译器检查与全量 AST 解析均通过，逐文件对照显式局部绑定位置未见差异。另 1 份 `vConsole.lua` 有 22,413 个词元，超过 12,000 上限，未纳入 AST 对照。另测替换包名占位符后的清单模板 `app/tasks.lua.tpl`。只编译不执行。
- 初次合并测试 `combined.log` 发现改成 lambda 后，语句分号归属变化会使安全前缀也被重建。现保留可确认前缀并重新解析余下内容。[增量用例](../../legacy/app/src/test/java/com/nekolaska/editor/LuaAstSnapshotTest.kt) 对照修改、撤销、同名遮蔽、复合运算符、无分号正文和 UTF-16 偏移。恢复树不发布名称，后续严格请求独立验证。方言、作用域、补全、跳转、引用和格式化测试一并通过。
- 本批未做 Android 设备复测或帧耗时测量。正文改变后仍需重新分词，局部重解析限可信顶层边界。通用多错误恢复、任意控制流和跨模块依赖图未完成。[当前实现边界](./HOME.md#抽象语法树与推断边界)。

## 2026-12-15 AST 首批接入

证据目录 `D:/NeLuaJ-Test/ast78/`。工作区 Debug `app-77-2026-12-15_14_19_27.APK`，SHA-256 `0fed44644ac6900f6b63de154c21e2075d9c8ffa1a913dd5a2c2645b4637a1dd`。版本码仍为 77，未更新正式包。

- `ast.log` 与 JUnit XML 记录离线执行 `:app:testDebugUnitTest`（编辑器和 Sora）及 `:app:assembleDebug`。共 282 项 JVM 测试通过，无跳过。
- [方言矩阵](../../legacy/app/src/test/java/com/nekolaska/editor/LuaDialectMatrixTest.kt) 的 33 个样本在格式化前后均通过编译器检查，AST 均完整读到末尾。未执行工程代码。样本证明这些输入可解析，无法证明所有语法、优先级和编译器语义完全等价。
- [AST 专项](../../legacy/app/src/test/java/com/nekolaska/editor/LuaAstParserTest.kt) 核对运算结合方向、链式访问、表键、嵌套分支、UTF-16 位置、片段边界、零宽词元隔离和资源预算。返回推断与分支赋值已读取语法树，保留原有补全、跨文件及作用域测试。
- 本轮未复测设备和性能。错误节点、增量重解析、基于 AST 的绑定与格式化尚未完成。语法错误仍由 LuaJ++ 编译器报告。

## 2026-12-15 分词复用、分支赋值与模块工厂

证据目录 `D:/NeLuaJ-Test/joins78/`。工作区 Debug `app-77-2026-12-15_13_53_34.APK`，SHA-256 `7dbaece92d535fed83a99f60f727c15f13b43509640227572b4d6fc595af8ed6`，版本码仍为 77。

- `before.log` 在分支合并实现前有两项正例失败。最终离线执行 `:app:testDebugUnitTest`（编辑器及 Sora）和 `:app:assembleDebug`，277 项 JVM 测试全部通过，无跳过。日志和 JUnit XML 与 APK 一同保存。
- [分词复用](../../legacy/app/src/test/java/com/nekolaska/editor/LuaBufferTokensTest.kt)中，保持第一份结果可达，同一 8,800 个 UTF-16 单元、3,000 个词元的正文连续请求 11 次，后十次均复用同一份结果。另测同哈希不同正文、超限绕过、恢复输入隔离。此样本只测对象复用，未测实际输入时的命中率、耗时或帧率。
- [分支赋值](../../legacy/app/src/test/java/com/nekolaska/editor/LuaBranchAssignmentTest.kt)覆盖多分支共有字段、同类 Java 实例、缺失路径、别名逃逸、后续写入和循环。跨文件样本见 [LuaMembersTest](../../legacy/app/src/test/java/com/nekolaska/editor/LuaMembersTest.kt)，使用临时工程与未保存调用方，核对四种导出形式、提供方修改后旧候选失效、动态键与同名遮蔽。
- 本轮未安装设备，未做增量解析或跨多个模块的类型传递。模块工厂只接受各路径直接返回的新建具名表，不改变定义、引用或诊断的边界。

## 2026-12-15 多调用点与分支返回

证据目录 `D:/NeLuaJ-Test/flow78/`。工作区 Debug `app-77-2026-12-15_13_38_43.APK`，SHA-256 `b6c011992df3b4e02acc6c30d8ff684d630d7d9a835da548c3273e105752adec`。版本码仍为 77。

- `before.log` 记录实现前新增四项测试全部失败。最终 `final.log` 和 JUnit XML 记录离线构建 `:app:assembleDebug`、编辑器及 Sora JVM 测试 268 项全部通过，无跳过。
- [函数用例](../../legacy/app/src/test/java/com/nekolaska/editor/LuaFunctionFlowTest.kt) 覆盖实参位置与同名遮蔽、嵌套表共有字段、方法类型冲突、Java 类一致性、提前返回、漏掉返回、递归及超限。16 处调用与 16 条返回路径分别可用，第 17 条使推断失效。冒号补全用例核对后续词元位置、缺失括号和后续修改撤销候选。
- 本批未安装到设备。下方 Android 14 记录仅覆盖上一份 Debug。尚未测量跨请求重复解析及真机耗时，未实现一般分支赋值合并或跨文件类型传播。

## 2026-12-15 嵌套表、函数与引用局部刷新

证据目录 `D:/NeLuaJ-Test/values78/`。工作区 Debug `app-77-2026-12-15_13_26_50.APK`，SHA-256 `405c0e41bef64111f5adb6619776608e3e16350733c9286b387837cb74316b86`。版本码仍为 77，未替换正式包。

- 离线构建 `:app:assembleDebug` 并运行编辑器与 Sora JVM 测试，261 项通过，无跳过。覆盖节点复用和隔离、具名嵌套表、后续静态写入与方法、单调用点参数、简单局部变量返回、中部缺失括号及后续写入。发现并修复后文未完成的点号会阻断前文候选的问题。
- Android 14 只读 NeLuaJ_UI，核对安装哈希，仅使用独立 NavCheck 副本。`nested.png` 中 `print(state.ui.th)` 的光标浮窗显示 `theme  string`。`state.png` 与 `next.png` 记录从 state 切换到 count 后三处旧高亮清除、两处新高亮生效。日志筛查未见 Lua 异常或崩溃。
- 局部更新仅针对同一正文修订的光标切换。输入后仍重建索引。未做真机帧耗时、跨请求缓存、复杂控制流或正式签名升级验证。具体限制见[方言与补全](./HOME.md#luaj-语法对照与补全恢复)。

## 2026-12-15 方言对照与文件末尾补全

本体 77 提交之后的开发工作区，未升版。证据目录 `D:/NeLuaJ-Test/dialect78/`。离线运行 `:app:testDebugUnitTest` 的 `com.nekolaska.editor.*` 与 `com.nekolaska.ideprobe.*`，最终 254 项通过，无跳过。`:app:assembleDebug` 生成 `app-77-2026-12-15_13_21_15.APK`，SHA-256 `a786d242ccdc4bde2d7fd0d8e2fac91ddcddf7f203b6e4fb0afab883621ff809`。

- 首轮复现无参数 catch 使作用域分析失败，以及未闭合外层调用抑制局部表、Java 和项目模块提示。修复后 [33 个方言样本](../../legacy/app/src/test/java/com/nekolaska/editor/LuaDialectMatrixTest.kt) 通过编译、绑定、词元及格式化对照，另有 3 个不完整样本验证严格路径拒绝格式化。编译过程未执行样本。
- 覆盖 UTF-16 位置、缺失标记顺序、补齐前后候选、遮蔽、动态写入、不完整模块导出、同作用域切换表及 Java 构造赋值。检查 `~=` 在明确语句起点的读写标记和表达式中的比较读取。回车缩进验证了简单 switch、case、when 与 catch。
- [实现边界](./HOME.md#luaj-语法对照与补全恢复)仍包括分支合并、任意位置恢复及完整 AST。未做本轮设备交互、性能或签名升级验证。之前签名包哈希见下方记录。

## 2026-12-14 本体与 Standard 77 签名构建

使用 `tools/with-test-temp.ps1` 和 `tools/unsigned.gradle` 离线构建 Release 与 Standard，随后本机签名。版本名 `77_20261214_1823`，两个包的版本码均为 77，均不可调试。通过 v2/v3 验签、上版证书 SHA-256 对照、`zipalign -c -P 16 4` 和 13 项隔离标记检查。Sora 许可、说明在本体的 `res/m3.txt`、`res/At.txt`，原文与仓库一致。

| 安装包 | SHA-256 |
|---|---|
| `app-77-2026-12-14_18_23_21.APK` | `aa22f783cdd4548ed98073dd4b0eb2b07d755ad6f18ff029e64b500253cdbbce` |
| `NeLuaJ-Standard-77-2026-12-14_18_23_21.APK` | `d96d6ae4b4ae12ea3d0afd0647a80df5e2c532623b09f1ca5265926ce272760e` |

证据目录 `D:/NeLuaJ-Test/release-77-1214/`。`release.json` 直接以两个签名包为输入，`--ide-sora` 的 `--ide` 使用正式包，未另传第三个 `--release` 样本。修复保留字与滚动位置后，Lua 全量重跑 70 组通过。241 项编辑器与 Sora JVM 测试和 Android 14 交互取样见下方开发记录。未实测签名安装升级、签名工程导出及独立启动。本次未重建 Builder。

## 2026-12-14 Sora 手感与缩进设置

开发包沿用版本码 76，未替换正式包。证据在 `D:/NeLuaJ-Test/editor-77-feel/`。两次设备取样均使用 Android 14 只读 NeLuaJ_UI 与独立 NavCheck 副本，已比对设备安装哈希。

- 编辑器与 Sora 的 JVM 测试共 241 项通过。覆盖 UTF-16、CRLF、括号错配恢复、跳过注释和字符串、选区格式化与制表符。Lua 全量 70 组首次有 1 组失败，发现设置页和测试将 LuaJ++ 保留字 default 用作参数名。修复后设置页语法检查、TestSettingsAccessibility 与 TestEditorSelection 通过。
- `app-76-2026-12-14_18_16_15.APK`，SHA-256 `e8a7433fb7fe98abee9ceeaba473855c9d7980f16481a406def77826505707c7`。pair.png 显示匹配括号、缩进线，format.png 显示 120% 行高。打开制表符模式并执行格式化，保存后读取设备文件确认嵌套行各写入一、二个真实 Tab。另取样惯性滚动开关，发现弹出数值选择框会令列表回顶。
- 最终 `app-76-2026-12-14_18_19_35.APK`，SHA-256 `b19ac9b67f3ea4d43da794f949bc280ec60581656b7ac30621fba7fb7f0d5900`。仅再修正设置页滚动位置并补测试，上述 Lua 定向测试和语法检查再次通过。`final/beforeBlink.xml`、`final/restored.png` 记录选中常亮后仍停在原设置区。未测真机触感、所有手势组合或签名升级。自动换行开启时 Sora 采用侧边块线。

## 2026-12-14 局部变量与 Sora 设置

77 待发布功能，仍使用版本码 76。Debug `app-76-2026-12-14_18_05_55.APK`，SHA-256 `cd8779d36721424aaabdf09fd263233638b3d4fc07a4a4a99ac526ace506be09`。证据在 `D:/NeLuaJ-Test/editor-77-final/`。未变更正式包和 Builder。

- `com.nekolaska.editor.*` 和 `com.nekolaska.ideprobe.*` 共 237 项通过。覆盖变量读写、遮蔽与闭包、复合赋值、别名、简单返回、表字段及 Java 补全。重复声明、动态键、别名写入、复杂分支等不应推断。Lua 70 组通过后，给引用列表增加来源及本地化标签。
- Android 14 只读 NeLuaJ_UI，核对安装哈希。在 NavCheck 副本中 `local data=user` 后将光标放到 `print(data.na)` 的 na 末尾，浮窗显示 `name  string`。查找 data 得到 `Declaration · table ← user  main.lua:2:7` 和 `Read  main.lua:3:7`。证据见 field.png、refs.xml。
- 设置页可见三个开关及四项配色（prefs.png、pal.png）。关闭行号再打开工程后行号消失，两个 data 保持引用高亮（lineoff2.png）。未逐色修改或覆盖全部主题、设备和输入法。事件日志未见崩溃、ANR 或 Lua 异常。未做签名安装升级验证。

## 2026-12-14 变量引用高亮、格式化与导入修复

签名版 76 之后的工作区改动。证据目录 `D:/NeLuaJ-Test/editor-77/`。沿用版本码 76 的开发包 `app-76-2026-12-14_17_47_45.APK`，SHA-256 `2567587d5297acc394768c0e018125a58da627fd60a759d3f7b4cce9e0fb31a9`。仅在 Android 14 只读模拟器 NeLuaJ_UI 的独立 NavCheck 副本上验证，已核对设备安装哈希。未替换下方签名包。

- **导入分析**　TestImportLexer 在修复前复现构造器收到正文和 nil，修复后多行字符串、emoji、空文件、读取失败通过。设备在复现正文末尾加一行 `local x = TextView(activity)`，导入分析显示 `android.widget.TextView`，见 `import-output.png`。
- **高亮**　点按外层 count 标记声明、函数内捕获读写及末尾引用。点按内层同名 count 仅标记该块两处，注释未着色为引用。见 `refs.png` 与 `shadow.png`。
- **格式化**　全文补齐缩进和行内空格，撤销一次恢复。选中第 3 行后格式化只调整该行，保留选区，撤销后切文件，两个样本磁盘哈希未变。见 `format.png`、`undo.png`、`range-format.png`。
- 离线 `:app:testDebugUnitTest` 筛选 `com.nekolaska.editor.*` 和 `com.nekolaska.ideprobe.*`，共 228 项通过，未跳过。开发构建使用 `--no-daemon` 避免复用已清理的临时目录。未复测真机输入法、保存冲突和 Release。

## 2026-12-14 本体 76 与 Builder 1.3.4 签名构建

本机授权打包，未上传。`D:/NeLuaJ-Test/release-76-1214/` 中的 `unsigned.gradle` 仅在本次构建关闭默认签名与调试标志。使用 `tools/with-test-temp.ps1` 离线串行构建本体 Release、Standard、Builder Release。签名后复制到各仓 `legacy/app/build/outputs/apk/release-signed/`，保留原有文件。

| 安装包 | SHA-256 |
|---|---|
| `app-76-2026-12-14_17_09_49.APK` | `f4b815bc58c805697045cece1ebf44791167eaec7dbc436ab7d5259bd0d9c415` |
| `Builder-2026-12-14_17_12_08-1.3.4.APK` | `66d298df09798716e6b4d867064ca4ee6837fa2c8306e1acec83186e555c24f9` |
| `NeLuaJ-Standard-76-2026-12-14_17_09_49.APK` | `e14b669117f0c707d50c9e5216ce289bf3680b3edb8c5a400507deb4c5787ea3` |

三包对齐检查及 v2、v3 验签通过，证书 SHA-256 `8a01cb538e2f8530c5b984a30cadacc6b19c6a978ade849f52aab0ee27766af8` 与上版 release-signed 的 75 和 1.3.3 一致。两份 76 底包各 2 个 DEX。`--ide-sora` 使用本体 Release 和非调试 Standard 作为两份输入，13 项标记通过。资源表确认 Sora 许可和说明对应 `res/m3.txt`、`res/At.txt`，原文一致。Standard 仅额外含 ART 基线配置文件对。未验证设备安装升级及这版底包的签名工程导出。

## 2026-12-14 正式 IDE 接入

本体 Debug 和 Release 默认启用 Sora，保留「代码 → 切换 · LuaEditor」。[发版说明](./RELEASE_NOTES.md)列出底包与分发影响。证据在 `D:/NeLuaJ-Test/ide-release-prep-1214/`，全部离线，不加试验开关。

- 本体 Debug、Standard 构建成功，Release 只检查编译、合并资源与资产。Sora 和 LuaVocabulary 共 62 项 JVM 通过，无跳过。`check_graphs.py --ide-sora` 对照 12 月 13 日普通图，仅 Debug 和 Release 加入 editor 0.24.7。Standard 未变化。
- 首次语法检查检出 MainActivity 使用 LuaJ++ 保留字 `module`，改为 `editorModule` 后语法、TestBrowserFileOps、TestSoraWorkbench、TestModuleCompletion 通过。重建 Debug 和 Release 资产，核对编辑入口、文件类型和工作台脚本均与源码逐字节相同。最终 `app-75-2026-12-14_17_04_38.APK`，SHA-256 `6701a86cca752cd54021400141dbd1eedb377ec5c16a2e67ad4b2604ca8fd49d`。Standard `NeLuaJ-Standard-75-2026-12-14_17_01_20.APK`，SHA-256 `a89eeefad375562cf968b460802ae6ad657364f58a7cbff8780020a09403efb6`。两包通过 13 项隔离标记和原始许可资源检查。
- [六份未签名导出](./RUNTIME_INVENTORY.md#2026-12-14-正式-ide-底包)使用修正前同批底包。未重复旧工作台设备用例，正式包名下的首次打开、中文输入法、窄屏大字、TalkBack、签名成品回执与独立启动均待验。未构建签名 Release。

## 2026-12-14 导入路径与联合构建

证据根目录 `D:/NeLuaJ-Test/next-integration-1214/`。仅用 `-PideStandaloneWorkbench=true`、离线构建和 `tools/with-test-temp.ps1`。本体编辑器、Java 目录和试验控件 29 个测试类共 230 项通过，Builder 17 个测试类共 121 项通过，均无跳过。LuaJ++ 语法检查及 TestJavaCompletionBar、TestModuleCompletion、TestSoraWorkbench、TestEditorAdapter、TestDefinitionNavigation、TestTabletMode 通过。覆盖普通字符串、注释、遮蔽、同名类、UTF-16、旧请求、Lua 定义引用与动态写入。其余三包及未签名样本见[同工程三模式对照](./RUNTIME_INVENTORY.md#2026-12-14-同工程三模式对照)。

- 首轮 `NeLuaJ-Workbench-75-2026-12-14_15_28_58.APK`，SHA-256 `ad30bde6501204ef01d04389c820a01adf0e9baf723daea20a8810da1671679e`。Android 14 只读模拟器 NeLuaJ_UI、LatinIME、独立 NavCheck 副本。`import "android.widget.TextVi"`、`luajava.bindClass("java.io.Fi")` 和 `Tasks.lo` 显示预期候选，普通字符串无类名浮窗。选择 TextView 后再次显示更长前缀候选，见 `accepted.png`。
- 隐藏输入法，左右移动到 `Tasks.lo`，从右移命令前到 SurfaceFlinger 出现 PopupWindow 图层分别约 190、160、160、160、170 ms，中位 160 ms。含命令和轮询开销，不能据此推断首帧或中文输入延迟。取样在 `module-latency.log`。
- 仅调整接受类名后的请求去重，重跑上述 Lua 检查并单独重建工作台。`NeLuaJ-Workbench-75-2026-12-14_16_49_41.APK`，SHA-256 `3cde9b6050a63f6a029749184f66898ddf4a50cf1ce4f1151f773ff1721b5322`。两次安装都核对设备哈希。1080×2340 下接受 TextView 后不再重弹，一次撤销恢复 TextVi 与候选。开启平板模式并调整到 2400×1500，固定文件栏下移动光标，选中 java.io.File，保留引号、括号和落点。见 `fix-accepted.png`、`fix-undo.png`、`pinned-key.png`、`pinned-accepted.png`。未覆盖窄屏大字号、诊断与补全连续切换、真机中文输入或 TalkBack。
- Builder 同机核对两底包及 Builder 安装哈希。新建选项页默认精简，切换调试模式后进入预检，展开详情显示 `Lua · Debug bytecode`，默认底包仍为 IDE。见 `options.xml`、`details.xml`。到此停止，未点击开始构建。未复测保存冲突。

## 2026-12-14 Sora 光标浮窗

[光标浮窗](./HOME.md#sora-光标浮窗)首个无测试夹具工作台 `NeLuaJ-Workbench-75-2026-12-14_12_21_38.APK`，SHA-256 `2423e0c3d71e5786cac0aa26fade968c08cdcda1dffae3d8701d1390471135b2`。证据在 `D:/NeLuaJ-Test/p1-sora-popup-1214/`。本轮只开 `-PideStandaloneWorkbench=true`，同批产物与 Builder 结果见[运行时盘点](./RUNTIME_INVENTORY.md#独立工作台与底包预检)。

- 34 项 JVM 选测通过，无跳过。含 CompletionLayoutTest 3 项、Java 提示相关 19 项以及词表与工程成员各 6 项。LuaJ++ SyntaxCheck 和 TestJavaCompletionBar、TestModuleCompletion、TestSoraWorkbench、TestEditorAdapter 通过。
- Android 14 只读 NeLuaJ_UI，1080 × 2340，英文界面、LatinIME，核对安装哈希。仅用 NavCheck 副本。初次首页自动化未找到屏外项目，滚动后打开。`title.png` 记录组合输入阶段未显示应用候选。结束组合后 `activity.setTit` 在光标下列出 3 项，方向键切第二项，回车插入 `setTitle()`，光标进括号，浮窗显示两条只读签名。见 `title-ready.png`、`title-choice.png`、`signature.png`。`sig2.png` 可见软键盘，`M.max(3, 5)` 显示 4 个重载，均强调第二个参数。
- Esc 关闭，`Tasks.lo` 出现模块候选，点击后变成 `Tasks.load`，一次撤销恢复。见 `module-popup.png`、`module-selected.png`、`module-undo.png`。未保存，入口磁盘 SHA-256 前后均为 `0b73060cafdd65402a73b2262f02462cc8c30674787be1e929c4dd10b6553025`。没有执行工程。
- `module-latency.log` 记录候选已预热且键盘收起时，光标从词内右移到末尾的 5 次样本。设备 `/proc/uptime` 从发出方向键命令至轮询发现同一 PopupWindow 新图层，依次约 230、170、170、150、160 ms，中位 170 ms。含命令和轮询开销，图层出现不能证明像素已呈现。未测首次查询、真机、中文输入法、窄屏大字、TalkBack、实际滚动和浮窗与诊断同时触发的优先级。

## 2026-12-14 Sora Java 成员与参数提示

[实现与限制](./HOME.md#sora-java-成员与参数提示)。本轮均使用三个试验开关、离线 `:app:testDebugUnitTest` 选测和 `:app:assembleIdeProbe`，通过 `tools/with-test-temp.ps1` 串行构建与设备取样。证据目录 `D:/NeLuaJ-Test/p1-sora-java-1214/`，有编译日志、分套件报告、工作台 APK、NavCheck 清单工程副本、安装记录、截图和 UI 树。Android 14 只读 NeLuaJ_UI，1080 × 2340，英文界面，LatinIME。安装后按 SHA-256 比对，只编辑样本，不运行工程。

**首次集成。** `NeLuaJ-Sora-Workbench-75-2026-12-14_11_46_30.APK`，SHA-256 `e545de6c96ae41f4d3cfa1359d356c0eda651955a01057ff4e5812eab775e936`。5 个 JVM 测试类 28 项通过。LuaJ++ SyntaxCheck、TestJavaCompletionBar、TestModuleCompletion、TestEditorAdapter、TestSoraWorkbench 通过。覆盖只读签名、重复参数、点击回调、旧请求失效、模块优先和替换光标。

- 点选 `File.pathSeparator` 得到字段，无括号，仍有同前缀的 `pathSeparatorChar` 候选。点选 `f.getName()` 后光标在右括号外。`activity.setTit` 提供 `setTitle(int)` 与 `setTitle(CharSequence)`，点击后光标在括号内，出现只读参数提示。撤销一次恢复 `activity.setTit`。见 `field-inserted.png`、`instance-inserted.png`、`activity-inserted.png` 和 `undo.png`。
- `M.max(3, 5)` 展示多个重载并加粗第二个参数，见 `overloads.xml` 和同名截图。`File("dir", "name")` 的两个构造器均强调第二个 String。`File("ok").getPa` 有实例候选，内层 `local f={}` 后的 `f.getNa` 没有沿用外层候选。见 `constructor.png`、`direct.png` 和 `shadow.png`。样本含未写完的语句，原有语法浮窗仍可能出现。仅编辑内存，设备文件哈希前后相同。

**追加短调用链后的工作台包。** `NeLuaJ-Sora-Workbench-75-2026-12-14_11_50_54.APK`，SHA-256 `ef2cd7108d17b7fb3fe19b7e111ace7ceb729809d81c862f42768c6b83956550`。证据在上述目录的 `final/`。相同选测 31 项全部通过，无跳过。JavaCatalogTest 5 项、LuaJavaReceiverTest 5 项、LuaJavaCompletionTest 9 项、LuaMembersTest 和 LuaVocabularyTest 各 6 项。含不触发类初始化、不查询线程上下文加载器、动态桥接和重绑定反例、构造器、数组和变长参数、`newInstance` 参数编号、两步返回类型和停用条件。

- 设备上用 `local r=activity.getResources()`、`local dm=r.getDisplayMetrics()` 后点选 `dm.widthP`，显示 `widthPixels int`，插入后无括号。`f.getParentFile().getNa` 词中无提示，末尾点选得到 `getName()`。再次取样 `activity.setTitle()` 的括号内落点及两个只读签名。见 `metrics.png`、`width-inserted.png`、`file-chain.png`、`file-end.png`、`file-inserted.png`、`signature.png` 与 `signature.xml`。未保存，设备入口哈希保持 `5476510d3f2777b8a2d3486c698cfc12fcbb93f992ca40b1c399f82677342287`。
- 本轮未覆盖真机、中文输入法、TalkBack、长签名滚动和候选延迟分布。重载未按实参类型做精确分派，不能用作调用合法性的判定。普通包与默认底包未切换。

## 2026-12-14 Sora 变量配色与匿名导出

[第三批](./LEGACY_ROADMAP.md#p1-编辑器开发批次)包含[变量配色、回车缩进](./HOME.md#sora-变量配色与回车缩进)和[匿名函数导出](./HOME.md#直接返回表中的匿名函数)。初次集成工作台 `NeLuaJ-Sora-Workbench-75-2026-12-14_11_32_03.APK`，SHA-256 `ccdd3144aa02a0b712422fedd8a783125b57b4b6f70e7073d132965b4416b430`。证据目录 `D:/NeLuaJ-Test/p1-sora-batch3-1214/`，含 `build.log`、分套件报告、工程副本和取样包 `ideProbe.apk`。

- JVM 18 个测试类合计 174 项通过，无跳过。共享编辑器 `com.nekolaska.editor.*` 共 155 项。工作台的 LuaStyles、FileHighlight、WorkbenchIndent、LuaDiagnostics 共 19 项。LuaJ++ 语法检查和 TestEditorSelection、TestSoraWorkbench、TestEditorAdapter、TestDefinitionNavigation、TestModuleCompletion 通过。
- [LuaAnonymousExportsTest](../../legacy/app/src/test/java/com/nekolaska/editor/LuaAnonymousExportsTest.kt) 5 项覆盖混合命名和匿名字段、嵌套返回、同名模块、遮蔽、未保存正文、同长度改写、版本失效、重复键和非函数字段。完整表检查能指出 loda，部分表不报告未知成员，动态键与条件值不推断。
- [LuaNameColorsTest](../../legacy/app/src/test/java/com/nekolaska/editor/LuaNameColorsTest.kt) 5 项覆盖初始化右侧、同名参数、循环、lambda、隐式 self、闭包、表键、标签和不完整正文。LuaStyles 核对 CRLF 与具体列。TestEditorSelection 核对深浅默认色、用户覆盖和无效颜色回退。WorkbenchIndent 的 4 组样本覆盖 Lua、布局、JSON、C 类源码、行中切分和 1,024 单元边界。

**首次设备取样。** Android 14 只读 NeLuaJ_UI，1080 × 2340，英文界面，LatinIME，仅安装工作台包并核对安装哈希。使用清单副本 NavCheck，入口和模块替换成语义配色、嵌套匿名函数的最小样本。只编辑、导航和静态分析，没有运行工程。

- 第 6 行 output、value、count 分别为全局、参数、捕获变量。点击第 9 行 Tasks.load 的 load，执行「代码 → 跳转到定义」，落在 app/tasks.lua 第 5 行的 load 字段。原地查找引用，列表为 main.lua:9:7 和 second.lua:3:3。见 `light.png`、`definition.png`、`refs.png`。
- 初版在 LatinIME 显示 then 候选时按键盘回车，新行只有继承的两格。隐藏输入法后回车再输入数字 7，新行有六格和 7。见 `keyboard-enter.xml`、`indent-hidden.xml`。已撤销测试输入。切深色和改字体比例后，恢复光标可能令短行左侧滚出屏幕，向右滑可找回行首。见 `dark.png`、`dark-readable.png`、`font.png`。2340 × 1080 深色宽窗可见变量分色和缩略图，见 `wide.png`。两份源文件的 SHA-256 与推送时一致。

**修正包。** `NeLuaJ-Sora-Workbench-75-2026-12-14_11_37_50.APK`，SHA-256 `53a0b1f40f963716fff1f5c0bc4b6cb1bca22eb5ee18e8ebf0c5b396b482c5ee`。证据在第三批目录的 `final/`。仅在 Sora 插入换行时计算增加的缩进，不以输入法仍显示候选为由跳过。复用现有样式排除跨行注释和字符串。恢复光标时若控件还没有宽高，先恢复选区，完成布局后再滚动到活动端。修正后定向运行 WorkbenchIndentTest 5 项和 SoraSelectionTest 2 项，全部通过。与初次集成去重后为 177 项。

**最终设备取样。** 同一只读 AVD 重新启动，安装后校验修正包哈希。只补受影响路径。在副本末尾的长注释里再写一行和第 5 行相同的 `  if value then`。两处都点行尾，再点 LatinIME 的回车键。第 5 行后得到六个空格（原两格加一级四格），长注释内第 12 行后只保留两格。截图和无障碍树均在 `final/keyboard-enter.*` 与 `final/comment-enter.*`。分别撤销后将光标放回第 5 行末，切到深色、改为 2340 × 1080 宽窗、恢复 1080 × 2340 并设置系统字体比例 1.3。三种状态都能看到行号、行首与当前行，见 `final/dark.png`、`final/wide.png`、`final/font.png`。未开启平板固定侧栏。

`final/files-final.log` 中 main.lua 和 app/tasks.lua 哈希仍与安装后推送的副本一致。两次均未见应用崩溃或 ANR。未测真机中文组合输入、TalkBack、尚未高亮时的多行连续输入、两控件性能对照。未验证普通包界面、Builder、Standard、导出链或 API 26。

## 2026-12-14 Sora 常见文件与长文输入

[第二批](./LEGACY_ROADMAP.md#p1-编辑器开发批次)覆盖[常见文件语法](./HOME.md#sora-常见文件语法)、按需读取和[选区操作](./HOME.md#sora-选区与块注释)。原始证据在 `D:/NeLuaJ-Test/p1-sora-batch2-1214/`。每次使用独立 Android 14 只读 NeLuaJ_UI，1080 × 2340，英文界面、SwiftShader，仅安装工作台试验包并核对已安装 APK 的 SHA-256。使用清单模板副本 NavCheck，未运行工程。

- `before/` 复用[第一批最终包](#2026-12-14-sora-选区与模块诊断) `NeLuaJ-Sora-Workbench-75-2026-12-14_11_03_24.APK`，SHA-256 `5f0b946af8a213af58af41a8faa70e19a1c77e4603937792c956ea1dd73625e9`。
- `after/` 取样包 `NeLuaJ-Sora-Workbench-75-2026-12-14_11_18_23.APK`，SHA-256 `6dc67c450bb188585b58aed95ebd92375b4e8f8d6df1d26418b32f8dbc2bd322`。以下性能数据只对应这两个包。

**长文、输入与候选。** 两轮均在设置打开 Word wrap，重新进入同一工程。入口文件 602,515 字节，602,509 个 UTF-16 单元，3,007 行带换行的正文，含中文、表情和一行 2,403 个字符的注释，超过 524,288 单元上限。两轮均正常折行，源码退回普通文字，无高亮。点第一行注释内，依次输入 1 到 9 和 0，每次 adb 输入后等待 180 ms。收起键盘后从 (735,1780) 到 (735,620) 滑动 4 次，每次 430 ms，间隔 450 ms。切换到 second.lua 后，磁盘首行均为 `--1234567890 40 中文 😀`。原文件 SHA-256 `cb17796aa3f035f972ba34460cdb62712113160a80bedf756eb6bcf9ad508258`，两次保存均为 `c6f9c572d0a65ae3b203737e1feabf3dec142d46b14418bc41975b52f349ab8c`。见两目录下的 `wrap.png`、`typed.png`、`scrolled.png`、`edited.log`。

| 样本 | 输入帧 P50 / P95 | 输入卡顿帧 | 滚动帧 P50 / P95 | 滚动卡顿帧 | 输入后进程 PSS |
|---|---|---|---|---|---|
| before | 17 / 17 ms | 7 / 11 | 19 / 25 ms | 2 / 226 | 143,879 KB |
| after | 17 / 18 ms | 8 / 11 | 8 / 17 ms | 2 / 227 | 140,208 KB |

每段开始前重置 gfxinfo，原始结果为 `input.log`、`scroll.log` 和 `memory.log`。每版仅一次热编辑采样。输入帧很少，卡顿计数多一帧。滚动分位数变低，卡顿帧数相同。不能证明端到端提速或内存峰值下降。可复现的优化来自 TestEditorAdapter 的读取计数，连续两次原生通知立即推进两次修订，合并刷新不读全文，首次按需读取不再重复递增修订。搜索开启时保留全文读取。

两轮在 second.lua 第 4 行输入 `L.lo`，LatinIME 组合中看不到工程候选，收起键盘后出现 `load`。见 `candidate.png` 和 `candidate2.png`。模拟器仅列出 LatinIME，没有测中文输入法、真机、精确输入与候选延迟、内存峰值或两个控件的性能差异。

**多格式与触摸。** 在 after 包依次打开 JSON、XML、Kotlin、JSONC 和 Markdown，见 `json.png`、`xml.png`、`kt.png`、`jsonc.png`、`markdown.png`。JSON 样本为 CRLF，含中文、表情、负数、布尔值和 URL。在第 5 行右花括号前输入 7，只有 7 下方出现波浪线。点按提示 `Line 5: JSON` 和缺少逗号或右花括号的原因。撤销后清除标记，切页后核对正文哈希不变。见 `json-bad.png`、`json-restored.png`、`sources.log`。带注释的 a.jsonc 从文件列表进入编辑器，没有套用 JSON 严格诊断。

长按 Kotlin 的 hello，向左拖左手柄，再按 Shift + 右，只有左端收缩一字符。向右拖右手柄，再按 Shift + 左，只有右端收缩一字符。见 `kt-left*.png`、`kt-right*.png`。此时打开文件抽屉，选区浮栏遮住目录行，见 `newdrawer.png`。

**最终工作台包。** `NeLuaJ-Sora-Workbench-75-2026-12-14_11_24_35.APK` 的原始产物在 `legacy/app/build/outputs/apk/ideProbe/`，证据副本为 `final/ideProbe.apk`，SHA-256 `935cc3357257a4f2562c1f437b292a08321c8c321b4144fb6fbd7cda2ec51b34`。在该包上只复测相关改动。

- 选中 Kotlin 的 hello，点击选区栏的注释图标得到 `/*hello*/`，撤销后重新长按并打开文件抽屉，目录行未被浮栏遮住。见 `kt-select.png`、`kt-comment.png` 和 `kt-drawer.png`。
- XML 首次尝试用手柄选整段标签时范围不准确，未据此修改正文。改用 Home 和 Shift + End 选中第二行完整注释，点击一次去掉外层标记，再次点击恢复，中文和表情保留。见 `xml-comment-selection.png`、`xml-uncomment.png`、`xml-wrap.png`。长按 JSON 的 title，原生栏无块注释按钮，见 `json-select.png`。三份设备文件均与原件哈希相同，见 `sources.log`。以上会话事件记录未见应用崩溃或 ANR。

**定向测试。** 按最终用例去重，JVM 共 51 项通过。初跑 50 项中 49 项通过，WorkbenchCheckTest 假定 LuaJ++ 会拒绝 `{}`，实际未报错。改用已有反例 `local x = )` 和 JSON 反例 `return 1`，重跑该类 2 项通过。最后为 FileHighlightTest 新增语言注释范围用例，重跑该类 4 项通过。其余结果见 `after/TEST-*.xml`，FileHighlightTest 取 `final/`。还覆盖了混合换行及表情、半成品文本、取消、词元和长度上限、JSON 深度、非法编码与空文件。

Lua 语法检查通过。TestEditorAdapter、TestEditorSession、TestModuleCompletion、TestSoraWorkbench、TestEditorSelection、TestBrowserFileOps、TestHomeTranslations、TestEditorLeave 通过。浏览器套件首次在剪切重试前失败，旧 EditorUtil 替身缺少生产代码已经使用的 bufferText，补齐替身后连同后缀路由测试通过。未改剪切逻辑。其他格式以 JVM 为主，未覆盖完整语言语法。未重新验证普通包、Builder、Standard、导出流程或 API 26。

## 2026-12-14 Sora 选区与模块诊断

[第一批计划](./LEGACY_ROADMAP.md#p1-编辑器开发批次)合并验证[选区和注释](./HOME.md#sora-选区与块注释)与[模块报错点](./HOME.md#sora-报错点提示)。两次均为 Android 14 只读 NeLuaJ_UI 新会话，1080 × 2340、英文界面。只安装工作台试验包，核对安装后的 APK 哈希。证据在 `D:/NeLuaJ-Test/p1-sora-batch1-1214/`，界面修正后的取样在其 `final/` 子目录。

- 首次集成包 `NeLuaJ-Sora-Workbench-75-2026-12-14_10_58_14.APK`，SHA-256 `ec3db640554680f16246d2550cee0f46ce958ac60e3546fa9e97d456e238e4bb`。清单副本 NavCheck 入口含中文、表情、`TextView` 和 `Tasks.load()`。拖选得到 `android.widget.TextView`，点按可见复制导入和查看 API 两个菜单项，未执行这两项。块注释一次撤销后恢复原选区。见 `drag-class.png`、`class-menu.png`、`comment.png`、`undo.png`。
- 先在副本注释中复制 `loda`。第一次键盘框选偏移一位，实际替换成 `Taskslodad()`，已撤销，核对正文后才继续。将未保存的第 5 行改为 `Tasks.loda()`，执行「代码 → 检查模块调用」。列表仅显示一处 5:7，点选后波浪线仅覆盖 `loda`。点按可见 `app/tasks.lua does not export loda`。撤销一次恢复 `Tasks.load()`，旧标记消失。另在第 3 行首输入 7，语法浮窗仍可显示。见 `loda-buffer.png`、`issues.png`、`module.png`、`fixed.png` 和 `syntax-detail.png`。
- **最终工作台包** `NeLuaJ-Sora-Workbench-75-2026-12-14_11_03_24.APK`，SHA-256 `5f0b946af8a213af58af41a8faa70e19a1c77e4603937792c956ea1dd73625e9`。首次集成时弹出类名栏会推移正文，原图标偏大，长按可能连选模块名和点号。修正后定向复测。长按 `TextView` 选中完整类名，提示位于底部，拖动时正文行位置稳定。点新图标只注释拖选范围，撤销一次恢复。长按 `Tasks.load` 的成员只选中 `load`。见 `final/class.png`、`final/drag.png`、`final/comment.png`、`final/undo.png` 和 `final/member.png`。最终包未重复执行模块检查。
- 本批 JVM 17 项通过，LuaMembersTest 6、LuaDiagnosticsTest 7、LuaStylesTest 2、SoraSelectionTest 2。覆盖真实清单模板、带表情和 CRLF 的未保存正文、两种诊断的到达顺序、部分结果、两端与活动端变化。Lua 定向套件 TestEditorSelection、TestSoraWorkbench、TestDefinitionNavigation、TestEditorAdapter、TestEditorLeave、TestEditorSession、TestHomeTranslations 通过。含同文不同位置、组合输入模拟、相邻长注释、模块版本复核、暂停和回调失效。界面修正后重跑相关三套 Lua 行为及 20 份 Lua 源码语法检查。
- 两次均未运行或保存工程。最终控件正文与原件一致，入口和模块磁盘哈希未变，事件日志未见崩溃或 ANR。未构建普通包、Standard 或导出用户 APK。LuaEditor 侧的共用图标及类名操作未在设备复测。中文组合输入、真机、大文件性能和 API 26 仍无新增证据。

## 2026-12-14 Sora 报错点提示

[内置诊断浮窗](./HOME.md#sora-报错点提示)已在 `NeLuaJ-Sora-Workbench-75-2026-12-14_10_47_37.APK`，SHA-256 `fc79515d2421e644d32f20e5fd2a07552cd3a73d8911fa501278f1834b289994` 验证，安装后核对设备端哈希一致。普通 Debug 为 `app-75-2026-12-14_10_47_37.APK`，SHA-256 `cb348c8bbcd6c6e9885cbd5a79593b818ab579a70991cd88605fb7a1a28bbd73`。[三包隔离记录](./RUNTIME_INVENTORY.md#报错点提示接入后)和设备证据保存在 `D:/NeLuaJ-Test/p1-sora-tooltip-1214/`。

- LuaDiagnosticsTest 3 项和 LuaSyntaxTest 4 项通过，核对实际编译器消息、Sora 详情、UTF-16 与 CRLF、末尾空行锚点、无行号和不可用结果。TestSoraWorkbench、TestEditorAdapter、TestTabletMode、TestEditorSession、TestHomeTranslations 通过。覆盖切回 Sora 后隐藏 LuaEditor 原错误条。18 份 Lua 源码语法通过。
- Android 14 只读 NeLuaJ_UI，1080 × 2340，英文界面，清单工程副本 NavCheck。初始第 4 行为 `local x = )`。该行出现红色波浪线，底部没有错误条。点按右括号附近，键盘打开，代码上方的 Sora 浮窗显示 `Line 4: LuaJ++` 和编译器原文 `unexpected symbol 41 near )`。点第 5 行收起浮窗，波浪线保留。把右括号改成 7 后波浪线消失，未再次出现底部提示。见 `opened.png`、`tooltip.png`、`away.png`、`corrected.png`。
- 未执行工程或保存编辑，入口与模块磁盘哈希不变。事件日志未见崩溃或 ANR。尚未核对深色主题、中文界面与真机。仅定位首个语法错误所在行，原始消息有时包含编译器内部符号编号，未接入多错误或快速修复。普通包未安装复测。

## 2026-12-14 Sora 词表补全

[词表与工程成员](./HOME.md#sora-词表补全)共用一条候选栏。首轮 `NeLuaJ-Sora-Workbench-75-2026-12-14_10_32_10.APK`，SHA-256 `66828f78a0315d0c9f12ee3d4d18ed5ca6a1c363a84958f394ca596fe3c796a1`。普通 Debug 为 `app-75-2026-12-14_10_32_10.APK`，SHA-256 `89a38aa37edb407c02b6249649227e4e8512b0c95003f5800438040f943783d7`。输入连接调整后单独重建工作台，最终 `NeLuaJ-Sora-Workbench-75-2026-12-14_10_35_29.APK`，SHA-256 `cf76f6e1a6bcae1e30a4e3669e4a5e036c3dc1cf65366c7e5ed575a643a7c37b`。两次均为 Android 14 只读 NeLuaJ_UI 新会话，1080 × 2340，硬件键盘开启。各自安装后核对设备端 APK 哈希一致。只编辑清单测试副本 NavCheck，未运行工程。两次均未保存，入口与模块磁盘哈希保持原样，事件日志未见崩溃或 ANR。见[包隔离](./RUNTIME_INVENTORY.md#词表补全接入后)。

**首轮证据**位于 `D:/NeLuaJ-Test/p1-sora-words-1214/`。

- LuaVocabularyTest 与 LuaMembersTest 各 6 项通过。覆盖词表发布、大小写、调用括号、UTF-16、字符串与注释、同名包遮蔽、动态写入和上限。TestModuleCompletion 增补用例在原实现失败，接入后与 TestEditorAdapter、TestSoraWorkbench、TestTabletMode、TestEditorSession 共 5 套通过。含组合状态模拟、换控件、旧回调失效、项目优先与替换后通知 IME。18 份 Lua 源码语法通过。
- 样本含中文和表情，预留 `math.r`、`Tasks.l` 两个未完成前缀，语法错误条来自该样本。输入 `a` 后显示 rad、random、randomseed，点 random 只替换 ra，单次撤销恢复 `math.ra`。输入 `o` 后 `Tasks.lo` 只有 load，选择得到 `Tasks.load`。见 `package.png`、`chosen.png`、`undone.png`、`member.png`、`keyword.png`。
- 裸词 `ret` 首项为 return，点击后只替换该前缀。行注释内输入未弹出候选，`textvi` 可选 TextView。见 `return.png`、`comment.png`、`class.png`、`ime.png`。该轮的软键盘没有出现，`input-method.log` 显示 SoraPane 的 inputType 为 0。

**输入连接复测**位于 `D:/NeLuaJ-Test/p1-sora-ime-1214/`。仅试验工作台取消 Sora 对硬件键盘的软输入禁用。样本入口含 `Tasks.load()`，留出第 5 行用于输入。

- 系统允许同时显示软键盘时，点击编辑区出现 LatinIME，inputType 为 0x20001。逐键点按 r、e、t，带下划线的组合文本保留，只有系统候选。按返回键收起键盘后，应用词表出现 return。点选得到 return，撤销一次恢复 ret，未再次打开候选。见 `keyboard.png`、`input-method.log`、`soft-ret.png`、`soft-commit.png`、`accepted.png`、`soft-undo.png`。
- 会话内将同时显示软键盘的系统选项改为 0，显式点按编辑区仍可显示软键盘。不能承诺外接键盘时点按总会隐藏软键盘。移开光标再返回未恢复已取消的词表。见 `hardware.png`、`moved.png`。本次只覆盖 AOSP 英文输入法，未验证中文输入法、真机、触摸拖选、API 26 或大文件延迟。

## 2026-12-14 Sora 语言功能

[高亮、错误提示与缩进格式化](./HOME.md#sora-语言功能)只在试验工作台的 Sora 控件启用。安装 `NeLuaJ-Sora-Workbench-75-2026-12-14_10_23_39.APK`，SHA-256 `b2e6aa965534be712938c16e582a763c7b73076725131b22f94098da7eb47221`。安装后读取设备端 APK 核对一致。同批普通 Debug 为 `app-75-2026-12-14_10_23_39.APK`，SHA-256 `17e21bbfc0e7534721cc53be925c01a6d343ff201a07a570d08667ac6d8ebc0e`。三包数据见[工作台隔离](./RUNTIME_INVENTORY.md#2026-12-14-sora-工作台隔离)。本地证据位于 `D:/NeLuaJ-Test/p1-sora-language-1214/`。

- [定向 JVM 测试](../../tests/README.md#sora-语言功能)通过 16 项，LuaHighlight 5、LuaStyles 2、LuaSyntax 4、LuaFormat 5。覆盖长注释、未闭合文本、扩展语法、混合换行、代理对、超限拒绝和选区映射。Lua 定向套件 TestSoraWorkbench、TestEditorAdapter、TestTabletMode、TestEditorSession、TestEditorLeave、TestDefinitionNavigation、TestModuleCompletion、TestHomeTranslations 全部通过，含跨文件及释放后回调丢弃。17 份 Lua 脚本语法通过。
- Android 14 只读 NeLuaJ_UI，1080 × 2340，新会话仅安装工作台试验包。用清单模板副本 NavCheck，替换副本入口为带中文、表情、长注释、嵌套函数和 `Tasks.load()` 的样本。未执行工程代码。可见关键字、函数、字符串、数字与多行注释分色，见 `opened.png`。
- 点击格式化，保存并回读 `formatted.lua`，逐字节比对仅第 4 至 6 行分别增加 4、8、4 个空格。长注释内部空白保留。撤销一次再保存，恢复原文件 SHA-256 `17c7c8f4a42d970605645848736d28a1bf16fc49fbe5d15c9e9b174463ee0c42`。见 `formatted.png`、`formatted.xml`、`undo.log`。
- 第 2 行行首输入数字 7，未保存正文为 `7local Tasks ...`。自动错误条和手动检查均定位第 2 行，有波浪线。编译器原始信息含内部编号 `unexpected symbol 316 near 7`，未做人类可读的转换。此时格式化拒绝回写。撤销该输入后错误条和波浪线消失，手动检查显示 `No Errors`。完整正文与原文件一致，入口与模块磁盘哈希未变。见 `invalid.png`、`manual.png`、`refused.png`、`fixed.xml`、`valid-check.png`、`final-hash.log`。
- 事件日志未见 ANR 或崩溃。未重复测试上轮的导航、切换冲突、Builder 导出。未安装普通 Debug 或 Standard。本轮未覆盖真机组合输入、非空选区拖动、深色主题、大文件性能或 API 26。词表补全待迁移。

## 2026-12-14 Sora 工作台试验

[真实工作台](./HOME.md#sora-工作台试验)在独立包 `github.znzsofficial.neluaj.ideprobe.workbench` 验证。最终安装的 `NeLuaJ-Sora-Workbench-75-2026-12-14_10_08_40.APK` 与设备端 SHA-256 均为 `4b6dbdcd0bceb03106020c57defe2f8173b8bd49c63d4783deb1fcf4045249b0`。本轮普通 Debug 为 `app-75-2026-12-14_10_08_40.APK`，SHA-256 `5a4a89a85300bdc00b01772055612f0cf9e777253c546ae3e9187b353205cc47`。三包和依赖见[工作台隔离](./RUNTIME_INVENTORY.md#2026-12-14-sora-工作台隔离)。本地记录在 `D:/NeLuaJ-Test/p1-sora-workbench-1214`。

- 桌面定向 Lua 测试通过 10 套，含 TestSoraWorkbench、TestEditorAdapter、TestTabletMode、TestEditorSession、TestEditorLeave、TestDefinitionNavigation、TestModuleCompletion、TestPendingNavigation、TestHomeTranslations、TestProbeFile。新增切换失败不解绑、过期回调、右开区间、原生编辑与缩略图切换用例。补齐离开测试中已有的正文和释放接口模拟。17 份 Lua 源码语法和 18 项隔离工具测试通过。
- 初版 10:02:18 试验包能打开工程，切换时弹窗构造器不可见。临时脚本用于确认问题，随后改为显式绑定并重新构建。以下均来自新建的 Android 14 只读 NeLuaJ_UI 会话和最终 APK，未替换设备脚本。只打开清单测试副本 `NavCheck`，没有执行工程代码。
- 1080 × 2340，Sora 打开 261 行 `main.lua`，从第 3 行 `Tasks.load()` 跳到 `NavCheck/app/tasks.lua` 第 15 行。切到 LuaEditor 后用「返回上一位置」回到第 3 行，再切回 Sora。返回和切回后光标均在 `load` 的 l 后。「查找引用」列出 `main.lua:3:7` 与 `second.lua:3:3`。见 `definition-final.png`、`legacy-final.png`、`returned-final.png`、`sora-final.png` 和 `refs-final.png`。
- 首行注释输入 7，保存读盘为 `-- 407`，撤销一次后保存恢复原始 SHA-256。再输入 8，先保留磁盘原件 `before.lua`、完整编辑正文 `buffer.lua` 和光标截图 `caret-before.png`。核实缓冲仅多出 8 后，将磁盘首行由 40 等长改为 41。尝试切到 LuaEditor 提示保存失败，仍显示 Sora，`blocked.xml` 正文等于本地稿 408，磁盘仍是 41。将测试副本还原到 40 后重试，保存为 408 并切换成功。
- 后台保存工作区后重启试验应用，1440 × 2340 下重新打开测试工程，恢复 LuaEditor、两个标签和 408。切回 Sora 后拖动缩略图，视口从首行移至第 181 行附近。搜索 408，将唯一命中替换为 40，一次撤销恢复完整本地稿，重做并保存。最终 `main.lua` 和 `NavCheck/app/tasks.lua` 分别恢复到原 SHA-256 `c77f12a2b547ecfc05040624db13fe9c55cb78aa0eccb560b12ca66ff2501e64` 和 `e2c117c89fb614ac9b1c645403b412470bd60b76edef8fda955632c00965fbb5`。见 `widelegacy.png`、`widescroll.png`、`replace-undo.xml`、`end.log`。
- 本轮未在普通 Debug 或真机复测，不涵盖 API 26、组合输入、跨控件非空选区方向、折行长文性能、深色和无障碍。切换后不迁移撤销栈。LuaJ++ 高亮、格式化、语法提示和原生词表未在 Sora 上交付。私有样本版已改用共用适配器，仅验证脚本和桌面行为，未重新安装该版。

## 2026-12-14 左右方向键与代理对

下方[首次对照](#2026-12-14-sora-核心试验)发现 LuaEditor 选中 😀 后替换可写出问号。对本地 JAR 的 `javap` 输出确认左右键直接调用内部控制器，控制器每次移动一个 UTF-16 码元。由 [EnhancedLuaEditor](../../legacy/app/src/main/java/com/androlua/EnhancedLuaEditor.java) 处理左右键经过的代理对，未修改原 JAR。[Utf16CaretTest](../../legacy/app/src/test/java/com/androlua/Utf16CaretTest.java) 3 项通过，含中文、相邻代理对、孤立代理码元及首尾。

| 修复后 APK | SHA-256 |
| --- | --- |
| `app-75-2026-12-14_09_50_01.APK` | `092762443af47d1b186f4ca2af645e7a161fa28800de68c467aa0db21396b56d` |
| `NeLuaJ-Sora-Probe-75-2026-12-14_09_50_01.APK` | `b503b74e6e45525ec3c826e6dbfdb96a7164ab2108c49c24bc9f5af6443faa4d` |
| `NeLuaJ-Standard-75-2026-12-14_09_50_01.APK` | `a03ad14d079d8fcf98f67e55b4abe78351b5282a351f00b9025af5a8367bc198` |

- Android 14 新的只读 NeLuaJ_UI 会话，核对安装的试验包哈希。打开后切到 LuaEditor。首次点击后选区截图仍在第一行开头，数字 5 写在第一行，已撤销并核对原文。该次未选中目标，不计入有效样本。
- 控件获取焦点后，第二行末尾按 Shift+左键，另一次先按左键再按 Shift+右键。两次均用截图确认选中 😀，输入数字 5，读盘均为 `-- 中文 5`。第一次撤销去掉 5，第二次撤销恢复完整的 😀，均逐次保存后核对。LuaEditor 替换选区仍需两次撤销，Sora 在首轮样本上只需一次。两控件间未同步撤销历史。
- 证据目录 `D:/NeLuaJ-Test/p1-sora-1214/keys/`，见 `left2.png`、`right.png`、对应的 replace/undo1/undo2 文本、`test.xml` 和 `fixed.json`。本次启动无 ANR 记录。设备操作仅覆盖试验包内的同一控件，未在完整工作台重跑，也未证明触摸、剪贴板、输入法或上下方向键的选区都安全。三包通过 16 项隔离检查，导出仍以修复前的[成对取样](./RUNTIME_INVENTORY.md#2026-12-14-sora-依赖隔离)为准。

## 2026-12-14 Sora 核心试验

[双开关试验](./IDE_DEPENDENCIES.md#sora-核心试验)使用 `legacy/app/build/outputs/apk/ideProbe/NeLuaJ-Sora-Probe-75-2026-12-14_09_24_52.APK`，SHA-256 `4bf31913e58f7cb983d41f506f72a5b51203cd990d7c8aefc24f3d3d8a10146b`。同轮普通 Debug 为 `app-75-2026-12-14_09_32_13.APK`，SHA-256 `403e46182ef1cbff07fb819fbe0c6e81617a9ee7786aef4e0813be79db984952`。Standard 和包体对照见[运行时记录](./RUNTIME_INVENTORY.md#2026-12-14-sora-依赖隔离)。证据目录 `D:/NeLuaJ-Test/p1-sora-1214/`。

- `TestProbeFile` 三组通过，覆盖重建、保存后重开、等长外改、显式恢复、草稿落盘失败、文件丢失、部分提交及迟到的写入。入口和两个试验 Lua 脚本通过 SyntaxCheck。工具侧 16 个用例通过，包含错误版本、依赖漂移、额外模块、非试验包残留类或脚本。

Android 14 的只读 NeLuaJ_UI 模拟器，核对已安装的 `.ideprobe` 包哈希。冷启动模拟器耗时约 211 秒，首次打开时 System UI 与试验应用均报过无响应。等待后可看到样本页，停止并重启试验进程后执行下列操作。事件日志 `anr.log` 还记录蓝牙、权限控制器及电话服务超时，试验包是 SplashWelcome 焦点事件等待 5012 ms。系统稳定后卸载并重新安装同一哈希，冷启进入样本页，未新增 ANR（`new-install.xml`、`anr-recheck.log`）。保留首次异常，未定位根因，不作为性能结论。

1. 私有 `no_backup/sample.lua` 第一行注释从 `-- 40` 输入数字 7。Sora 保存、撤销后保存、重做后保存，逐次读盘为 407、40、407。切换到 LuaEditor 再切回，重开同一文件。
2. 在第二行 `-- 中文 😀` 末尾输入 8，退到后台。保存冲突前原件 `before.lua`、草稿 `snapshot.xml` 和恢复后页面 `before-change.xml`。草稿含文件版本、完整正文与 UTF-16 光标 16。停止并重启进程，未保存的 8 恢复，磁盘仍无 8。
3. 「模拟改写」再次保留草稿并追加 `-- external` 到磁盘。点保存提示冲突，磁盘未变。「重载磁盘」显示外改，「恢复草稿」恢复本地 8 和光标 16，磁盘仍保留外改。再次明确保存后 `final.lua` 与原草稿正文一致。这是显式整份覆盖，未自动合并。
4. 切至 LuaEditor 后可见光标位于 8 后（`legacy-screen.png`）。在同一注释末尾输入 9，保存、撤销后保存、重做后保存分别读到 😀89、😀8、😀89，切回 Sora 重开结果为 😀89（`back2.xml`、`sora-screen.png`）。

5. 首轮对照还发现一个既有差异。同一行末按 Shift+左键再输入 5，Sora 将 😀 替换为 5，撤销一次恢复。LuaEditor 第一次修改了前面的空格，另一次选区截图 `legacy-shift.png` 覆盖 😀，写盘却得到 `-- 中文 ?5`，对应 `legacy-shift-replace.txt` 中的 3F 35。一次撤销留下问号，第二次才恢复原文。后续键盘修复单独取样。

未接入工作台，未验证拼音组合输入、长行和大文件、进程意外终止前未触发暂停的输入、性能或 API 26。切换不迁移撤销栈。

## 2026-12-14 输入通知与缩略图

本体 `legacy/app/build/outputs/apk/debug/app-75-2026-12-14_09_06_49.APK`，SHA-256 `809b082f757d730c9bed27a130bc8925434aca475bd053ab301dba8505278295`。同哈希副本、测试和构建日志保存在 `D:/NeLuaJ-Test/p1-input-1214/`。仅构建本体普通 Debug，未重跑全量 JVM、Builder 和底包矩阵。

- 用本地 JAR 的 `javap` 输出核对 TextWarrior 控制器的编辑标志、原内置监听和输入法路径。新增用例在适配前因缺少监听入口失败。定向 `TestEditorAdapter`、`TestDefinitionNavigation`、`TestModuleCompletion`、`TestEditorSession`、`TestTabletMode` 通过。模拟同一周期内输入再恢复、撤销只刷新一次、换文件、解除监听、旧候选与旧导航作废。LuaJ++ 语法检查见 `syntax.log`。
- [TextWarriorViewportTest](../../legacy/app/src/test/java/com/androlua/TextWarriorViewportTest.java) 4 项通过，覆盖折行后的可见中心、精确行边界与部分可见、拖动插值及滚动上下限、十万行无布局回退。折行测试使用模拟行映射。
- Android 14 只读 AVD，设备端 APK 与上方哈希一致。使用未运行的 `NavCheck` 测试副本，主文件共 261 行。先保存原件并核对磁盘哈希。LatinIME 数字键盘在末行注释 `-- end` 后输入 `7`，保存后 7,391 字节，与原件追加 `7` 逐字节一致。顶栏撤销一次后保存恢复原来的 7,390 字节，SHA-256 `c77f12a2b547ecfc05040624db13fe9c55cb78aa0eccb560b12ca66ff2501e64`。见 `numeric.png`、`ime.lua`、`undone.lua`。未验证中文输入法多阶段组合。
- 同设备 1080 像素宽、密度 420，系统字号比例 1.2 时缩略图让位，1.0 时显示。拖动缩略图从文件末尾定位至第 127 行，正文和遮罩同步（`minimap.png`、`scrolled.png`）。字号切换恢复布局后，滑动正文从约 98–127 行变为 108–137 行，缩略图随动，光标仍在第 127 行（`settled.png`、`swipe4.png`）。早期两次手势截图未见移动，只按已观察到的变化记结果。已还原临时字号并关闭模拟器。未量化滚动性能或验证第二个控件。

## 2026-12-14 编辑器适配

本体 `legacy/app/build/outputs/apk/debug/app-75-2026-12-14_08_54_10.APK`，SHA-256 `13b6ae92108c31f5beda1834419c2574ca19d9de0aacf6e3d37d821f80f975c0`。使用 `tools/with-test-temp.ps1` 串行执行，日志与同哈希副本在 `D:/NeLuaJ-Test/p1-adapter-1214/`。离线 `:app:assembleDebug` 通过，8 个改动脚本均通过 LuaJ++ 语法检查，APK 内对应资产与源码逐字节相同。

- [TestEditorAdapter](../../tests/TestEditorAdapter.lua) 在实现前因模块缺失失败，实现后覆盖跨行反向选区、UTF-16 代理对、等长编辑、纯光标和选区变动、撤销重做、同一路径切出切回、空文档及补全取样上限。
- `TestDefinitionNavigation` 使用真实适配器和模拟视图，通过定义、引用、诊断和返回用例，新增只动选区另一端即取消异步跳转。`TestEditorSession` 通过搜索单批撤销、布局刷新、草稿与保存冲突、缩短文件后光标限制等用例。`TestModuleCompletion` 通过。
- Android 14 `NeLuaJ_UI` 只读 AVD 覆盖安装此 Debug，设备 APK 哈希一致。冷启动曾见系统界面无响应，等系统恢复后打开测试清单副本 `NavCheck`，没有运行工程。第一次点按未观察到切换，未确认当时光标。重新确认光标在第 3 行 `Tasks.load` 的 `l` 后，经「代码」跳至 `tasks.lua` 并返回 `main.lua`。首行有中文与 emoji。返回前后第 3 行光标横坐标 347 → 318，行号栏分隔线 101 → 72，相对位置均为 246 像素（`check.png`、`gotodef.png`、`back.png`）。两文件 SHA-256 前后相同。偏好文件只读到 `lastFile`，没有独立实测 `lastSelect` 数值或进程重启恢复。未在设备重跑保存冲突和批量替换。
- 本轮只改 Lua 调用链，未重跑 JVM、Standard 或 Builder 导出矩阵。直接输入通知和滚动适配仍待完成。未引入 Sora，未切换默认底包。

## 2026-12-13 IDE 依赖隔离

本体 `legacy/app/build/outputs/apk/debug/app-75-2026-12-13_23_22_19.APK`，SHA-256 `561840a4dbc0b0b9c413bd037cfe419057b44157ef2f006d794d6eb2e6c9a7ad`。Standard、独立试验包、测试 Builder、七份成品的哈希和对照条件见[运行时盘点](./RUNTIME_INVENTORY.md#2026-12-13-ide-依赖隔离)，证据在 `D:/NeLuaJ-Test/ide-isolation-1213/`。

- 开关关闭时，`ordinary.json`、`recheck.json` 与变更前的 `before.json` 逐字节相同。打开后仅试验变体多出两个本地库。隔离工具 11 项测试通过。普通本体 JVM 强制复跑 466 项通过，其中编辑器 125 项，零跳过。
- 首轮 JVM 测试通过后 Windows 仍占用 JNA DLL，外层清理脚本失败。已增加有界重试，释放后清理本次残留并复跑，命令退出码为 0。模拟短暂文件锁时也能回收目录、还原环境，原命令的退出码 17 保留。
- Android 14 只读 AVD 验证三包共存及试验页调用。移除工具后两条普通路径的六份成品和手选试验底包的空工程均可启动。仅反向对照成品带入试验类与资源键。此次未进入编辑工作台或改动用户工程，未复测编辑器冲突与跳转，相关证据沿用下方对应包。未接入 Sora，API 26 继续暂停。

## 2026-12-13 问号条件语句

本体 `legacy/app/build/outputs/apk/debug/app-75-2026-12-13_23_03_02.APK`，SHA-256 `dd8e60b32519476fa174be58ac566b2ecbc45c98a83dbb50d6e45adc1e81ce58`。证据与同哈希副本在 `D:/NeLuaJ-Test/p1-qstmt-1213/`，上一包在 `previous/`，本轮中间包及其报告在 `intermediate/`。构建与设备任务串行，使用 `tools/with-test-temp.ps1` 和 D 盘临时目录。

**只编译取样**。仓库补丁编译器对 104 个样本接受 89 个、拒绝 15 个（`samples.log`、`more.log`、`extra.log`）。复验 89 个正例、[HOME 示例](./HOME.md#问号条件语句)、设备主文件与编辑器的 `Actions.lua`、`SelectMain.lua` 共 93 个文件通过。可编译的多目标赋值等仍可能超出编辑器支持范围。

- `Boundary.java` 读取函数原型与常量，未执行样本。第一支直接声明 `local X` 后，紧随语句的 `X.after()` 使用外层变量。改为第二支直接声明，后续读取不再把 `X` 作为全局名。编辑器因此保留第二支对后文的遮蔽，同时拒绝把条件初始化认作确定的导入或局部函数（`boundary.log`）。
- `Semicolon.java` 用 22 组对照核对 `else` 的归属（`semi.log`）。内层 `?` 第一支以 `x=lambda z -> z;` 或 `x=if c 1 else 2;` 结尾时，返回列表消耗分号，随后的 `else` 仍属 `?`。改成 `x=lambda z => f();` 或把整个表达式放进括号，分号保留，`else` 转归外层 `if`。

**桌面回归**。实现前编辑器 111 项里有 7 个新增用例失败（`before.log`、`before.xml`）。首轮全量 464 项通过，再按分号取样修正边界并补两项对照。最终 `:app:verifyRuntimeTakeover :app:testDebugUnitTest :app:assembleDebug` 成功。466 项 JVM 测试无失败、错误或跳过，含编辑器 125 项，其中 [LuaQuestionStatementTest.kt](../../legacy/app/src/test/java/com/nekolaska/editor/LuaQuestionStatementTest.kt) 24 项（`gradle.log`、`final-reports/`）。定向 `TestDefinitionNavigation`、`TestEditorSession`、`TestModuleCompletion` 三套 Lua 行为通过。

**Android 14**。只读 AVD `NeLuaJ_UI` 覆盖安装完整 Debug 并冷启动，版本码 75，版本名 `75_20261213_2303`。Debug 签名验证通过，设备 `base.apk` 与构建产物哈希一致。核对 5 个编辑器类，9 个解压脚本与资源哈希匹配。未注入测试代码，未运行清单模板副本 `NavCheck`。

1. 主文件首行含中文和 emoji。第 7 行在反引号后的块内从 `Tasks.lo()` 点选 `load`，未保存即查到 7 项。主文件命中 `3:8`、`7:11`、`10:28`、`11:7`、`12:11`、`12:29`，另有 `second.lua:3:3`。选中第 10 行同名局部变量的初始化器，再返回第 7 行，光标横坐标恢复为 521（`refs.xml`、`caret-report.txt`）。
2. 调用检查只列出 `8:11` 的 `loda()`，排除第 5 行局部表上的 `bad()`。定位后返回第 7 行同一列。撤销一次恢复 `lo()`，光标横坐标回到 463，检查列表增加 `7:11`（`issues.xml`、`undo-check.xml`）。原有局部同名提示仍可见。
3. 从第 3 行条件里的 `load` 跳到模块第 15 行 `function M.load()`，再返回原字符。第 3 行顶端均为 590，光标横坐标 347 → 318，行号栏分隔线 101 → 72，相对位置一致（`loadTarget.png`、`gutter.txt`、`borders.txt`）。主文件查找前、未保存查找期间和撤销返回后磁盘哈希一致，模块前后哈希也一致。

本轮通过控件树和截图核对位置，未直接读取进程内 UTF-16 偏移。冲突处理沿用[前次取证](#2026-12-13-lambda-作用域与冲突回归)，本轮未另造冲突。未测全新安装、真机、Release 或 CI。API 26 继续暂停，未改 Builder 或默认底包。

## 2026-12-13 条件表达式

本体 `legacy/app/build/outputs/apk/debug/app-75-2026-12-13_22_47_58.APK`，SHA-256 `bf5906ef2336fca3d445d9800a83a9290996715903e17353d94f18e69385bf3c`。证据和同哈希副本在 `D:/NeLuaJ-Test/p1-cond-1213/`。上轮包留在 `previous/`，首轮构建与测试报告留在 `intermediate/`。构建与设备任务串行，使用 `tools/with-test-temp.ps1` 和 D 盘临时目录。

**语法边界**。仓库补丁编译器对 93 个探测样本只编译，57 个通过、36 个拒绝（`samples.log`、`more.log`、`prefix.log`、`boundaries.log`）。其中包括编辑器主动跳过的可编译写法。直接写在数值循环头中的条件表达式会把逗号后的值计入分支返回列表，致使循环上界缺失（`boundaries/4.lua`）。`Boundary.java` 只读编译结果，`boundary.log` 对比了调用参数列表中的两种写法。直接传条件表达式时，末尾的 `extra()` 在内层函数中，用括号包住条件表达式后，`extra()` 留在外层调用。语法复验包括 57 个正例、[HOME 示例](./HOME.md#条件表达式)、设备主文件及编辑器的 `Actions.lua` 和 `SelectMain.lua`，共 61 个通过。

**回归**。改动前编辑器 90 项中有 6 个新增用例失败（`before.log`、`before.xml`）。首轮 440 项 JVM 通过，再补真分支嵌套和带 `do` 的循环、选择语句头。最终 `:app:verifyRuntimeTakeover :app:testDebugUnitTest :app:assembleDebug` 成功。442 项 JVM 测试无失败、错误或跳过，含编辑器 101 项，其中 [LuaConditionalScopeTest.kt](../../legacy/app/src/test/java/com/nekolaska/editor/LuaConditionalScopeTest.kt) 20 项（`gradle.log`、`jvm-reports/`）。定向 `TestDefinitionNavigation`、`TestEditorSession`、`TestModuleCompletion` 三套 Lua 行为均通过。

**Android 14**。只读 AVD `NeLuaJ_UI` 覆盖安装完整 Debug 并冷启动。版本码 75，版本名 `75_20261213_2247`，Debug 签名验证通过。设备 `base.apk` 与构建产物哈希一致，已核对包内 5 个编辑器类、9 个解压脚本和资源。未注入测试代码，未执行清单模板副本 `NavCheck`。

1. 主文件首行有中文与 emoji。普通 `if` 的第一支用条件表达式初始化同名局部 `Tasks`，假分支嵌套前缀 `?`。第 7 行从 `Tasks.lo()` 点选 `load` 后直接查引用，主文件命中 `4:26`、`5:11`、`7:11`、`11:9`、`13:7`，另有 `second.lua:3:3`。点选第 4 行再返回，光标回到第 7 行横坐标 521（`refs.xml`、`caret-report.txt`）。
2. 调用检查只列出 `8:11` 的 `loda()`，未计入第 9 行局部表的 `bad()`。跳转并返回后光标仍在第 7 行同一列。撤销一次后横坐标回到 463，列表增加 `7:11` 的 `lo()`（`issues.xml`、`undo-check.xml`）。原有的局部同名提示仍可见。
3. 第 5 行的 `load` 跳到模块第 15 行的 `function M.load()`，再返回原字符。第 5 行顶端均为 720，光标横坐标 434 → 405，行号栏分隔线 101 → 72，相对位置一致（`loadTarget.png`、`gutter.txt`、`borders.txt`）。主文件查找前、未保存期间及撤销返回后磁盘哈希一致，模块前后哈希也一致。

本轮按控件树和截图核对位置，未直接读取进程内 UTF-16 偏移。冲突处理沿用[前次取证](#2026-12-13-lambda-作用域与冲突回归)，未另造冲突。未测全新安装、真机、Release 或 CI。API 26 继续暂停，Builder 和默认底包未改。

## 2026-12-13 分支作用域

本体 `legacy/app/build/outputs/apk/debug/app-75-2026-12-13_22_29_34.APK`，SHA-256 `834d013782cfc6a64f90b443dd8551526040969b91314ac4b37661fc0409cf37`。证据和同哈希副本在 `D:/NeLuaJ-Test/p1-branch-1213/`，上一包保存在 `previous/`。构建和设备任务串行，使用 `tools/with-test-temp.ps1` 和 D 盘临时目录。

**编译器取样**。仓库补丁编译器只编译 60 个探测样本，35 个通过、25 个拒绝（`samples.log`、`extra.log`）。`Boundary.java` 读取编译结果，未执行生成的函数。`boundary.log` 显示首个分支内声明的局部变量在下一条 `case` 的匹配值、正文和 `default` 中已失效。`switch` 的返回值在当前函数，`when` 的返回值在独立的内层函数。复验 35 个正例、设备主文件、编辑器的 `Actions.lua` 和 `SelectMain.lua` 共 38 个通过（`syntax-pass.log`）。支持范围见 [switch 与 when 分支](./HOME.md#switch-与-when-分支)。

**桌面回归**。先加正反例，改动前编辑器 73 项中 9 项失败（`before.log`）。实现后扩到 78 项通过，最后补齐嵌套、关键字及错误分隔符等边界。本体 `:app:verifyRuntimeTakeover :app:testDebugUnitTest :app:assembleDebug` 成功，422 项 JVM 测试无失败、错误或跳过，其中编辑器 81 项，含 [LuaBranchScopeTest.kt](../../legacy/app/src/test/java/com/nekolaska/editor/LuaBranchScopeTest.kt) 17 项（`gradle.log`、`jvm-reports/`）。真实编辑器保存菜单三处分支调用均可定位到局部函数 `snack`。另跑 `TestDefinitionNavigation`、`TestEditorSession`、`TestModuleCompletion` 三套 Lua 行为均通过。

**Android 14**。只读 AVD `NeLuaJ_UI` 覆盖安装完整 Debug 并冷启动，版本码 75，版本名 `75_20261213_2229`。Debug 签名验证通过，设备 `base.apk` 与构建产物哈希一致。检查包内 5 个编辑器类，9 个解压脚本和资源与包内哈希一致。未注入测试代码，未运行样本工程。以下结果来自带中文和 emoji 首行的清单模板副本 `NavCheck`。

1. 第 4 行的局部 `Tasks` 遮蔽外层导入。第 7 行从 `Tasks.lo()` 点选 `load`，未保存即查到 6 项。主文件位置为 `3:14`、`6:15`、`7:9`、`10:25`、`14:7`，另有 `second.lua:3:3`。选中第 6 行的匹配值后返回第 7 行，光标横坐标恢复为 463（`refs.xml`、`caret-report.txt`）。
2. 「检查模块调用」只列出嵌套 `when` 的 `11:26` 处 `loda()`，未计入第 5 行局部表的 `bad()`。跳转返回后仍在第 7 行同一列。撤销一次恢复 `lo()`，光标横坐标回到 405，检查列表增加 `7:9` 一项（`issues.xml`、`undo-check.xml`）。编辑器原有的局部同名提示仍可见。
3. 从第 6 行 `case 2, Tasks.load()` 的成员内跳到模块第 15 行 `function M.load()`，返回原字符。截图中第 6 行顶端均为 785，光标横坐标 550 → 521，行号栏分隔线 101 → 72，两者相对距离不变（`loadStart.png`、`loadTarget.png`、`loadReturn.png`、`gutter.txt`）。主文件在查找前、未保存查找期间及撤销返回后的磁盘哈希一致，模块前后哈希也一致。

本轮按控件树与截图核对位置，未直接读取进程内 UTF-16 偏移。冲突处理沿用[上一轮取证](#2026-12-13-lambda-作用域与冲突回归)，本轮未另造冲突。未验证全新安装、真机、Release 或 CI。API 26 继续暂停，未变更 Builder 或默认底包。

## 2026-12-13 Lambda 作用域与冲突回归

本体 `legacy/app/build/outputs/apk/debug/app-75-2026-12-13_22_13_26.APK`，SHA-256 `8e8f1397a05373e5f44b5c5cb3186b2d09513ac56dc320ca8efbda44a7375630`。证据与同哈希副本位于 `D:/NeLuaJ-Test/p1-lambda-1213/`，上一包保存在 `previous/`。延续[完整包验收方式](#2026-12-13-编辑器完整-debug-包)，使用 D 盘临时目录和 `tools/with-test-temp.ps1`，构建与设备串行。

**语法与桌面**。仓库生成的补丁编译器对 41 个探测样本只编译，接受 27 个，拒绝 14 个（`syntax.log`）。`Boundary.java` 读取编译结果中外层与内层的常量，未调用生成的函数。`boundary.log` 显示 `lambda T -> T.one() or T.two()` 的两次读取都在函数内，换成 `=>` 后第二次读取在外层。对 `->` 和 `:`，直接跟在返回值后的逗号可继续返回列表。用括号包住 lambda 才把下一实参留给外层调用。27 个可编译样本与设备主文件复验共 28 个通过（`syntax-pass.log`），可编译范围大于编辑器支持范围。

改动前新增 14 项中有 13 项失败（`before.log`），接入作用域后编辑器 61 项通过。再加直接导出、文件末尾补全及表内赋值用例，最终本体 `:app:verifyRuntimeTakeover :app:testDebugUnitTest :app:assembleDebug` 成功。405 项 JVM 无失败、错误或跳过，含编辑器 64 项，其中 [LuaLambdaScopeTest.kt](../../legacy/app/src/test/java/com/nekolaska/editor/LuaLambdaScopeTest.kt) 17 项（`gradle.log`、`jvm-reports/`）。定向复跑 `TestDefinitionNavigation`、`TestEditorSession`、`TestModuleCompletion` 三套 Lua 行为均通过。

**Android 14**。只读 `NeLuaJ_UI` 覆盖安装并冷启动。版本码 75，版本名 `75_20261213_2213`。Debug 签名验证通过。设备 `base.apk` 哈希与构建输出一致，核对 5 个编辑器类和 9 个脚本、资源的哈希或类名。直接使用包内代码，未注入测试 DEX 或脚本，未执行 `NavCheck` 样本工程。使用界面控件树、截图、光标和行号栏像素位置核对，未从进程直接读取 UTF-16 偏移。

1. **过期候选**。先存 `beforeChange.png`、`candidate.xml`、`candidate-before.lua`、`module-snapshot.lua`。将样本模块中 `M.load` 等长改为 `M.read`，前后均 2397 字节。点旧候选后列表消失，光标未移动。手动保存后 `after-stale.lua` 与原件 SHA-256 一致。核对改写版本后恢复模块，移动光标刷新，点选 `load` 成功。
2. **引用和调用检查**。第 7 行 `lambda x: Tasks.lo()` 未保存补全后，引用列表仅有 `main.lua:3:7`、`main.lua:7:27`、`main.lua:9:25` 和 `second.lua:3:3`。排除第 5 行参数上的调用。第 9 行只计 `=>` 调用语句结束后、`or` 右侧的外层读取。调用检查只列第 10 行 `loda()`，跳过第 6 行反斜杠简写的同名参数上的 `bad()`。分别选择引用和问题后返回，光标均回到第 7 行 `load` 末尾（`refs.xml`、`issues.xml`、`caret-report.txt`）。
3. **定义和撤销**。从第 11 行的 `h({})` 跳到第 7 行局部 lambda 名称 `h`，再返回第 11 行。撤销一次回到 `Tasks.lo()`，检查列表恢复第 7、10 行两项。此阶段磁盘正文与原件一致。
4. **源文件冲突与重试**。再次补全后先保存完整可见正文与光标 `sourceBeforeCaret.png`、引用列表、磁盘原件 `source-before.lua` 和 `target-before.lua`。根据截图和原件保存预期正文 `buffer-before-from-screen.lua`。仅在模拟器副本的首行注释追加数字 `731`，核对写入哈希后点选跨文件结果，仍在主文件，光标未动，`source-conflict.lua` 保留外部改动。比对版本并恢复磁盘原件后再查，成功切到 `second.lua`。自动保存的 `retry-saved.lua` 与冲突前预期正文逐字节一致，SHA-256 `bc9fb635348e14b37e60342fe139a77b85df9dc3163ac602a062af0f90bc8c0d`。返回主文件时行号栏和光标一起左移 29 像素，仍在第 7 行同一位置。

模拟器 `emu kill` 返回 OK，进程退出码 1，已核对进程退出及临时目录回收。部分语句形式、`switch` 和 `when` 未支持。全新安装、真机和远端 CI 待验，未重跑 Standard、Builder 或 Release，API 26 仍暂停。

## 2026-12-13 编辑器完整 Debug 包

本体 `legacy/app/build/outputs/apk/debug/app-75-2026-12-13_22_01_07.APK`，SHA-256 `20f439ca2e710bf913069f1abb2d110e2b18f760a407a721878b5b48614ca041`。证据和同哈希副本位于 `D:/NeLuaJ-Test/p1-debug-1213/`，`previous/` 保留上一批 Debug APK 及输出元数据。此节为包内类和脚本的直接验收。此前几批通过旧宿主加载测试 DEX 的记录保留原验证条件。

**构建与安装**。使用 `tools/with-test-temp.ps1`，构建与设备串行。执行本体 `:app:verifyRuntimeTakeover :app:testDebugUnitTest :app:assembleDebug` 成功。接管检查报告 12 个源码类族、移除 25 个 JAR 类，未证明 ABI 兼容。单测任务为 `UP-TO-DATE`，复用上批 388 项通过的 XML，未重新执行（`gradle.log`、`jvm-reports/`）。版本码 75，版本名 `75_20261213_2201`，Android Debug 证书的 APK v2 签名验证通过，未使用分发密钥。

Android 14 只读 `NeLuaJ_UI` 覆盖安装已有本体并冷启动，设备 `base.apk` 与本地哈希一致（`install.log`）。`dexdump` 核对 `LuaDefinitions`、`LuaChunk`、`LuaReferences`、`LuaMembers` 和 `LuaScopes`。9 个编辑器脚本和资源在工作区、包内和应用解压目录的 SHA-256 一致（`assets.sha256`、`installed.sha256`）。未加载测试 DEX、替换脚本或执行样本工程。

**清单副本验收**。沿用上一批的 `NavCheck`。使用界面截图和控件树核对落点，未向应用加入光标读数脚本。以下列出可见位置，精确 UTF-16 数值见[简写作用域取样](#2026-12-13-编辑器简写作用域)。

1. 从第 7 行 `for Tasks : Tasks.lo()` 点选 `load`，保留括号。未保存时查引用只列出 `main.lua:3:7`、`main.lua:7:19`、`second.lua:3:3`（`refs.xml`）。跳过第 5 行的同名参数和第 8 行的循环变量。检查调用只列第 10 行 `loda()`（`issues.xml`）。分别点选第 3 行、第 10 行再返回，均回到第 7 行 `load` 后的原光标。
2. 第 11 行 `preview({})` 跳到第 4 行简写声明并返回。一次撤销还原 `lo()`，检查列表恢复两处（`undo-check.xml`）。主文件补全前、查引用时及撤销后磁盘哈希一致。
3. 从第 3 行 `load` 内跳到模块定义，查引用并选择 `second.lua`。连续返回两次，先回到模块声明，再回到主文件 `load` 中的 `l` 与 `o` 之间（`loadStart.png`、`loadTarget.png`、`second.png`、`moduleReturn.png`、`loadReturn.png`）。横向滚动使文字和光标同时左移一列。
4. 在旧列表仍打开时先保留 `preConflictCaret.png`、`preConflictList.png` 和三份 `*-original.lua`。仅将设备样本 `second.lua` 中的 `L.load()` 改为 `L.loda()`，改前改后均为 52 字节。点旧结果仍在主文件，外部内容未被覆盖。重查只剩一项。核对改写版本后恢复原件，再查有两项且可跳转（`beforeConflict.xml`、`staleResult.xml`、`recheck.xml`、`postRestore.xml`、`postRestoreTarget.xml`）。三个文件最终哈希与原件一致，见 `end.sha256`。没有输入冲突标记。

模拟器 `emu kill` 返回 OK，进程退出码 1，已核对进程退出和临时目录回收。本轮未测全新安装、真机、源缓冲保存冲突及候选过期。未重跑 Standard、Builder、Release 或远端 CI。API 26 继续暂停。

## 2026-12-13 编辑器简写作用域

证据位于 `D:/NeLuaJ-Test/p1-short-1213/`。本轮用 `tools/with-test-temp.ps1`，构建和设备串行。Android 14 只读 `NeLuaJ_UI`，使用旧 Debug 宿主 `app-75-2026-12-12_21_24_16.APK`，SHA-256 `3a93f75ff4b30baae5917d5538b96f16f14c9e45dae82f4611550f67ea6aa6fe`。沿用[独立加载方式](#2026-12-13-跨文件引用查找)，测试脚本加载本批编辑器类 `refs.jar`，SHA-256 `d897b1c8f718eae5ae466f61b203178c96cad6d486e03d1643c2c3568e1edf5d`。独立 D8 提示 Kotlin 元数据 2.5.0 高于支持的 2.4.0（`dex.log`）。未打新包，未运行样本工程。

**桌面**。使用仓库生成的 LuaJ++ 补丁编译器检查简写样本，只加载编译，不调用代码。两轮共 32 例，24 例通过，8 例因缺少 `end`、参数错误或循环头无效被拒绝（`syntax.log`、`extra.log`）。24 个正例与设备主文件再跑共 25 个全部通过（`syntax-pass.log`）。

最初新增 8 项 JVM 测试，改动前有 7 项失败（`before.log`）。将旧测试中完整的简写局部函数反例换为缺失 `end` 的版本，补齐嵌套 `do`、遍历冒号、普通方法、回调、同名递归参数和跨文件查找等样本。最终本体 `:app:testDebugUnitTest :app:mergeDebugAssets` 通过，388 项无失败、错误或跳过（`jvm-all.log`、`jvm-reports/`）。编辑器共 47 项，其中 [LuaShorthandScopeTest.kt](../../legacy/app/src/test/java/com/nekolaska/editor/LuaShorthandScopeTest.kt) 14 项。定向复跑 `TestDefinitionNavigation`、`TestEditorSession`、`TestModuleCompletion` 均通过。

**设备**。清单副本 `NavCheck` 的首行含中文和表情。先拉取 `main-before.lua` 和 `module-before.lua`。没有输入标记或制造文件冲突。11 行样本的行号栏变宽，初次点击落在前缀开头，按实际光标调整后取样。

1. 第 7 行 `for Tasks : Tasks.lo()` 在前缀末尾显示 `load`（`candidate.xml`）。点选后仅补齐成员名，已有括号保留，UTF-16 光标 115 → 117（`beforeCompletion.txt`、`afterCompletion.txt`）。
2. 在未保存的循环头查引用，`refs.xml` 只列出 `main.lua:3:7`、`main.lua:7:19` 和 `second.lua:3:3`，排除简写函数参数和循环变量上的第 5、8 行。点第 3 行再返回，位置 117 → 48 → 117。检查调用仅列第 10 行 `loda()`（`issues.xml`），定位返回 117 → 145 → 117。两次返回的光标和正文快照均与补全后逐字节一致。
3. 第 11 行 `preview({})` 跳到第 4 行简写声明的名称开头 61，返回调用处 154（`defTarget.txt`、`defReturn.txt`）。撤销一次恢复原始正文和光标 115，再检查列出第 7 行 `lo()` 和第 10 行 `loda()`（`undoText.txt`、`undo.xml`）。
4. 主文件操作前、查引用时和撤销后的磁盘 SHA-256 均为 `bb116d3292a1d1a0abbac6a25c2f76872d0ed761fa2644a199d0f533b0494d4c`。模块前后哈希一致。模拟器 `emu kill` 返回 OK，进程退出码 1，已核对模拟器进程退出、临时目录回收。

本轮设备只取样简写局部函数和冒号遍历，其他循环变体见桌面测试。未重测文件冲突。新包直接绑定、真机和远端 CI 待验。暂不解析 `lambda`、`switch`、`when` 等作用域。未重跑 Standard 或 Builder，API 26 仍暂停。

## 2026-12-13 编辑器块级作用域

证据位于 `D:/NeLuaJ-Test/p1-scopes-1213/`。本批使用 `tools/with-test-temp.ps1`，构建与设备串行。未打新包。Android 14 只读 `NeLuaJ_UI` 使用旧 Debug 宿主 `app-75-2026-12-12_21_24_16.APK`，复核 SHA-256 为 `3a93f75ff4b30baae5917d5538b96f16f14c9e45dae82f4611550f67ea6aa6fe`。沿用[独立加载方式](#2026-12-13-跨文件引用查找)，在测试副本中加载 `refs.jar`，SHA-256 为 `a2c56186848939769b1f41dc7a9315e2c0fb452ea767905ac4c9a2cee21649d7`。独立 D8 有 Kotlin 元数据版本警告，见 `dex.log`。未执行样本工程。

**桌面回归**。改动前新增的 8 项中有 7 项失败（`before.log`）。首次实现通过这 8 项，原有 3 项因返回表中逗号前的值被误认作写入而失败（`first.log`）。修正表字段识别并增加反例后，本体 `:app:testDebugUnitTest :app:mergeDebugAssets` 通过，374 项无失败、错误或跳过（`jvm-all.log`、`jvm-reports/`）。其中编辑器 33 项，包括 [15 项作用域测试](../../legacy/app/src/test/java/com/nekolaska/editor/LuaScopeTest.kt)。覆盖参数和局部声明、初始化器、分支、循环、闭包、不同模块、同模块写入、导出、隐式接收者、环境及嵌套限制。另复跑 `TestDefinitionNavigation`、`TestEditorSession`、`TestModuleCompletion` 三套 Lua 行为，均通过。

**设备取样**。清单副本 `NavCheck/main.lua` 首行含中文和表情。操作前拉取 `main-before.lua` 与 `module-before.lua`，取样脚本记录正文和 UTF-16 光标。未输入标记，未制造冲突。

1. 首次自动点击未取得列表或快照。按菜单实际标签复测，`ref-list.xml` 仅列 `main.lua:3:7`、`main.lua:8:7` 和 `second.lua:3:3`，跳过 `preview(Tasks)` 内的第 5 行。点第 8 行后返回，`refBefore.txt`、`refMoved.txt`、`refReturn.txt` 读数为 49 → 126 → 49。
2. `checks.xml` 仅列第 9 行的 `loda()`，未报第 6 行参数上的 `bogus()`。定位和返回为 49 → 139 → 49。两次列表的返回快照均与各自起点逐字节相同。
3. 从第 8 行跳到清单副本中 [tasks.lua 模板](../../legacy/app/src/main/assets/templates/list/files/app/tasks.lua.tpl)生成的模块，`load` 落点 467，返回主文件位置 127（`definitionTarget.txt`、`definitionReturn.txt`）。两个文件操作前后 SHA-256 各自一致。模拟器 `emu kill` 返回 OK，进程退出码 1，已核对模拟器进程退出及临时目录回收。

本轮未在设备重测候选点选与文件冲突。新包直接绑定、真机和远端 CI 待验。尚未覆盖所有 LuaJ++ 简写、动态导出和运行时别名。未重跑 Standard 或 Builder，API 26 继续暂停。

## 2026-12-13 模块成员补全与调用检查

证据目录 `D:/NeLuaJ-Test/p1-members-1213/`。Android 14 只读 `NeLuaJ_UI`，清单副本 `NavCheck`，未执行工程代码。未打新包，宿主仍为 `app-75-2026-12-12_21_24_16.APK`，SHA-256 `3a93f75ff4b30baae5917d5538b96f16f14c9e45dae82f4611550f67ea6aa6fe`。沿用[上批加载方法](#2026-12-13-跨文件引用查找)，测试副本通过 `Init-test.lua`、`Actions-test.lua` 加载独立 `refs.jar`（SHA-256 `9a75779a308e03c4d085db6f9b81010a053ca6c462f94d9815c9dbd909671dce`）并取样。单独 D8 仍提示 Kotlin 元数据版本偏新。设备验证早于检查数量、相对路径显示、空结果与部分结果文案调整及成员名长度上限。完整新包直接绑定、真机和远端 CI 待验。未重跑 Standard 或 Builder，API 26 继续暂停。

**桌面**。本体 `:app:testDebugUnitTest :app:mergeDebugAssets` 通过（`jvm-rerun.log`、`jvm-final.log`，完整 XML 存于 `jvm-reports/`），359 项无失败、错误或跳过，含定义与引用 12 项、[成员补全与检查](../../legacy/app/src/test/java/com/nekolaska/editor/LuaMembersTest.kt) 6 项。覆盖平铺返回表、公开名、冒号调用、前缀范围、歧义与动态绑定、版本变化、路径和上限。首轮 Lua 全量只有 `TestEditorLeave` 失败，退出测试替身缺少 `clearDefinitionHistory`。补齐替身并校验四个代码菜单和退出清理顺序后，自动发现的 64 套行为测试均通过（`lua-final.log`）。LuaJ++ 语法检查通过 12 个文件（`lua-check-final.log`）。以上含桌面替身，不代表服务联调或设备覆盖。

**设备取样**。首行含中文和表情，光标、正文从测试副本直接读取。构建与设备串行，使用 `tools/with-test-temp.ps1` 和 D 盘临时目录。模拟器 `emu kill` 返回 OK，前台程序退出码 1，已核对进程退出和临时目录回收。

1. `Tasks.lo()` 光标位于前缀末尾时只显示 `load`。先保存 `before-change.txt`、`main-before.lua` 和 `module-before.lua`，再将模块 `M.load` 等长改为 `M.read`。点旧候选未进入替换回调，列表消失，手动保存后 `after-stale.lua` 与原件一致。
2. 恢复模块后移动光标刷新，点选 `load` 保留两侧内容和已有括号，UTF-16 偏移 50 → 52。未自动写盘，撤销一次后保存，`undo.lua` 与原件 SHA-256 均为 `e86c37232c9a3a6b8e8ef16f24217bf6a47f5fbb8dd8c23f7c1084fd1ab5ae47`。删掉前缀留下 `Tasks.()`，`dot.xml` 同时显示 `load`、`save` 和原语法提示。点选后 `filledDot.txt` 与 `completed.txt` 完全相同。
3. 未保存的第三行调用已补齐。菜单「代码 → 检查模块调用」仅列出第四行 `Tasks.loda()`（`issues.xml`），定位和返回 52 → 61 → 52，`issueBefore.txt` 与 `issueReturn.txt` 一致。磁盘仍为原件。再从 `load` 跳到模块 467，从导出端查到两个引用，加入 524,290 字节的独立样本后 `partial.xml` 提示不完整且仍可选择。选第二项并连续返回，记录 38 → 467 → 52。

**Windows 目录夹具**。首轮全量 JVM 359 项中 `ScopedFileMutationBackendTest.checksProjectIdentityAtTheFirstFileMove` 预期 `SCOPE_REVOKED`，实际回滚并返回 `IO_ERROR`（`fail.xml`）。D 盘独立试验 `DirectoryTimes.java` 在 Windows JDK 17 得到空 `fileKey`，64 对目录中 17 对在替换前后创建时间相同。旧失败未记录时间，不能确认当次两目录的时间。三个目录替换测试共用[桌面夹具](../../legacy/app/src/test/java/com/nekolaska/io/ProjectDirectoryFixture.kt)，Windows 空键时显式设置不同创建时间，保留撤权和内容断言。将测试夹具的系统属性读取改为显式处理空值后，定向复跑两组共 25 项通过（`fixture-check.log`）。未改运行时，测试不证明相同创建时间可区分，也不证明 Android 文件系统行为。

## 2026-12-13 跨文件引用查找

证据在 `D:/NeLuaJ-Test/p1-refs-1213/`。本次未生成或签名新 APK。Android 14 只读 `NeLuaJ_UI` 使用原 `app-75-2026-12-12_21_24_16.APK`（SHA-256 `3a93f75ff4b30baae5917d5538b96f16f14c9e45dae82f4611550f67ea6aa6fe`）。**该包本身不含引用查找。** 在一次性模拟器的 Debug 私有目录换入菜单、导航与字符串，通过 `Actions-loader.lua` 的测试加载器加载 `refs.jar`（SHA-256 `29966b25afe006e4a942f03d963669fa94a2321e9a06958cd65aa8aae20b7e29`）。仅测试副本将新编译的 `LuaDefinitions`、`LuaChunk` 改名以免与包内旧类冲突，并在弹列表和移动光标时保存快照。直接用旧包的 `bindClass` 找不到新增类，改用测试 DEX 的 `loadClass`。独立 D8 提示 Kotlin 元数据版本偏新。完整新 APK 的装配和直接绑定仍待验。

**桌面**。先写正反例，后实现。[LuaDefinitionsTest](../../legacy/app/src/test/java/com/nekolaska/editor/LuaDefinitionsTest.kt) 12 项通过，无失败、错误或跳过，`:app:mergeDebugAssets` 成功（`jvm-pass.log`）。含原始清单模板第 66 行、不同目录同名模块、别名导出、未保存调用和导出、遮蔽、动态写入、版本变化、结果上限和越界拒绝。双重导入用例曾漏掉紧跟导入的 `X[k]`，修正后通过。符号链接分支依赖宿主允许创建链接。`TestDefinitionNavigation`、`TestEditorSession` 通过，LuaJ++ 检查菜单、动作、导航和五份字符串共 8 个文件通过。未跑全套、远程 CI 或 Standard，未改编译边界。

**设备**。清单模板副本 `NavCheck` 用短 `main.lua` 和 `second.lua`，另加参数遮蔽和动态键写入文件。未执行工程。首次数字落在行首，撤销后重新定位，最终以快照核对输入。

1. 在中文和表情注释中输入数字 `7`。在 `Tasks.load()` 内选择「代码 → 查找引用」，`results.xml` 只有 `main.lua:3:7` 和 `second.lua:3:3` 两项。弹窗时 `disk-list.lua` 与 `disk-before.lua` 一致，先拉取 `conflict-before.txt` 核对 UTF-16 光标 50 和正文仅增加数字，再外部改写源文件。
2. 点选第二项后仍为 `main.lua`，`conflict-after.lua` 与 `external.lua` 哈希相同。恢复磁盘原件重查，`retried.lua` 与冲突前缓冲正文逐字一致。落在 `second.lua` 的 `load` 开头 38，返回 50，`returned.txt` 和 `conflict-before.txt` 的 SHA-256 均为 `2796e4b25d7900c7d20f2bba02da32d92dfc291b7cff6d5afe8e4091f49eba6e`。
3. 再次取样后将目标换成同字节数的不同内容，点选仍留在源文件，`second-actual.lua` 与改写版一致。导出端发起和不完整列表仅桌面覆盖。API 26 继续暂停。

构建和设备串行使用 `tools/with-test-temp.ps1`。两次 Gradle 退出时 JNA DLL 仍占用，进程退出后已逐项清理当次残留。最终定向任务用 `--no-daemon -Pkotlin.compiler.execution.strategy=in-process` 并在前台等待 5 秒再清理。AVD 的临时目录位于 D 盘，`emu kill` 返回 OK，前台进程结束码为 1，已核对模拟器退出且本次临时目录消失。

## 2026-12-12 编辑器与临时目录

**交接时的本地包**（均未正式发布）。本体和 Standard 在本体 `legacy/app/build/outputs/apk/debug/`、`legacy/app/build/outputs/apk/standard/`，Builder 在相邻仓库 `legacy/app/build/outputs/apk/debug/`。路径会被下一次构建替换，按哈希区分证据。

| 文件 | SHA-256 | 覆盖范围 |
|---|---|---|
| `app-75-2026-12-12_20_47_30.APK` | `2d6d396b48ad6832c489e98cbd128bac9e8137362287117939fa4c2517018021` | 本体 Debug，包含第一批定义跳转 |
| `NeLuaJ-Standard-75-2026-12-12_20_47_30.APK` | `e54cc9b23099be884b3900b4ad93d38e34e86997667dacb8151eba4b7bf35495` | 同批隔离检查通过，无 IDE 编辑器包 |
| `Builder-2026-12-12_19_22_06-1.3.3.APK` | `e38433bd0325a9e9609de3f30ed94e4f161fded9bb917dbb652897e787c63d79` | [R1 扩展验收](./RUNTIME_INVENTORY.md#r1-扩展验收)使用，早于 APKEditor 句柄修复；需要验证最新 Builder 时重新构建 |

**桌面证据**：`D:/NeLuaJ-Test/nav-3861e6f2/`。两仓 JVM 报告分别为 345 / 103 项，均无失败、错误或跳过；Builder 用 19:54 Standard 做真实重建。本体整轮外层命令提前退出，`ide-2.log` 不含成功结尾，随后 `nav-final.log` 定向复跑 `LuaDefinitionsTest` 4 项通过。定向任务会替换测试报告。`TestDefinitionNavigation` 行为与三个改动入口的 LuaJ++ 语法检查通过；当时文档清单发现 63 套，未整跑这 63 套。`check_standard.py` 核对的是 20:47 两底包，未用其重跑整组模板。远程 CI 待验。

**菜单到编辑器**：`D:/NeLuaJ-Test/p1-nav-1212/`，Android 14 只读 AVD，20:47 Debug。清单模板副本 `NavCheck` 的 `main.lua` 开头另加含中文、表情、`require` 和 `Tasks.load()` 的短片段，未运行工程。首次跳转前编辑器输入的 `X` 随切换保存。分别在源、目标和返回位置插入 `QZX`、保存取样、撤销并比对原文，记录 UTF-16 偏移：`load` 49 → [清单模块](../../legacy/app/src/main/assets/templates/list/files/app/tasks.lua.tpl)的 467（`function M.load` 的 `load`）→ 49，`Tasks` 44 → 0 → 44，路径 28 → 0 → 28。改名后 `afterRename.xml` 的前台文件仍是 `main.lua`。取样位置由测试副本决定，不是模板原始行号。详情见[定义跳转与返回](./HOME.md#定义跳转与返回)。

**21:24 Debug**：`app-75-2026-12-12_21_24_16.APK`，SHA-256 `3a93f75ff4b30baae5917d5538b96f16f14c9e45dae82f4611550f67ea6aa6fe`。同一证据目录，Android 14 只读 AVD。第一次点击未跳转，未确认光标；重新打开后先在 `load` 前插入标记并撤销校准。`M.load = read` 和 `return { load = read }` 均定位到 `local function read`，实际偏移 36、23，插入标记后的全文与预期一致。外部改写源文件后跳转被拦截，前台仍为 `main.lua`，磁盘哈希与外部版本一致。恢复原版本后再次保存，`conflictRetry.lua` 的注释多出 `until`，其余正文与 `second.lua` 一致。脚本预期字面 `U`，该断言未通过；文件证明修改保留，未单独取样冲突前的输入。此批只重建本体 Debug。

**定向验证**：`LuaDefinitionsTest` 7 项通过，覆盖直接导出、局部函数改名导出、平铺返回表、动态键、条件写入、重复定义和遮蔽；`TestEditorSession` 经实际 `EditorUtil.load` 和模拟磁盘覆盖保存冲突、目标版本变化、删除和重试；`TestDefinitionNavigation` 覆盖新请求抢先、页面销毁、失效历史和切标签。两套 Lua 行为测试均通过。

**2026-12-13 初次交接边界。** 当时定义跳转与两种静态导出已完成，后续[引用查找验收](#2026-12-13-跨文件引用查找)复用解析、版本和历史入口。设备复测须先保存冲突前快照；输入标记不能触发编辑器补全，`until` 是上次自动化输入与预期不符的实例，不代表保存逻辑失败。

**临时目录**：本轮将已确认的 21 个 Builder 测试工作区和 47 个 `NeLuaJ_UI` 临时磁盘校验后移到 `D:/NeLuaJ-Test/temp-recovery-20261212/`，合计约 6.2 GiB。仅归档本项目已停用文件；LuaJ++ 历史分析资料保留。两仓 JVM 改用专用子目录与完成清理任务。[前台测试脚本](../../tools/with-test-temp.ps1) 已验证成功及非零退出码 7 均清空本次目录；强制终止仍可能留下空目录，本次已清掉。自动化模拟器需通过前台脚本启动并等待退出，尚未验证模拟器临时磁盘重定向。API 26 按用户要求暂停。

## 2026-12-12 本地回归

Android 14 的只读 `NeLuaJ_UI`，证据目录 `D:/NeLuaJ-Test/neluaj-ui-avd-20261207/review-dec12-candidate`。最终联验使用以下本地 Debug 包，正式分发包仍见[发版记录](./AGENT_REFACTORING_MASTER.md#本地-apk)。

- 本体 `app-75-2026-12-12_14_53_13.APK`，SHA-256 `9628c210b5436000d60b1617bd4f4453b26a790868346d301bb41d9b8b6430c4`。
- Builder `Builder-2026-12-12_14_53_20-1.3.3.APK`，SHA-256 `092609ef6aae1b8f614eb9b192c1f1ba6c19b6b0620b8588dcb459b8d7022b34`。
- 62 套 Lua、339 项本体 JVM 和 102 项 Builder JVM 测试通过，JVM 零跳过。覆盖 5,000 轮会话的最新目标和工具结果、104 个模板与主题组合、真实底包重建及同长度缓存损坏恢复。文档清单通过。

- 清单勾选、设置大号文字在重启进程后恢复；导航详情收到默认文本并能返回，WebView 点击后计数为 1。早期测试工程模拟首次读取失败，320dp、深色、1.5 倍字体下清单与设置都能重试。
- `demo2/res/layout/audit.lua` 缺少可选的 `res/string/default.lua` 时，兼容入口原先抛出 `FileNotFoundException`。修复后两个入口分别确认执行，均显示两行文字，控件宽度与行高一致。深色短窗另核对选择模式和属性区。该样例不代表所有项目布局等价。
- 最终包在 320dp、深色、1.5 倍字体下复验布局助手，文件名和属性页签完整显示。首页、编辑器和 Builder 的深色确认、普通导出截图来自较早的本体 `14_29_41` 与 Builder `14_22_00`，不是最终包的导出验收。
- 从编辑器授权 `demo2`，在隔离模拟器内以只读、免令牌模式开启入站 MCP。本机 HTTP 客户端经 ADB 转发完成握手，列出 12 个工具，读取模拟器工程中的 `demo2/res/layout/audit.lua`，传入非法行号收到工具错误后仍可检查语法。转发已移除。本次不覆盖令牌、写入、外部模型或出站服务。
- 完整本体底包从确认到类选择器：最终包冷启动 142.6 秒（解码 131.5 秒、缓存写入 4.1 秒），热启动 10.5 秒（缓存恢复 4.9 秒）；两次按返回都停在等待。测量含自动化开销，未计后续重建和导出。早期 `14_29_41` 底包下，Builder `4b6e77e` Debug 为 152.6／9.3 秒，候选 `14_22_00` 为 163.4／11.1 秒。最终包换过底包，单次记录只用于定位耗时，不能据此认定性能提升或回退。

## 2026-12-12 视觉对照

以 12 月 9 日正式签名 75／1.3.3 为旧版、上节最终 Debug 包为当前版，在同一 Android 14 只读 AVD 上按版本分别生成示例。17 组静态画面覆盖明暗首页与编辑器、Agent 空会话、布局助手及控件树、Builder 选项和确认、清单、设置、双页导航和 WebView。截图目录 `D:/NeLuaJ-Test/neluaj-ui-avd-20261207/compare75-dbe8b61`，`overview.png` 每组左旧右新，WebView 以正文加载完成后的 `web-ready` 为准。

未发现整体样式退化。编辑器标签按屏幕顺序恢复；布局助手在大字体下改用单行文件名和不带勾的属性页签，解决裁切和断字，但弱化了页面标题和选中标记。Builder 底包版本和证书文本有差异。此轮未逐帧对照动效，也未覆盖真机和有消息的 Agent 面板。

## 2026-12-07 工作台与 Builder 模拟器联验

在本机 Android SDK 上启动单独建立的 `NeLuaJ_UI` 临时 AVD（Android 14 / API 34，AOSP x86_64，1080×2340、420dpi，三键导航、1.2× 字体）。模拟器已经关闭；既有 AVD 和实体设备未安装这些包。本机复测目录是 `D:/NeLuaJ-Test/neluaj-ui-avd-20261207`，保留 AVD、测试工程、截图及脚本。已验证从 D 盘镜像冷启动，旧临时路径通过目录联接继续指向同一份证据。后续大型测试镜像和数据盘放在 D 盘。

- **实际走通的整链**：本体 `app-73-2026-12-07_20_58_26.APK` 创建并打开 `empty` 工程 `demo1`，核对生成的一行 `main.lua`，从 IDE 打开 Builder `Builder-2026-12-07_21_00_25-1.3.1.APK`。授权拒绝有反馈，授权后恢复待打开工程；无效签名组合会显示提示并禁用继续。确认冻结输入后，类选择按返回停在等待，回到选择器明确「保留全部类并继续」才导出；测试 APK 的 V2/V3 通过外部验签，从构建历史交给系统安装器并安装成功。使用的是测试密钥，此结果不覆盖正式证书升级安装。
- **本体补验**：安装 `app-73-2026-12-07_21_33_17.APK` 后，在键盘打开时完成查找并核对工具行切换。布局助手拦截了有未应用字段时的模式切换；应用并保存后，从模拟器测试工程的 `demo1/res/layout/main.lua` 读回了新值。另检查了 Agent 面板、API 类查找和详情、资源页。文案收尾包 `app-73-2026-12-07_21_54_07.APK` 通过定向回归和构建，未用它重跑整条链。
- **可回查截图**：`after-editor-find.png`、`after-layout-helper.png`、`after-builder-review.png`、`after-builder-receipt.png`、`after-apk-install.png`。切屏、宽窗、手势导航、1.3×／2× 字体、TalkBack、非默认动态色、真实模型/MCP、分享目标和同证书覆盖安装仍按下方清单复验。

接续用的源码状态、两端最新 Debug 文件名及哈希见[本轮交接](./AGENT_REFACTORING_MASTER.md#工作台与-builder-交接)和[本地 APK](./AGENT_REFACTORING_MASTER.md#本地-apk)。

## 2026-12-08 工程树模拟器验证

- Android 14 `NeLuaJ_UI`、三键导航、1.2× 字体。用本体 `app-73-2026-12-08_17_46_29.APK` 展开生成的文件导入工程的 `app/`、`res/` 和 `res/layout/`。打开文件后抽屉收起，定位可展开已折叠的祖先目录。新建到 `res/`、复制 README 到 `app/`，确认对话框显示目标并核对副本内容。目录切回树、重进工程、常驻栏和抽屉间旋转均保留展开状态。截图 `file-tree-compact.png`、`file-tree-pinned.png` 位于原 AVD 临时目录。
- `app-73-2026-12-08_18_01_51.APK` 补验了重开分支显示新文件、重命名后编辑器绑定新路径。
- 工程树初版收尾包 `legacy/app/build/outputs/apk/debug/app-73-2026-12-08_18_16_37.APK`，SHA-256 `276552f5fd53cc071822f5107507a2278c9f2a0d37831a47bc1d3ea09ec93a16`。补验旧目录移除后切回目录视图回工程根、抽屉打开时旋转进出固定侧栏、横屏滚动至菜单底部并打开新建对话框，以及带来源校验的跨目录粘贴。
- UI 收尾包 `legacy/app/build/outputs/apk/debug/app-73-2026-12-08_19_10_48.APK`，SHA-256 `d85aa256fe6aa9c1f801a93cc9a6e3e8daa803748f1a0beba4ccbaf5db94c5e6`。同一 Android 14 AVD 验证了顶部更多菜单标出当前视图、目录底部导航、多选入口、320dp／2× 字号下保留当前目录，以及 240dp 窗口从菜单新建。深色横屏实测文件夹菜单顺序、图文对齐和新建目标目录；竖屏核对了独立的删除项和明确的「创建」确认。截图 `file-pane-polish-tree.png`、`file-pane-polish-large-font.png`、`file-pane-polish-landscape-menu.png` 位于原 AVD 临时目录。实体设备未安装该包。
- 最新 Debug `legacy/app/build/outputs/apk/debug/app-73-2026-12-08_19_23_50.APK`，SHA-256 `16fed192df0ba050cde004df5db103cfbc7cfe4bb44d79f23f287bd78c219644`。用同一 AVD 复验树形和目录两项相邻、选中项标记正确，并排在多选等操作之前。

## 2026-12-08 正式签名包覆盖安装

在独立 Android 14 AVD 上安装 12-06 的正式签名包，再分别覆盖更新本体 `73 → 74`、Builder `1.3.1 → 1.3.2`。两端均保留首次安装时间和文件访问授权，启动入口正常，共享测试工程 `demo2/init.lua` 仍在。包名、版本、SHA-256 与证书见[本地 APK](./AGENT_REFACTORING_MASTER.md#本地-apk)。整条创建、打包和安装流程的证据仍对应前面的 Debug 联验；实体设备上的覆盖升级和分享目标继续待验。

## 2026-12-08 MD3 Expressive 视觉回归复验

以本体 73（`129b57e`）和 Builder 1.3.1（`32552b4`）的旧界面为对照，在独立 Android 14 AVD 核对两端 Debug：

- 本体 `legacy/app/build/outputs/apk/debug/app-74-2026-12-08_20_44_53.APK`，SHA-256 `964d4cbba59056bbf38da2460cdb513fef2454e55b90e5a8854ec06a41fd5073`。首页项目重新使用圆角卡片，Material 竖三点能打开项目菜单。此前同轮 `app-74-2026-12-08_20_35_08.APK` 已检查帮助卡片、顶栏运行和撤销／重做、默认快捷栏、多标签显示，以及缩略图透明叠加的浅色和深色效果；最终包仅补换首页图标。9 套相关 Lua 回归和文档清单检查通过。
- Builder `../NeLuaJ+Builder/app/build/outputs/apk/debug/Builder-2026-12-08_20_45_59-1.3.2.APK`，SHA-256 `08e8e7fe149edf9f0cb533c1af3b291f2ae97b66db7f35ea702e378d607b1069`。普通手机宽度看到了清缓存和设置底包的顶栏图标。实走项目设置、打包选项、预检、构建导出，在深色 320dp／1.3× 字号下复查成品回执和安装按钮，并从历史打开本次导出的 APK 回执。

截图 `md3e-app-home-light.png`、`md3e-app-help-light.png`、`md3e-editor-light.png`、`md3e-builder-detail-light.png`、`md3e-builder-options-light.png` 和 `md3e-builder-receipt-dark-narrow.png` 留在原 AVD 临时目录。这批视觉证据来自 Debug 候选，相关修复已纳入[正式签名修正版](./AGENT_REFACTORING_MASTER.md#本地-apk)。

## 2026-12-08 工作台功能回归复查

- 本体 Debug `legacy/app/build/outputs/apk/debug/app-74-2026-12-08_22_02_26.APK`，SHA-256 `8f35f181632f65c14a4df3d9ca066e0259b90f2be0786a3abf616ad69b3912e4`。62 套 Lua、336 项 JVM 通过。新增回归覆盖目录改名前保存、改名后重绑及保留撤销，切标签取消旧定位，按 UTF-8 保存上限拒绝替换，以及 Agent 更换聊天弹层和撤销最后一轮后的存储重试。
- Builder Debug `../NeLuaJ+Builder/app/build/outputs/apk/debug/Builder-2026-12-08_22_02_55-1.3.2.APK`，SHA-256 `8346ee08b03faf09d04bde080f9257f584d12c0cf4cba5ced718bdb58fe884ae`。100 项 JVM 通过、无跳过，`BuildPipelineTest` 使用上列本体 Debug 实际重建。打包预检使用冻结副本的 SDK 做签名校验，确认页再次显示图标和启动页的来源。
- Android 14 AVD 上实际保存了项目版本名并读回 `init.lua`，在圆角摘要页展开文件清单后创建空白工程并进入 `main.lua`。API 浏览器显示 `JSONObject` 的方法，在切换到构造方法后保留搜索词，并能打开完整签名。资源页可切换到颜色类型；Agent 在 320dp／1.3× 深色窗口显示完整的测试文件名，能预览和关闭本轮上下文。模拟器截图以 `workbench-fix-` 开头，留在原临时目录。
- 本体后续 Debug `legacy/app/build/outputs/apk/debug/app-74-2026-12-08_22_23_32.APK`，SHA-256 `bc7334b99b26af54e45fdb9c38e9c394e7675474d830e919150eeb5d53969cba`，补齐同工程目录切换保留 Agent 回合的保护，定向 `TestProjectContext` 及 Debug 构建通过。Android 14 AVD 在目录视图用手势打开抽屉，确认文件尚未保存后再改父目录名；新路径读回完整输入，活动标签仍在。另用 `TestTabletMode` 检查换行缩略图的留位、宽度更新和关闭后的恢复。
- 同一 AVD 用本体 `22_23_32` 作为底包，在 Builder `22_02_55` 实际预检、构建并导出 APK（保留原 DEX）。用独立小底包验证拆 DEX 后进入类选择器、返回键只收起弹窗并回到等待、再打开并明确保留全部类后导出；完整本体冷拆 DEX 的复验尚未走到选择器。

源码继续使用 74／1.3.2。上述结果为 Debug 复验，重打的正式签名包见[本地 APK](./AGENT_REFACTORING_MASTER.md#本地-apk)。真实模型、外部 MCP 客户端与实体设备沿用当前待办。

## 2026-12-09 文件栏与打包动效回归

对照在同一 Android 14 `NeLuaJ_UI` 完成，录屏、分帧及脚本置于本机 `D:/NeLuaJ-Test/neluaj-ui-avd-20261207/motion-20261209/`。本体旧签名 73 的目录和文件 Tab 对照见 `old-app-directories.mp4`；74 签名修正版对照见 `released-app-directories.mp4`、`released-app-tree.mp4`，Builder 1.3.2 修正版见 `released-builder-flow.mp4`。`released-builder-review-scrolled.png` 记录了固定项目卡和滚动内容裁切边相贴的问题。Builder 1.3.1 旧签名包能到打包选项，本夹具的独立底包在旧预检报 `splitNames must not be null`；未把这段旧录屏当作成功导出对照。

- 文件 Tab 普通字号约 38dp，字号较大时按文本行高增加空间；工作区恢复后将活动标签带回横向可见范围。目录切换只在读到新目录时做正反向过渡，短暂等待期间保留旧行画面并停用其点击。工程树按分支更新行，保留当前滚动位置。首次慢读才在相应位置显示骨架，目录刷新保留原有行，失败另有反馈和重试。首页项目首读沿用慢读逻辑；创建工程仍是模板、配置、确认三步，只有换步时过渡。
- Builder 的工程卡和状态卡在同一个滚动区。确认页先显示工程、底包、签名和输出，完整证书、Lua 模式、图标／启动页来源及日志按需查看。底部按阶段放主次动作，宽度不够可换行；实际构建仍按真实阶段给反馈。
- 候选 Debug：本体 `legacy/app/build/outputs/apk/debug/app-74-2026-12-09_15_45_29.APK`，SHA-256 `0c12afedb83bdad92f72dca9857e1e14d8b5d854507bbca1f7b8a28ef1c3cae2`；Builder `../NeLuaJ+Builder/app/build/outputs/apk/debug/Builder-2026-12-09_15_45_35-1.3.2.APK`，SHA-256 `1c14292f760ac6b390d8bf4a9079fe8159b5c5251f8723fb4da62190d965dde3`。两端 Debug 构建通过，62 套 Lua、336 项本体 JVM、100 项 Builder JVM 全通过；Builder JVM 使用上述本体 Debug 实际重建。已逐字节核对本体候选包内 16 个修改或新增的 Lua 资产。
- 本体候选录到进退目录、工程树展开／折叠和连点、标签切换和长按。2,400 文件的分支首次展开只在该分支内出现骨架，折叠后重开先恢复已有行；见 `candidate-app-slow-tree.mp4`。系统关闭动画时，对照帧直接呈现切换后的状态；在 320dp／1.8× 深色窗口重新进入活动文件，`candidate-reduced-app-large-text.png` 可见完整标签和指示线。
- Builder 候选在 320dp／1.3× 深色窗口打开权限面板；关闭系统动画时复验确认页上下滚动、展开详情、返回选项均正常。对比 `released-builder-review-scrolled.png` 和 `candidate-reduced-builder-review-scrolled.png`，工程卡随滚动移出，底部两个操作仍可见。分帧在同目录 `*-frames.png`。
- 正常动画用同一最终候选走通 Builder 预检、展开详情、打包、导出和历史回执。320dp／1.3× 深色下「安装」「关闭」完整显示；历史分享已拉起 Android 系统选择器，该 AVD 没有可接收 APK 的应用。小底包打开类选择器，按返回继续等待，重新打开并保留全部类后完成导出。录屏 `candidate-builder-flow.mp4`，类选择截图 `workbench-fix-class-picker.png`（复测目录根）。本轮未覆盖实体设备读屏或真实分享目标；完整本体冷拆 DEX 仍单列。
- 本次验收纳入本体 `75` 与 Builder `1.3.3`（14）；[正式签名包和 SHA-256](./AGENT_REFACTORING_MASTER.md#本地-apk)单独记录。Android 14 AVD 由上一批签名修正版分别覆盖安装 `74 → 75`、`1.3.2 → 1.3.3`；保留首次安装时间和文件访问授权，两端都能打开主界面。上面列出的交互录屏对应 Debug 候选。

## 当前实现边界

- 首页壳使用有稳定页面标识的可重建 Fragment，按实际窗口宽度选择底栏/导航轨；滚动恢复等待页面数据就绪。桌面策略/接线测试不替代 FragmentManager 的设备恢复测试。
- 编辑器离开失败提供重试、取消和二次确认放弃；没有自动草稿或通用另存副本能力。未保存正文仍在内存，进程被回收不能保证恢复。
- “打开工程目录”直接使用有效目录，不声称支持压缩包导入或复制导入；不覆盖原工程。
- 工程改名保留迁移日志、原状态副本与 Agent 路径别名，不声称跨文件事务。发生部分失败时应在首页显式重试，不手工删除源数据，也不在后台列表扫描中自动恢复改名。仍被编辑器引用的工程应先关闭再改名，不能仅更新标签显示就认为旧路径闭包已重绑；当前跨 Activity 检查采用保守阻止策略，不保证覆盖所有并发多窗口实例或跨进程编辑者。
- Agent 根目录别名保留原文件；文件变更撤销历史中的绝对路径/旧 scope 不自动改写，不能承诺改名后继续复用旧 undo 历史。

## 数据安全与失败注入

- 旧会话迁移分别模拟记录写入失败、索引写入失败：旧源不得清除，重试/重启后记录不得缺失；完全成功后才可清源。
- 工程改名分别模拟目录操作失败和关联状态写入失败：错误必须可见，旧数据不得静默删除；确认工作区标签、光标、会话与最近打开入口仍能关联正确工程。
- 编辑器保存分别返回 true、same、false、nil 和抛异常：只有成功或用户明确确认放弃后才能离开。菜单退出、返回键及提示动作不得绕过同一保护。
- 待办跳转执行失败或被新请求替换：不得错误确认消费另一请求；失败可重试或明确取消。

## 首次使用与入口闭环

- 首页新建工程：分别勾选/取消“创建后打开”。勾选时进入新工程 main.lua；取消时留在首页且列表出现工程。
- 编辑器内新建工程：同样覆盖两种选择，不破坏现有工作区恢复。
- 无文件权限、取消申请、拒绝后重试、手动在设置授权后返回：不得用“没有工程”替代授权或读取错误，页内应有可执行恢复入口。
- 工程根不存在、根路径实际为文件、读取异常、真正空目录及搜索无结果：分别核对状态文案和操作。
- 零会话、有工程但未配置模型、零工程、有历史会话但工程已删除：新建/打开入口应有明确结果，不能指向不存在的按钮或静默失败。
- 打开已有目录或导入工程时：测试取消、无效结构、重名目标；不得静默覆盖现有工程。不支持的导入格式必须明确说明。

## 项目配置与 Builder

- 从首页项目行尾菜单（也可长按）和编辑器各打开一次「项目设置」。用含旧别名、行尾注释和自定义字段的 `return { ... }` 工程改版本名，回源码确认只改该字段，当前标签与光标仍在。再从源码改值并打开设置，确认读取已保存的版本。
- 两个应用同时打开同一份 `init.lua`，由 IDE 编辑器或设置页和 Builder 保存不同字段。验证后保存的一方得到忙或版本变化提示，输入仍保留；重试前读取最新版本。Builder 的配置对话框旋转前后应保留尚未确认的输入。
- 用计算的版本名打开项目设置，点击源码入口检查落在对应行。运行旧工程确认窗口名、主题和调试行为，Builder 确认页应显示本次保存的版本；混用权限长短名后，检查 APK 清单只有一个同名声明。
- 同一测试工程用同一证书连续导出两次。从 Builder 工程详情打开「构建历史」，确认两条版本和指纹，打开旧条目安装或分享，再用新版覆盖安装。进入未知来源授权时旋转一下，返回后应交给安装器；换掉一份测试产物后，只能得到核验失败提示。

## 本批候选包联验

用[同一对候选包](./AGENT_REFACTORING_MASTER.md#本地-apk)一次走完以下路径。记录两包的实际文件名、版本号和签名；覆盖安装以各自与已安装包的证书一致为前提。

1. **创建与打开**：在系统繁中台湾／香港分别进入「创建工程」，核对第一项是空白工程，空白页面与 Form 仍可创建。手填包名后换模板，确认包名和所选主题保留。让主题不兼容一次，确认状态在主题旁、无法继续；修正后确认页显示应用名、包名、模板、目录、主题和权限，展开可查看文件清单。验证一次键盘打开时的继续和返回。
2. **点选与保存**：打开新工程的布局，点一次「运行工程预览」后默认可点选和改属性。改值、撤销，再改一处并保存。让源文件随后从另一处变化，检查保存冲突保留草稿且不覆盖。用一个只读布局和一个带分页的旧工程确认预览、草稿模式、滚动、手势与兼容入口。顺带记录首次预览和连续改值时的响应。

   窄屏拖动分隔柄，并在分屏、键盘弹出及收起后确认空间和原比例恢复；宽屏确认左右布局。选 Form 的提交按钮，从文字属性跳到当前语言的 `greet_action`，核对新标签和原布局草稿。
3. **配套安装**：改测试工程的 `init.lua` 版本，从本体打开 Builder。在 Builder 读取工程时切到后台再返回，核对打开的是最新请求的工程、版本和配置。两次使用同一证书导出，再从构建历史安装并覆盖更新。用与已安装版同证书的本体和 Builder 做覆盖安装，核对现有工程、设置、日语帮助返回与当前工程的 MCP 连接。
4. **IDE 布局表**：在 Agent 输入六行文字，确认按回车换行、输入区最多显示四行且可滚动；打开一张长 Markdown 表格，检查列顺序、对齐、链接和「显示更多」。切换帮助分类、资源来源与类型，检查选中反馈及色块/图片预览；API 查询输入一个字母后换分类，应保留关键词并显示新结果。打开导入分析，检查多选、反选和复制，并区分空结果与分析失败。用系统大字体复核功能栏、符号栏和补全指示字。

## 73 本体修正版实机检查

用[本体 73 修正版](./AGENT_REFACTORING_MASTER.md#本地-apk)覆盖同证书的上一版。安装后检查：

- **字号与类名提示**：用曾保存 `5sp` 的设置升级，两条栏应按 `14sp` 显示，设置读数与编辑器一致。分别选定新字号，返回编辑器并重开应用，确认保留。开启双行符号栏、放大系统字体，再选中 Java 类名：提示应出现在编辑器上方，取消选中后清除。
- **动态配色**：用非紫色动态主题打开布局助手，确认右上角「兼容编辑」菜单跟随页面，再核对深浅模式。
- **日志与复制**：从编辑器菜单和快捷栏打开日志，检查空日志及清除提示位于符号栏上方，清除后再次打开仍为 0 条。在 API、资源和媒体页分别从列表和弹窗复制，核对原文；导入分析未选中时不得覆盖剪贴板。「关于」页无法打开 QQ 时，提示应显示在弹窗内。

## 列表、搜索与后台归属

- 用较多工程、长应用名/包名和较大的工程图标刷新：首页首帧、滚动和搜索分别测量，不以编译或使用线程替代性能测量。
- 检查项目和会话列表的节奏、项目行尾菜单及「继续上次项目」；输入有效关键词后收起近期区并显示结果数。权限和读取失败有恢复入口；会话页只显示一个新建按钮。
- 最近打开按实际打开记录排序；在已有文件中编辑正文不应被错误解释为目录最近打开时间。
- 搜索覆盖工程目录名、应用名、包名；清除恢复原列表。快速输入和交错刷新，旧结果不得覆盖新查询。
- 多个大正文会话：列表读取应只取元数据；点击单个会话时才加载正文。
- 刷新后立即切页、后台、关闭首页或重建：过期后台结果不得访问已释放视图或覆盖新页面。
- 首页「帮助」输入关键词、切换分类并滚动，点进文章后按返回，核对原查询、分类和列表位置。再从编辑器打开帮助并返回，检查原标签和光标；在 Agent 中打开帮助应直达文章，返回原对话。

## 性能采样（仍需设备）

- 固定设备、主题、字体、窗口尺寸及同一批项目/会话，分别记录冷启动、编辑器返回首页、切换四页、快速搜索、连续滚动；不要混用冷/热缓存结果。
- 对改动前后各重复相同操作，记录帧时间分位数/掉帧数、首次可操作时间和峰值内存。可用系统帧统计或 Perfetto；JVM/宿主替身中的少量耗时不作为手机上的提速倍数。
- 大量索引记录下，确认首次显示与单条更新；不变刷新应不重绑定全部行、不重建最近卡片、不让 loading 文案撑开头部。删除、重排、搜索清除后点击仍需指向正确工程/会话。
- 帮助页改为回收列表后，检查分类标题、卡片间距、点击与滚动恢复；同时观察 ViewPager 预加载相邻页和设置页首次构建的开销。
- 若冷启动仍卡，进一步采样 bootstrap 的类名预加载、资源反射、图标解码与 GC；这些只是待定位的候选点，不能凭源码直接断言是当前设备瓶颈。

## Android 设备矩阵

- 工作台改版验收：在键盘打开时核对当前文件、运行目标及查找匹配；切到同名标签后替换，回到原标签确认内容未改。布局助手内输入属性后点另一个控件，确认原选区和输入仍保留，应用后才出现源码保存动作。
- Builder 交接：按项目身份核对选项和冻结版本。设为无有效签名方案时看选项旁的提示；启用类移除后，用返回键收起选择器只回到等待状态，明确选择保留或取消后才推进。查看产物回执并核对历史条目，三键导航与大字号下仍可操作底栏。
- 手机竖屏/横屏、平板、分屏从宽到窄再变宽；保持选中目的地，窄窗编辑器能临时回退抽屉而不改写平板偏好。
- 工程树：打开含 `app/`、`res/layout/` 和 `res/string/` 的工程，分别展开，切标签后定位当前文件；在工程根和子目录新建或粘贴时核对确认目标。从文件栏「更多」切回目录，确认底部仍优先显示当前目录，点击父级与省略号可导航。批量选择走「更多」；窄窗口及大字时校对菜单内的新建、定位，旋转或重进工程核对展开状态。
- 主题色修改后 recreate、旋转及系统回收恢复：四页不空白，当前 tab 与导航选中项一致，滚动位置合理恢复。
- TalkBack 顺序滑动和触摸探索：每个设置开关一次焦点即可知道名称与状态，切换后状态播报正确。
- 功能栏自定义：上下移动控件触控范围、名称、复选框关联及重建后焦点；外接键盘也可连续操作。
- 系统字体放大与显示尺寸放大：输入框、运行状态标签和长工程元信息不裁切关键内容。
- 横屏或小高度分屏中，上滑应收起项目/会话头部，下滑可重新找到主操作；不能因最近工程/错误文案变高而完全挤没列表。测试中英文、1.3×/2×字体和键盘显示后的状态。
- 三键和手势返回：首页各 tab 提示（若有）绑定可见宿主；编辑器先关闭抽屉/搜索，再执行安全离开。
- 浅/深主题、项目图标与主题资源、键盘弹出时确认按钮可达；未启用 edge-to-edge 时不盲目叠加系统栏 padding。

记录设备型号/API、字体与窗口设置、操作步骤、截图或日志、结果及尚未覆盖项。区分桌面测试、模拟器和实体设备，未走过的分支继续保留为待验。
