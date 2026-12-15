# NeLua 编译器与运行时验证记录

[总览](README.md) · [首页和编辑器验收](../HOME_VALIDATION.md) · [手机端复现步骤](../../tests/runtime/pipeline/README.md)

记录按验证时的包、引擎与设备解读。早期阶段的限制不代表当前版本，也不能把隔离探针结果视为默认应用行为。

## 2026-12-15 默认模板与只读布局预览

内置运行 Debug 使用 NeLua v2 模板。TestTemplateGenerator、TestCreateProject 和 JVM 选测 17 项通过（app 13、runtime-host 2、compiler 1、language 1）。[LayoutTemplateTest](../../compiler/src/test/java/com/nekolaska/compiler/LayoutTemplateTest.java) 通过 PhoneBundle 和真实页面 VM 加载模板，使用 JVM 替身接收控件操作，两次回调依次得到 1 和 2。另检验静态预览拒绝动态表达式和重复 ID、快照包含布局模块、Lua 表脱离原状态及手册示例。尚未在 Android 上验证触控、深色主题和不同屏幕的排版。

双包 Debug 证书一致，内嵌模板与独立构建一致。IDE 与模板 DEX 均检出 LayoutRenderer、LayoutSpec、LayoutTable，模板中未检出 Sora。产物位于 `D:/NeLuaJ-Test/runtimeFramework/layout/`。

| 文件 | SHA-256 |
| --- | --- |
| ide.apk | `809777e32a0ae8c90660d1861d5ac72d28192aea97be123d7699763e9cc5311d` |
| builder.apk | `c6622e1af81c197eaedca476ad79c2fc5611648406a2f10b67b4fda9a8251474` |
| 内嵌 nelua-template.apk | `db78ab27ee2b85735160e12be22bbfe765a42c8d0bd12e78dc4a1399808ab9ac` |
| host.jar | `62d335a0c8b3486ad5aa4964ea1bb29c4e090139c8df8a39ad36d7985008698f` |

## 2026-12-15 混合模块与内置语言手册

JVM 通过 compiler 120 项、runtime-host 40 项和 LanguageManualTest 1 项。VM 主模块通过 require 调用生成类导出的加法函数得到 42。另测参数补 nil、多返回、不同状态、缓存、链接及依赖失败。两份手册共 8 段示例通过前端预览，未逐段执行。编辑 Markdown 后用 `pwsh -File tools/render-nelua-help.ps1` 更新帮助页，加 `-Check` 检查同步。

桌面 Builder 用 `D:/NeLuaJ-Test/runtimeFramework/hybrid/project` 中的 pipeline 副本构建独立 Debug，将 settings.lua 改为局部函数 title 按整数条件返回标题。APK 的 DEX 类定义表中存在 init 和 settings 两个生成类，settings 报告 fn0 在第 2 行。main 使用 VM。包内无 Lua 源、裸 Class、报告或重复的模块字节码。尚未安装、测量性能或验证手机 D8。

内置运行 IDE Debug 包中两页 HTML 与生成文件一致，AI 页代码块解码后与 Markdown 原文一致。未实测 WebView 复制按钮。IDE 构建仍有旧 LuaJ++ JAR 的 D8 栈映射警告。

| 文件（D:/NeLuaJ-Test/runtimeFramework/hybrid/） | SHA-256 |
| --- | --- |
| ide.apk | `d4d5f7df57f5ace00603e03551dee2556098a006458e59736c070c4b27c9bf82` |
| hybrid.apk | `4eba785e5e0d3aeb49f7ab6e09997df61209177d888551715d7eab21ff9d300e` |
| host.jar | `d53df3f5bcf636805e8e86ddffd837a8b0c42b89c9be43a831f9d41c62d22332` |

## 2026-12-15 编辑器任务、补全和资源读取

JVM 通过 75 项（runtime-host 38、app 选测 37）。覆盖快照交付前取消、窗口结束、旧菜单解析、补全字段兼容及工程文本路径、大小、编码和中断。未在设备上操作新回调、旋转页面或安装导出包。旧 LuaJ++ JAR 的 D8 栈映射警告仍在。

使用 `-PneluaEmbedded=true` 和同一 host.jar 串行构建。双包 Debug 证书相同，Builder 内嵌模板与单独构建逐字节一致，模板 DEX 未检出 Sora。产物在 `D:/NeLuaJ-Test/runtimeFramework/ide-native/`。

| 文件 | SHA-256 |
| --- | --- |
| ide.apk | `7914349d3958db0f2c7bba05740e5415cae10a112039e9778b3a574f122b5384` |
| builder.apk | `db1ba216a9fb73272ed9cddf59ce8911acc2f1eeb42268befecf50d18ad641ab` |
| 内嵌 nelua-template.apk | `f6529b0de884cfadd33d0424b937839d0d9cc2c522edc580e979c1825a7a17b5` |
| host.jar | `59dec149752d6c3e73a4e3c847f7cd3a1d4797748fa38c6857bc2af66b89a58d` |

## 2026-12-15 工程 Worker 和跨文件提示

JVM 通过 225 项（language 64、compiler 117、runtime-host 35、app 选测 9）。[WorkerProjectTest](../../compiler/src/test/java/com/nekolaska/compiler/WorkerProjectTest.java) 编译页面和未被 require 的 Worker，使用模块包字节码验证独立状态及多值传递。另测非法模块、参数、超时后队列恢复，以及跨文件调用的局部遮蔽、动态写入、未保存缓冲和检查期间文件变化。未安装到 Android，未测设备上的页面销毁竞争和 Worker 内存峰值。

Debug 双包签名证书一致，Builder 内嵌模板与独立构建逐字节一致。产物在 `D:/NeLuaJ-Test/runtimeFramework/worker-modules/`。

| 文件 | SHA-256 |
| --- | --- |
| ide.apk | `18d08295686f6b5f0333b05fc6dc445fd7b85231813d4b73b4ad808193d85249` |
| builder.apk | `d30e02beb493c24938dcd5fd3e407d6f3bba05c7b94d30446b96184388275c24` |
| 内嵌 nelua-template.apk | `38fd2c07002bf7c2957236ac10fc68ecaf575bef17956c353f6b59fa6ffdf1cb` |
| host.jar | `7ee4755659975c1734576e776c4a681c6e9a14f56d60445a60ffb4fc359a78f5` |

## 2026-12-15 异步箭头、页面迁移与 Sora

Gradle JVM 通过 261 项（language 61、compiler 116、runtime-core 13、runtime-host 32、app 选测 39）。补充同页 Java 代理测试后直接用 JUnit 运行 LuaPageTest，6 项通过，其中 1 项新增，合计 262 个不同用例。覆盖异步箭头、页面兼容函数的参数和返回值、取消、void 代理挂起、拒绝异步同步返回值、格式化幂等、模板保护及引用高亮。

Debug 双包同证书验签通过，内嵌模板和独立构建逐字节相同。未安装到设备，未验证真实 Android 点击、键盘输入和旧工程整体迁移。产物在 `D:/NeLuaJ-Test/runtimeFramework/page-compat/`。

| 文件 | SHA-256 |
| --- | --- |
| ide.apk | `6b3c87c0c8346eb43cb3ba9805d6fadf56cfbba8d32e4248eeb005dd36c50759` |
| builder.apk | `4e244780ae45cd92f2e79c98a63b571b2e89a533a75632bf98cf02ad8387f824` |
| 内嵌 nelua-template.apk | `44cb8f69bf65fdd2795d6e76fd9575b1a98edb39e3e9d4965badba3faecd95e0` |
| host.jar | `48947f24ca74c86d3d649c428a82306fc66192e8311c02df048b739d783463a3` |

## 2026-12-15 页面任务、取消与语言收尾

JVM 通过 254 项（language 60、compiler 112、runtime-async 12、runtime-core 13、runtime-host 31、app 选测 26）。覆盖入队超时、单槽页面启动、拒绝时保留未消费任务、取消与迟到回复、请求组超时、嵌套局部解构和作用域函数。[运行中取消测试](../../runtime-host/src/test/java/com/nekolaska/host/RunningCancellationTest.java) 首次发现整数 for 快速路径绕过取指检查。修复后普通 while 与优化 for 均跳过 catch，按顺序执行 defer、finally。测试固定了发出取消的时点，未测取消延迟。

IDE 与 Builder Debug 同证书验签通过，内嵌模板与独立构建逐字节一致。未安装到 Android，尚需实测长循环开销、阻塞操作和页面销毁竞态。产物在 `D:/NeLuaJ-Test/runtimeFramework/tasks/`。

| 文件 | SHA-256 |
| --- | --- |
| ide.apk | `62ad2dbaa6eaa2afb14a56e54c7efa38a3e75b52fddf0d29f7f84dea52fb8c6f` |
| builder.apk | `c890356a3c31375505e83a7265a79a4a172ae30d3f07f617d0be70d886bfd3d8` |
| 内嵌 nelua-template.apk | `9b26937f0f3af79b684bed66ed977142dd974f264212f1f75f4fa2fbc24b0e69` |
| host.jar | `ca254a1d2b97e73247657f684213893ac50fcd07a6925f03fa598e77b55c3ba3` |

## 2026-12-15 原生异步与请求组合

JVM 通过 238 项（language 58、compiler 106、runtime-host 25、app 选测 49）。[页面执行测试](../../compiler/src/test/java/com/nekolaska/compiler/AsyncApplicationTest.java) 使用真实编译字节码和模拟请求，覆盖递归、捕获、默认值、异常重试、组合顺序、注册失败、取消和迟到回复。另验任务提示与局部遮蔽。IDE 与 Builder Debug 同证书验签通过，内嵌模板和独立构建逐字节一致。未安装到 Android，未验证真实网络、旋转与页面销毁竞争。

产物保存在 `D:/NeLuaJ-Test/runtimeFramework/async/`。

| 文件 | SHA-256 |
| --- | --- |
| ide.apk | `2633530b847a201f775df33906634e0fed5fe7422dc72080cbad27ff36b2677e` |
| builder.apk | `564ea1dcddf622aef83a2947e28e63169ba2ec5926465f7a8191992b1730c221` |
| 内嵌 nelua-template.apk | `ee75e275f5c15d3da03e24ae3b3f7b72cb634810f01b62d7353522d98072b73a` |
| host.jar | `e76bc187833b52efec3646b9e95fc5eeef46d4d6ab06baecdbc3681f3d6e1d83` |

## 2026-12-15 异常与作用域清理

JVM 通过 218 项（language 54、compiler 92、runtime-core 13、runtime-host 25、app 选测 34）。[编译执行用例](../../compiler/src/test/java/com/nekolaska/compiler/CleanupApplicationTest.java) 包含编译后字节码在 LuaPage 中两次挂起，catch 恢复并返回多值，defer 先于 finally 执行。[宿主用例](../../runtime-host/src/test/java/com/nekolaska/host/LuaControlTest.java) 单独覆盖关闭挂起协程，清理顺序为 inner、finally、outer，迟到回复不触发 catch。两包 Debug 验签通过且证书一致，Builder 内嵌模板与本次独立构建逐字节相同。未安装到 Android，页面销毁与网络回调竞争留到设备集成。

产物保存在 `D:/NeLuaJ-Test/runtimeFramework/cleanup/`。

| 文件 | SHA-256 |
| --- | --- |
| ide.apk | `d3a36167d3e5c65489959a60f4c639909ea4fc9909df141a8b5236b0f769ed25` |
| builder.apk | `45e57e292dcde2a71d5cc6d369999686e4c08ff7e0179c336e48cc8433eaced8` |
| 内嵌 nelua-template.apk | `9dce6eaf57d0af9ba147e3a0b3131471228f0d0e567e4883b83c774a56570213` |
| host.jar | `75cec4479e490e475f5a4ccc4894c0a4507ac665c535c0645193e2387cfcecd2` |

## 2026-12-15 表达式与解构

JVM 测试通过 188 项（language 51、compiler 80、runtime-host 23、app 选测 34）。覆盖插值嵌套与求值顺序、分支惰性、局部解构及字段改名后的类型提示。IDE 和 Builder Debug 同证书验签通过，内嵌模板与独立构建逐字节一致。IDE 和模板均保留 Lua、luajvm 许可与协程服务声明，模板 DEX 未检出 Sora 包路径。此次未安装到设备，下面的设备结果属于上一批。插值内部的编辑器补全与格式化仍待验证。

产物保存在 `D:/NeLuaJ-Test/runtimeFramework/expressions/`。

| 文件 | SHA-256 |
| --- | --- |
| ide.apk | `949262a7386070ea6017202e442537325086f6d0ab5fc56b92c43300593d16f5` |
| builder.apk | `6eed5e8b612cdbb6b59b1ffcd7e689c2c09be19a968a38b073c11075be922a76` |
| 内嵌 nelua-template.apk | `7d7ff2716e31859ad17dc0ac61a3f11a8faadd3400186df8fe36c3b83103c801` |
| host.jar | `a3d38b4f49d3183aa917f317469f56deaca4c5e2c10238050b789e89939dcfe0` |

## 双包 Debug 与现代语法联验

Android 14 x86_64 的只读 NeLuaJ_UI，按[内置运行步骤](../../tests/runtime/pipeline/README.md#内置运行的双包实验)重建宿主、模板和两个 Debug。安装前记录目标工程不存在、旧包版本和签名。未安装外置 Runner，确认信任后启动 IDE 的 :nelua 进程。MobileCheck 同时使用 Java 导入别名、具名类型、默认参数、箭头回调、可选调用、ipairs、continue 和字段复合赋值。IDE 与系统安装器安装的独立包均显示 Pocket Lab / 42!，子页存储及返回值均为 input returned。7 个文件摘要前后一致。安装包 SHA-256 与 Builder 输出一致。

相关 JVM 测试 language 41、compiler 78、app 32，另有 TestHomeTranslations 与 TestMcpServerUi。证据在 D:/NeLuaJ-Test/runtimeFramework/two-package。IDE 自身仍使用旧核心，未验收发行升级、旧底包兼容或箭头函数体内的全部编辑操作。

- ide.apk  7eb7a9df12b0f6f7830f3190dc339f0907bda28657e90c38830f6dddba27e5e3
- builder.apk  1c28dc33b6ab3be86ee7adfc12e9e4fb74daa4d46dea88fa4a7e0f228d502654
- standalone.apk  1416eab3aed6e6e7d8854d62bc81dbe65df53db39906ec63419a1fcac7b3ad47

## 2026-12-15 手机端编译与独立安装

使用 Android 14 x86_64 只读 NeLuaJ_UI，先记录已有包和目标目录，覆盖模拟器中的同签名旧 Debug，不操作实机。证据在 D:/NeLuaJ-Test/runtimeFramework/mobile 与 phoneArt。[构建与操作](../../tests/runtime/pipeline/README.md#手机上从新建到安装)。

- 手机新建 PocketDemo，编辑器末尾写入 `--42` 并保存，Runner 显示应用名。Builder 生成默认图标 APK，经系统文档选择器另存，摘要与 Builder 一致。
- MobileCheck 用预置的 7 个工程文件，含自定义 PNG、文本、配置与 4 个 Lua 文件。IDE 调起 Runner，再经 IDE 调起 Builder 和系统安装器。独立包 com.nekolaska.mobilecheck 2.3.1 (23) 启动成功。两端均显示 Pocket Lab / 42!，验证 require、asset.read、Java Math.max、路由、存储与子页返回 input returned。前后 7 文件哈希相同。
- 从已安装应用拉回 base.apk，摘要匹配 Builder，apksigner v2/v3 通过。aapt2 核对名称、版本、图标与入口。逐字节核对图标和配置、文本，检查模块索引、字节码头、无 Lua 源码、保留 VM 服务及许可。未在该路径实测公网请求、进程重建或正式签名。
- Android 隔离探针 Debug 和 R8 均通过动态 Class 转 DEX 的混合值、Java 调用和轻量挂起验证。1024 个任务挂起、1023 个恢复、1 个取消。尚未切换应用调度器。
- JVM 结果为 app 714、language 14、compiler 66、runtime-core 13、runtime-host 22、runtime-async 9，零失败与跳过。TestTemplateGenerator、TestCreateProject、TestHomeTranslations、TestMcpServerUi 及运行菜单和翻译语法检查通过。

| APK | SHA-256 |
| --- | --- |
| IDE Debug | 90ef3469dd09ab2206c285d37215bb830d54f047b5edd370037d731073ed4981 |
| Runner Debug | 3461d7879d3849c010f3b5e2eb94554b603e616ed22fab99376d0e7fe0bd3cde |
| Builder Debug | 6e76eec3292b251f72ae20f7ca33466ff6fcce946abb067dc9dca34bb1f7128a |
| Pocket Lab | 9f626c187db492667bf385c1d2470ab3239db8d6ea57c931266e1d93c5e3177f |
| PocketDemo | a447f55bc1f8b5a6fd3ef46b54939500476c2436e3ef96f4671e10f6c6a3c83b |
| Probe Debug | 52c7043855d8bd1aea8ddcc881b25ef1de57ed18e8e2715ac9d833b371d9cea9 |
| Probe R8 | aa597096420062389702f6bb8b0ed21806768c5d49ebccd958ae9c7b00a63a87 |

## 2026-12-15 IDE 运行与 Builder 独立打包

[三文件源工程与复现步骤](../../tests/runtime/pipeline/README.md)。本机证据保存在 `D:/NeLuaJ-Test/runtimeFramework` 中。联合构建使用当前未提交源码、Android 适配 host.jar、JDK 21、命令行独立 Builder 模块及调试密钥。该模块固定单页应用标识，不改变正式 Builder。

- JVM 结果 835 项，app 713、language 14、compiler 64、runtime-core 13、runtime-async 9、runtime-host 22，含未变模块的缓存结果，无失败或跳过。见 lines2、lines3、lines4、linesFinal 日志。LuaJ++ 语法检查 9 份，TestHomeTranslations、TestMcpServerUi、TestEditorAdapter 通过。卡片应用重新预编译并构建 Debug。动态 Class 测试覆盖浮点、字符串、Java 桥和空值分支，LightTask 在一个线程退出后由另一线程恢复 1024 个任务。未做这两个后端的 Android 性能或 DEX 对照。
- 第一次重复打包时 Builder 守护进程沿用已清理的临时目录，压缩资产失败。package.ps1 改用单次 Builder 守护进程。pipeline2.log 和 package2 记录从三份源码编译到 APK 的成功结果。APK 的 assets 和 Bundle 中三份 .luac、modules.list 逐字节匹配，无源码或外部清单。IDE DEX 含共享绑定 IR，未检出候选 Globals、ASM ClassWriter、LightTask、LuaScreenActivity。
- Android 14 x86_64 只读 NeLuaJ_UI，先记录原包 73 和目标目录状态。首版 IDE 直接传本地 ResultReceiver 子类，Runner 解包时找不到 IDE 类。修正为框架代理后仅更新 IDE。pipeline/standalone.xml、runner.xml 均显示 `NeLua ready / 42`。另一个工程读 nil 字段，error.xml 显示 main.lua:4，点击定位后 located.png 确认第 4 行高亮。两次运行均有 Page released，before.txt 与 after.txt 相同。首次崩溃遗留的缓存由过期清理处理，测试模拟器已关闭。跨文件版本拒绝以 JVM 验证为主，未测试物理设备或发行签名。

| 最终设备回读文件 | SHA-256 |
| --- | --- |
| app-77-2026-12-15_18_07_53.APK | `73ffb0986ea160cdcadddf09bcd81717154c00c2b759f117e76a9ea4fc39d948` |
| runner.apk | `4962a76c8167912c5a312f0c2cdd11fee19d5434499a21c4fbcbba7b29082fde` |
| NeLua-standalone-debug.apk | `f76401aed24fede0884fb50de1327cc0cc74eae222010232df9ef96ee9f5dceb` |

## 2026-12-15 NeLua 文件试用与工程产物

[试用方法](../HOME.md#nelua-文件试用) · [交接清单](../../compiler/README.md#现代方言与-builder-交接)。记录在 `D:/NeLuaJ-Test/runtimeFramework` 下的 ideModern3、ideSyntax、ideTranslations、modernFinalBundle、modernFinalVerify、ideGuide 日志及 modernIDE 目录。

- 离线 Gradle 串行构建。JVM 结果共 817 项，app 711、language 11、compiler 51、runtime-core 13、runtime-async 9、runtime-host 22，含未变模块的既有成功结果，无失败和跳过。LuaJ++ 语法门禁 9 份输入及 TestHomeTranslations 通过。ModernProjectTest 用候选 VM 验证接收者单次求值、false 保留、nil 回退、挂起位置及原文偏移。Class 新增共享可变捕获，cells.lua 已生成对照样例，未在本轮重跑 D8/R8。
- Android 14 x86_64 只读 NeLuaJ_UI。先记录原包 73 和新目录为空，覆盖安装 Debug 77 一次。设备端 SHA-256 与 `app-77-2026-12-15_17_51_24.APK` 一致，`297ad8808966cc0a80809fac4df55101485d01fd9550263f8793f47b20601e29`。Sora 打开 ModernCheck，文件菜单预览显示展开后的局部函数。工程检查得到三文件、一条模块调用。before.txt 与 after.txt 三份源码摘要相同，未产生 .luac。另加独立 bad.lua 后，问题列表定位 L2:22 与 L3:25。见 preview.xml、dependencies.xml 和 problems.xml。未运行用户工程。
- 实测后将具体错误原因放入问题列表，补齐可空 LuaDoc、表及函数初始化检查、CLI 帧布局输出和中英文首页指南。最终 Debug `app-77-2026-12-15_17_57_15.APK` 的 SHA-256 为 `9f18abc72a126b8f2fab17374ff887128c210300481dd08e205d0fbbbe6237c9`。最终包仅构建，未重复安装。现代语法与工程检查的详细错误仍主要为中文。
- [BundleReader](../../compiler/src/main/java/com/nekolaska/artifact/BundleReader.java) 单独通过 javac --release 8。对 ModernCheck 的 bundle 和 verify 成功，读取三份字节码和 modules.list。旧式 init.lua 顶层全局赋值被 APPLICATION 拒绝，试用工程用返回表的配置。正式 Builder 尚未接入。未实测生成恢复帧、Class 动态值、IDE 一键运行或安装升级发布包。

## 2026-12-15 工程编译与通用宿主

证据在 `D:/NeLuaJ-Test/runtimeFramework`。JDK 21 离线串行 Gradle 验证通过，language 4、compiler 41、runtime-core 13、runtime-async 9、runtime-host 22，共 89 项，无失败或跳过。check 报告卡片四模块共 13 处直接 await。project、compileCards 与三份已安装卡片 APK 的四份 .luac 及 modules.list 逐字节一致，assets 内无 .lua。最后增加报告预算与分页单测后重跑合并构建和 CLI，未重复安装。

Android 14 x86_64 只读 NeLuaJ_UI。device1 与 probe1 保留安装前包状态、回读 APK 与日志。仅使用独立调试密钥测试包。

- [卡片验证](../../samples/lua-cards/verify.ps1) 三版验证翻面、目录取消和选题、保存与清除掌握记录。minified 追加执行 Test-LastPage，滚动选中第八题，强停进程再启动，目录显示掌握 1/8、当前第 8 张。fixture 经本机回环验证 404 后继续操作、取消、异常正文、重试解析 5.10.1 和等待期间退出。未验证公网稳定性、父页被系统回收后的整条回传路径或大数据集性能。
- [独立探针](../../tests/runtime/android/verify.ps1) 两版均有 JAVA_ANDROID_OK、PRESSURE_OK、VM_DEX_AND_HOST_OK、OLD_SCREEN_RELEASED 和 NEW_SCREEN_OK。八例 VM 与 DEX 一致，含 factorial.lua 返回 720、loop.lua 返回 12。完整应用仍由 VM 执行。活跃量分析未改变 Android 挂起线程数。

| 回读 APK | SHA-256 |
| --- | --- |
| lua-cards-debug.apk | `45da64a321f84fee68e05b714788f34f9b5e8784a9f0cd9380a4cc3641698d59` |
| lua-cards-minified.apk | `067c6e39ffae1eef4bc7f6c4e6fe30742c73b9930486c6d2365c56738eb8a0c1` |
| lua-cards-fixture.apk | `c27c4bd108dbdacb557b45c4153ecfa1d667bbc01b0c7a99eb27ecdb1be535f7` |
| runtime-probe-debug.apk | `284163cc0f09645516398889e87bc332ac809d15af37afe7549d993aacd6489f` |
| runtime-probe-minified.apk | `55e9cb8a49e4278224f067b0dae7b9d8338a98a517d2b59f222704134b2565d7` |

## 2026-12-15 目录与学习进度

[示例与复现命令](../../samples/lua-cards/README.md) · [编译器](../../compiler/README.md#应用模块编译) · [Java 转换](../../runtime-core/README.md)。本机证据 D:/NeLuaJ-Test/runtimeCatalog。设备记录在 device1，含同包冲突检查、安装哈希、目录截图、UI 层次、HTTP 服务及页面关闭日志。

- 五模块 JVM 共 71 项通过（language 4、compiler 29、runtime-core 10、runtime-async 9、runtime-host 19）。本体 Debug 全量单测 707 项通过，无跳过。单独筛选的 19 项已包含在全量中。远端 CI 未运行。
- [跨页回归](../../runtime-host/src/test/java/com/nekolaska/modules/StudyFlowTest.java) 使用与 APK 同源编译的模块，替换 UI 与存储，覆盖选择后重复回复、写入失败仍保留旧卡及继续翻面。新增编译测试检查 self 捕获、接收者只求值一次、下标赋值、挂起点遮蔽和返回值数量。IDE 只根据已完成的十进制整数调整 Java 签名顺序，新内核拒绝整数传给过窄参数时静默截断。
- Android 14 x86_64 临时只读 NeLuaJ_UI。Debug、R8 minified、R8 fixture 安装哈希与本机一致。三版都通过标记掌握、目录计数、取消后保留答案、选择第二题、重开恢复、撤销标记及再次核对目录。四个 .luac 和 modules.list 均逐字节匹配构建输出。目录由原生 ListView 复用行，测试只覆盖八道题。
- minified 另测滚到第八题并选中，标为掌握后强制停止该独立测试包，冷启动仍为第八题，目录计数为 1 / 8。见 scroll-restarted.xml、scroll-after.xml、last.png。该项未覆盖父页等待期间被系统回收。
- fixture 复测回环 404、取消、异常正文、503 后恢复及请求期间退出。观察到五次页面释放。挂起点仍由 VM 协程运行，尚未生成轻量帧或在真机测量。未改正式运行时或 Builder。

| 产物（APK 使用调试密钥） | SHA-256 |
| --- | --- |
| host.jar | `278d3d5945b547d0de0ecc36da61111342cb2e9a119704e15dc574079ce0da5f` |
| lua-cards-debug.apk | `986e7d3f2cdff250b279945d8793ee8878679bb9f2d76032e6d23f30c49df61c` |
| lua-cards-minified.apk | `0fde00f3b2db45b2cb6c6c7a6267708eaa11476d86839aaca0132154e9d246e3` |
| lua-cards-fixture.apk | `780acff364a0c3f46179bdd9cb7fc232e7c1f8eede8fef249bf6c113ae79f431` |

## 2026-12-15 Lua 控件与网络请求

[应用入口和命令](../../samples/lua-cards/README.md) · [编译器](../../compiler/README.md#应用模块编译) · [HTTP 契约](../../runtime-host/README.md#可恢复-http-请求)。证据目录 D:/NeLuaJ-Test/runtimeCards。设备为 Android 14 x86_64 临时只读 NeLuaJ_UI，device1 保存安装前包查询、安装哈希、界面 XML、截图及日志。以下记录更新前一版卡片应用的范围。

- 五模块 JVM 共 65 项通过，无失败或跳过。language 4、compiler 27、runtime-core 8、runtime-async 9、runtime-host 17。含 HTTP 超时、超限、重定向、错误编码、排队取消和显式取消，另有模块缺失、非法宿主引用及文本冒充字节码的反例。CI 已加入 compileCards，尚未运行远端工作流。
- main、ui、study.deck 三个模块进入 APPLICATION 绑定 IR。main 使用局部 +=，静态 require 在构建时关联。三版 APK 中提取的 .luac 逐字节匹配编译输出，仅另有 cards.tsv，不含 Lua 源文件。VM 后端保留兼容源码展开。Class 后端未承担整套应用。
- Debug、R8 minified、R8 fixture 均由 Lua 创建页面并绑定事件，翻面、切换、结束、重开恢复及返回上一张通过。minified 实际经 HTTPS 读取 [Lua 下载目录](https://www.lua.org/ftp/)，能显示问题和翻面，测试时答案为 Lua 5.5.1。见 https.xml、https-answer.xml 及同名截图。此值随网站更新。
- fixture 仅访问受控回环服务。404 后本地卡仍能翻面，显式取消显示取消提示，错误内容未覆盖卡片。503 后自动重试一次得到 200，正确选出模拟数据中的 5.10.1 而非 5.9.9 或预发布版本。返回本地后再次发起请求并在等待期间退出，日志有两次页面释放，无 Page failed 或崩溃。测试结束已移除端口映射并关闭模拟器。
- 轻量协程仅在 JVM 测试源集中手写两个挂起点，1024 帧共用一个执行线程。没有替换 LuaThread，未测真机内存、耗电或进程回收。没有改动正式应用、底包或 Builder 的运行路径。

| 产物（APK 均为调试密钥） | SHA-256 |
| --- | --- |
| host.jar | `f5182ae6ac238847c27e9de625ee75967a4f66ec9f415e8154312d62f1284c89` |
| lua-cards-debug.apk | `e8fd65e5b2579fa5f7ab5eae0cc53d43ea2c842091247da3611d6f5a9841401e` |
| lua-cards-minified.apk | `a14b297e9030faef47eb60c5c67586b3adeb2a904588dd372f510a179e244aa8` |
| lua-cards-fixture.apk | `ef46422f5a3eeaf04d24d50b92a2d6efe765feb52b376f49eddba70d7815caff` |

## 2026-12-15 独立 Lua 卡片应用

[应用与复现步骤](../../samples/lua-cards/README.md) · [共享页面和 Worker](../../runtime-host/README.md) · [编译器](../../compiler/README.md)。本机记录在 D:/NeLuaJ-Test/runtimeApp。最终设备记录在 device3，含安装前同包查询、哈希、页面 XML、截图和日志。

- 五模块 54 项通过，language 4、compiler 23、runtime-core 8、runtime-async 7、runtime-host 12。另执行本体 `*LuaJava*` 过滤测试 18 项通过，均无跳过。Lua 5.5.1 官方 _port 在本地 JVM 输出 final OK，沿用前一记录的 Windows 排除项。未运行远端 CI 或全量 IDE 回归。
- 局部 IR 覆盖递归、捕获、调用结果数量、比较、if 与 while。VM 保留调用语义，Class 对新增结构明确拒绝。卡片应用直接执行标准 Lua 模块，未将整套应用编译为 Class。
- 首轮精确执行状态绑定在 LuaValue 类初始化时触发空指针，线程局部存储已移入 LuaStates。R8 报缺失 ProcessHandle，Windows 路径替换已移到 JVM 源集。宿主准备、参数转换和清理在所属状态执行，交给协程前释放执行锁。HostBundle 排除测试探针和编译夹具，原 ActivityBundle 也重新生成成功。
- Android 14 x86_64 临时只读 NeLuaJ_UI。D8 和 R8 独立安装包均校验设备端 SHA-256，真实点击查看答案、下一张、结束学习，再从入口启动恢复到第二张，上一张回到第一张。两版均记录 Page released。已核对 DEX 无 ProcessHandle 或测试入口，APK 含两个许可及三份应用资源。
- 异步请求为本地题库和偏好写入。没有验证 HTTP、系统杀进程、真机资源上限和旧工程插件。挂起的 LuaThread 仍占平台线程。只使用调试密钥，未更换正式宿主和底包。

| 产物 | SHA-256 |
| --- | --- |
| host3.jar | `ce453209b872440aa606853b7c570d23874c72bb3a22c2174e8394fbafdf92e4` |
| lua-cards-debug.apk | `eca70dc0f30cbf1c7908fc99fd9da7aeb719d2759b948cb0a0001065f9489f21` |
| lua-cards-minified.apk | `74c9446f2489e573a00606f3594b732e872267d577e757ef2d3dfd38da532a72` |

## 2026-12-15 双后端与任务宿主

[复现命令](../../tests/README.md#双后端与任务宿主) · [编译器](../../compiler/README.md) · [任务契约](../../runtime-host/README.md)。本机证据保存在 D:/NeLuaJ-Test/runtimeBatch，设备日志在 device1。未改正式 APK、Builder 或底包。

- 五模块 JVM 测试全部通过，无跳过。language 4、compiler 18、runtime-core 4、runtime-async 7、runtime-host 4。本地内核重跑 Lua 5.5.1 官方 _port 得到 OK，沿用 Windows 文件、CLI 和 %a 修饰符等排除项。CLI 同源输出 279 字节 Class 和 140 字节 VM 文件，javap 可见 lmul、ladd、lreturn。尚未运行远端 CI。
- 初次 R8 报缺少 Thread$Builder$OfVirtual。已拆出桌面提供者，Android 只合入平台线程实现，未忽略缺失类。测试 Class JAR 的 SHA-256 为 `1ac649b0af05c9332859afd6c801bd950c7af1c0eba0077c725ff27517d3913d`。
- Android 14 x86_64 只读 NeLuaJ_UI 模拟器，先保存安装前状态，分别校验独立包安装哈希并按进程取日志。两版均通过六组 VM 与 DEX 返回值对照，update 14、shadow 7、outer -1、wide 8589934593、wrap -9223372036854775808、order 19。
- 每版提交 32 个任务，两个挂起、30 个排队，第 33 个被拒绝。取消一个后下一项获得名额，关闭后累计释放三个已注册请求，观察到剩余 Lua 工作线程为零。Activity 重建取消旧页面等待及排队任务，迟到回复未交付，新页面在主线程收到 `[42L, null, false, null]`。此处未测真机内存、耗电、网络或不可中断脚本。

| 独立测试 APK（调试密钥） | SHA-256 |
| --- | --- |
| runtime-probe-debug.apk（D8） | `54ca4049570ea203638b1160556c5beb8c7a14f1777118c441ad00bec4c49ff4` |
| runtime-probe-minified.apk（R8） | `ae301f827608a6b8427ed0d50bef5d2952a8c6be9539e32cbd93ed26097a4a4f` |

## 2026-12-15 局部 IR 与独立 ART 验证

证据目录 `D:/NeLuaJ-Test/runtimeIR/`。本次只更改独立编译器、实验内核、测试、CI 和文档。未安装 APK、未读取用户工程，正式本体与 Builder 未变。

- `ci.log`、`counts.log` 和 `local-official.log`。本地离线执行新增 CI 的模块测试任务，language 4 项、compiler 12 项、runtime-core 4 项均通过。工作流 YAML 已解析，远端 Actions 未运行。局部 IR 测试覆盖内外同名绑定、先读后写、运算顺序、源区间和返回值类型。长路径检查覆盖 59 与 60 字符边界、两个相同尾部的中文路径、emoji、冒号数字、词法与语法错误。Lexer 保留缩略消息，编译器从独立字段取得完整源名和行号。上游 5.5.1 聚合入口输出 final OK，仍有 Windows 平台跳过项。
- [ART 夹具](../../tests/runtime/art/ArtProbe.java) 使用本地核心、固定上游的兼容代码与平台线程 SPI。首次 D8 出现 1513 条栈映射表警告。上游重写器跳过原栈映射，现由 [PrepareCore](../../tests/runtime/art/PrepareCore.java) 在重写后重新计算，`framed.log` 中该警告为零。最终 `framed.jar` SHA-256 为 `df3ad95df5a790e6cffde8e1a48512da27f0a8032b553d41f0bb727d0f662a9b`，设备侧相同。这里转换的是 Java 内核，未生成 NeLua Class。
- 只读 NeLuaJ_UI，Android 14 API 34 x86_64 模拟器。传入前记录 `pre-framed.txt`，使用独立临时目录。三次新建 dalvikvm 进程均输出 ART_OK，见 `system2.txt`、`framed1.log` 至 `framed3.log`。每次先验证 Java 大整数重载和尾 nil，再预热 10 次，采集 31 次。编译包含文本编码和加载，执行包含 1000 次闭包调用与表字段累加。下表为各进程的中位数与第 95 百分位，单位毫秒。

| 进程 | 编译 p50 | 编译 p95 | 执行 p50 | 执行 p95 |
| --- | ---: | ---: | ---: | ---: |
| 1 | 0.203 | 0.610 | 0.615 | 1.317 |
| 2 | 0.296 | 0.565 | 0.571 | 1.676 |
| 3 | 0.253 | 0.698 | 0.682 | 1.431 |

每个进程各挂起 1、8、32 个协程，分别观察到 1、8、32 个存活的 LuaCoroutine 平台线程。关闭各状态后观察到线程数归零，含枚举和轮询共约 3.3 至 8.8 ms。未测内存峰值、取消单个等待者、页面销毁、R8 或真机，也未同负载对照 LuaJ++。不得据此宣布加速或将 32 当作安全并发上限。

## 2026-12-15 语言模块与本地内核

证据目录 `D:/NeLuaJ-Test/runtimeA/`。本体 Debug `app-77-2026-12-15_16_35_31.APK`，SHA-256 `029f9e75a97a53a3ed125cbe91c0bea45e710fd9197a615cf8d9bfff5571100d`。本轮未安装或签发正式包，未更改 Builder。

- `all-jvm.log` 和 `test-counts.log` 记录完整 Debug JVM 单测。app 706 项、language 4 项、compiler 9 项、runtime-core 4 项，共 723 项，0 失败、错误或跳过。前端覆盖布局原有行为、UTF-16 行列和输入预算。编译器测试覆盖标准模式、局部扩展、拒绝路径、带调试信息的字节码在新状态加载、尾 nil 和错误行映射。编译时不执行源码。
- [本地内核](../../runtime-core/README.md) 仅四个 Java 文件与固定上游不同。方法与构造器按实际值重新评分，验证大小整数双向调用。两个 URLClassLoader 对调同名类时，包、导入、绑定与构造都命中新类，旧对象保持原身份。JAR 内含 Lua 与 luajvm 许可，未包含隔离类夹具。
- `local-official.log` 使用本地核心源码与上游 5.5.1 套件，Windows、JDK 21、`_port=true`，聚合入口输出 final OK。沿用平台跳过项，包括 CLI 片段、files.lua 和 %a 修饰符。`dual-modules.log` 另用原版上游复现 A 阶段的截断，独立核对来源与本地修复。
- `batch2.log` 和 `apk-boundary.log` 记录 Debug 构建与逐个 DEX 类定义统计。APK 有 431 个 org.luaj 类、10 个 com.nekolaska.language 类，未发现 org.luajvm、新编译器或 LuaLocalLowering。旧 Android JAR 的 D8 栈映射表警告仍在。该结果不证明新内核能在 Android 运行，尚未验证设备性能、线程 SPI、压缩、动态 DEX 和插件兼容。

## 2026-12-15 共享前端与双引擎实验

见 [A 阶段样例、固定提交和复现命令](01-first-batch.md#实测结果)。证据目录 `D:/NeLuaJ-Test/runtimeA/`。编辑器、Sora、布局及 JseBridgeTest 共 465 项 JVM 测试，0 失败、错误或跳过。前端五文件独立 Kotlin/JVM 编译通过。上游 5.5.1 聚合入口在 Windows 的可移植配置通过，存在平台跳过项。局部展开与任务队列样例通过，候选 Java 桥重载截断已复现。绕过缓存的临时对照仅用于定位。未构建 APK、未做设备与性能对照，不涉及正式引擎及 Builder 变更。
