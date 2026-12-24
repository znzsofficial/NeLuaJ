# NeLua 编译器与运行时验证记录

[总览](README.md) · [Legacy 首页和编辑器验收](../legacy/HOME_VALIDATION.md) · [手机端复现步骤](../../tests/runtime/pipeline/README.md)

记录按验证时的包、引擎与设备解读。早期阶段的限制不代表当前版本，也不能把隔离探针结果视为默认应用行为。

## 验证索引

截至 2026-12-24 的接续索引。以下记录按批次保存；同一用例可能多次执行，不跨批次累加测试数。

[当前开发检查点](#当前开发检查点)区分最近本地包、远端 CI 与独立安装证据。下文同名构建输出会随批次覆盖，核对时以各自摘要为准。

| 核对内容 | 证据与适用范围 |
| --- | --- |
| L4 受控子类 | [Lite 自绘、异常跳转、无 D8 反例和导出编译](#l4-受控绘制-view) · [Java 对照与复跑](../../tests/runtime/pipeline/README.md#受控绘制-view-原型) |
| B5 第二、三批 | [单文件重跑](#b5-单文件重跑实测) · [六本原生手册及新旧资产隔离](#b5-原生手册验收) |
| B5 草稿 | [JVM 复现](#b5-十六标签首次重开) · [设备重开与同文修复](#b5-设备重开与同文草稿) · [原 A8 记录](#阶段-a8-materiallive) |
| 新版界面 | [第一轮](#新版-ide-界面验收) · [第二轮](#第二轮界面与操作验收) |
| L5 第二批 | [整组超时与主动取消](#l5-整组超时与主动取消) · [计时与清理](04-async.md#整组超时与主动取消) |
| L5 首批 | [组合等待与取消](#l5-原生异步函数组合) · [异步执行语义](04-async.md#原生页面的-taskgather) · [操作步骤](../../tests/runtime/pipeline/README.md#原生异步函数组合) |
| L4 属性读取 | [getter、菜单形参与设备对照](#l4-属性读取与菜单形参) · [查找规则](10-host-interop.md#原生属性读取与菜单形参) |
| C1 外部结果 | [系统选择器、取消与冲突](#c1-外部-activity-结果) · [请求归属](15-android-pages.md#通用外部-activity-结果) |
| C1 菜单 | [三档工具栏与 Activity 选项菜单](#c1-菜单与工具栏) · [事件归属](15-android-pages.md#菜单与工具栏事件) |
| C1 返回 | [三档内置返回与独立模板](#c1-原生页返回) · [分派契约](15-android-pages.md#注册与消费) |
| L4 首批 | [原生列表与动态桥](#l4-原生列表与动态桥) · [操作步骤](../../tests/runtime/pipeline/README.md#原生列表与详情) |
| 架构整理 3 | [JVM 调用计划与发射](#jvm-调用计划与发射) · [实现分工](05-compiler.md#jvm-调用计划与发射) |
| 架构整理 2 | [结构化类型与绑定 IR](#结构化类型与绑定-ir) · [类型事实与守卫](05-compiler.md#结构化类型与绑定-ir) |
| 架构整理 1 | [前端分析与兼容输出](#前端分析与兼容输出) · [实现边界](05-compiler.md#分析与兼容展开) |
| L3 数值特化 | [循环外数值输入](#l3-循环外数值输入) · [浮点循环累加](#l3-浮点循环累加) · [混合数值特化](#l3-混合数值特化) · [测量口径](../../tests/runtime/art/AOT.md#同源对照) |
| L1 / L2 | [跨文件类型与同步异常处理](#跨文件类型与同步异常处理) · [函数签名与同步清理](#函数签名与同步清理) |
| L1 容器标注 | [列表与字典](#l1-列表与字典) · [类型约定](03-language.md#lua-容器标注) · [用户示例](../manual/language.md#列表与字典) |
| J 与 Lua 首批 | [混编收尾、列表推断与泛型循环](#j-收尾与-l1l2-首批) · [执行语义](16-execution.md#同步泛型循环) |
| Java 编译平台 | [P1 桌面对照](25-java-platform.md#p1-桌面对照) · [验证范围和日志](#java-平台-p1) |
| Java 混编 | [B3.3 八题版](#b33-八题版与真实依赖) · [B3.2 Java 8 回调](#b32-java-8-回调) · [B3.1 原生翻卡](#b31-原生翻卡) · [工程与变体](../../samples/lua-cards/README.md#原生按钮与-java-混编) |
| B2 调试器 | [B2.5 收尾](#b25-调试架构收尾) · [步进与变量树](#b24-步进与变量树) · [工作台整合](#b23-编辑器内调试工作台) · [断点与快照](#b21-编辑器断点与调试快照) |
| 运行诊断 | [生命周期与输出恢复](#b22-生命周期与输出恢复) · [页面错误](#b22-原生页面运行观察首批) · [B1 错误位置](#b1-运行诊断与错误定位) |
| 目录重构 | [R6 测试与独立应用](../STRUCTURE.md#r6-目录收尾验证)。537 项新版、12 项旧版定向分别统计；独立应用验证早于最终 Legacy 目录隔离 |
| 编辑与依赖 | [A8 MaterialLive](#阶段-a8-materiallive) · [A 阶段回归](#阶段-a-重构验证)。短文件性能和干净标签恢复有明确样本条件 |

**复用脚本前**：`b2final.py`、`b21.py`、`b22select.py`、`b23final.py` 等记录了当时的入口、按钮与坐标。B2.3 移除独立 Activity，B2.4 将「单步」改为「步入」并增加「越过」「步出」。按当前页面核对控件与目标行；首次失败和修正过程保留在对应记录中。

### 当前开发检查点

2026-12-24，主仓 `527b9d6e` 之后本地已做[单文件重跑](#b5-单文件重跑实测)、[原生手册](#b5-原生手册验收)和 [L4 受控绘制 View](#l4-受控绘制-view)。最近本地 Debug 摘要见 L4 一节。原生入口与响应式布局仍是[设计稿](26-native-ui.md)，未新增行为验证。以下保留原检查点。

| 证据 | 标识和范围 |
| --- | --- |
| B5 首批 IDE Debug | `apps/ide/build/outputs/apk/debug/native-ide-debug.apk`，SHA-256 `4961b1df466e9d6e81ec776d63dba0425429dd09d2c67f60743ed78b4e504512`。包含两轮 UI 和同文草稿修复。`stageA-b5matching-red.log` 先失败，`stageA-b5matching-green.log` 40 项通过；此前的 53 项与此有重叠 |
| 界面回归 | `stageA-ui24deck.log` 与 `stageA-ui25merge.log` 各 595 + 38 项通过，后续 `ui25frame` 定向 90 项。不同工作树与测试集合，不累加，也不声称 B5 最终包重新执行全部用例 |
| 主仓 CI | [527b9d6e / 51566990012](https://github.com/znzsofficial/NeLuaJ/actions/runs/51566990012) language、VM、hybrid 通过，Legacy 跳过。Hybrid 首轮下载 ECJ 遇 429，重跑通过。含两轮 UI 与恢复修复，未含本轮测点 |
| 最近独立安装对照 | `D:/NeLuaJ-Test/preview-1218/auto-aot/l3weight-214017/org.example.iter.apk`，SHA-256 `8bf204b985fc8c7562a8680f3457328b73c168a96991f7d0e2046793eef67f89`。早于编译器整理、L4、C1、L5；[较早的分档表](#b5-前的压缩点核对)中模板 DEX 和内置运行分别解读 |

后续单列 C1/L4/L5 独立安装、ARM64、进程回收、低内存和升级。API 26 暂停。开发包与独立应用按各自源码、配置和摘要记录，不跨设备推算速度。

### L4 受控绘制 View

2026-12-24，`D:/NeLuaJ-Test/preview-1218/`。Hybrid IDE Debug `apps/ide/build/outputs/apk/debug/native-ide-debug.apk` SHA-256 `c6838c180b30080e4a10715db2352554877744502be24520eeec5fcebd3da2ed`。设备证据 `draw-l4-1224/`，Android 16 x86_64 Lite。已保留同摘要本地副本 `D:/NeLuaJ-Test/preview-1218/draw-l4-1224/NeLuaJ-0.1-Preview-Debug-c6838c18.apk`，不随仓库发布。复跑见[夹具说明](../../tests/runtime/pipeline/README.md#受控绘制-view-原型)。

- `stageA-drawl4first.log`：同步代理 9、PhoneBuild 10、DrawView 3、编辑器草稿 1 项及 Debug 构建通过。`drawl4vm` 无 D8 版 3 项通过，包含明确拒绝。`drawl4abi` Hybrid 两个绘制测试类 4 项、PageClasses 4 项，含同名父加载器冲突。`drawl4real` 将内置与导出编译对照改为完整 ProbeDraw 夹具后单验通过：同 DEX、同代码摘要、入口仍为 VM，类清单仅 `demo.MeterView`。测试集有重叠。SDK 37.2 `javap` 核对公开非 final 父类、公开构造器及 protected 方法描述符；ASM 检查两个父调用各一次、先于相应宿主调用。APK 审计 15 项通过，IDE 和三档模板 DEX 均有 ViewFrame 和 Painter，均未预置工程类。
- `java/generated/again` 和对应 `Done`：手写 Java 对照与两次构建期子类的截图区域 `(0,110)–(1080,1100)` 分别逐像素一致。点击前 RGB `(30,80,220)`，点击后 `(255,150,20)`。同一 `:nelua` 进程 3298 中 View 身份 150028776 → 75677997，先销毁再重建；第二次 VM 与 D8 命中。`end.log` 中创建、绘制、点击、暂停和销毁均在 main 线程。
- `errorback/jump`：绘制故意抛错后仍能重绘，返回点击输出跳到 `main.lua:27`。`asyncdraw` 异步绘制在 `main.lua:21` 注册时拒绝。`duplicate` 同名 JAR 在编辑器 `main.lua:1` 拦截。销毁后旧回调失效由 JVM 反例验证，未做堆快照。独立编译仅覆盖 `compileExport`，未签名、安装、升级或验证 ARM64。同一夹具的交付证据留 C2/C3 补验。

### B5 原生手册验收

2026-12-24，证据根 `D:/NeLuaJ-Test/preview-1218/`，设备与对照脚本在 `native-guide-1224/`。`compare.py` 从当时 HEAD `527b9d6e` 取旧 HTML，比对六份 JSON：175 章的顺序、标题、锚点一致；1037 个新块中，153 个代码块原文逐字符一致，13 张表逐单元格对照，32 个链接目标一致。普通文本和表格忽略空白比较。目录隔离后重跑对照时，须固定旧提交并从 `apps/ide/src/main/assets/res/doc` 读取新资产。

- `tools/render-nelua-help.ps1 -Check`：生成器 6 项通过，API 97 条、TaskApi 35 项、ViewMethod 6 项。`stageA-nativeguide1224.log`：HelpBookTest 和 SymbolHelpTest 各 5 项通过，Hybrid Debug `c32270b1079be2a8a1263b719e5aebaba32fb3ddf5b8f971b5a097bf760e70a4`。`apk.py` 调用 `check_ide_assets` 核对源文件并打开三档嵌入模板检查手册隔离。未做发行签名或独立安装。
- Android 16 x86_64 只读模拟器。`language/project/code/search/hits/api`：从参考页打开语言手册、跨手册跳转、返回、目录、搜索 appfile.delete。`pasted/json`：将剪贴板回贴到输入框，示例 424 个字符与原串一致，JSON 解析后仅含 appfile.delete。`scroll1/next/scroll2/scroll3/rotate`：滚动后下一篇再返回、关闭强停后继续阅读、横屏，示例后段落顶部均为 554 px。旧 WebView 书签只保证原章节，原像素偏移不迁移。
- `darktable/tablepan/legacy/ai`：320 dp、1.3 倍字体、深色，布局表右列可横滑查看，迁移手册和 AI 原文可打开。抽样页面树无 WebView。光标帮助以 JVM 测试为据，未逐章在设备上点击。
- `stageA-nativeguidewrap1224.log`：AI 速查长段落改为自动折行。最终 `apps/ide/build/outputs/apk/debug/native-ide-debug.apk` SHA-256 `8239d6fbf380d41a2f0790ba22595724e21250a0454119557c842d7c4ad90a5a`。覆盖安装后「继续阅读」打开上次已保存的 Legacy 迁移章节，改从 AI 编码参考进入。`wrapped.png` 验证 320 dp 深色大字折行。`aicopy.xml` 只读到前 5000 字符，另在隔离工程 GuidePaste 粘贴并保存，24882 字节与 `docs/ai/NELUA.md` 完全相同。复核最终 APK 的 IDE 资产及三档模板隔离通过，未重跑首包全部交互。

- 初次清单检查报 59 处差异：原 `ide/content` 同时供 Legacy 使用。将六份旧 HTML 和 CSS 原样迁到 `legacy/app/src/main/assets/res/doc/`，逐字节对照旧提交；新版 JSON 放入 `apps/ide/src/main/assets/res/doc/`。`stageA-nativeguideassets1224.log` 新版 10 项及重建通过，APK 摘要与上面折行包完全一致。`stageA-nativeguidelegacy1224.log` Legacy MCP 7 项及 Agent 目录 1 项通过。生成器 6 项、APK 审计测试 15 项、文档清单 1600 项引用通过。未运行 Legacy 整套设备测试。

### B5 单文件重跑实测

2026-12-24，Android 16 x86_64，SwiftShader，2240×3100，420 dpi，1536 MiB，Lite，可信 Java 权限。`D:/NeLuaJ-Test/preview-1218/` 下 `stageA-l6run2001.log` 为 Hybrid 构建，`stageA-l6metrics2018.log` 为补断言后 PhoneBuildTest 10 项通过。Debug SHA-256 `446f4e32ed7d879237cc9cc46c17055d4ed751f7525d27d18f19729daaf0a054`。本地 `l6-1224-200057/data/` 保存环境、输入摘要、逐次日志、界面树、RSS、报告 XML 和 results.csv。[复跑步骤](../../tests/runtime/art/rerun/README.md)按实际分段执行顺序整理；收尾加强了全新模拟器检查和 XML 编码，未从头再跑整套。

31 次成功交互，另有一次预期失败和关测点检查。下表为 ms，扣除信任确认（首次 3320 ms）；快照等子项包含在总时长内。点击列包含自动化取日志及注入等待。编辑到运行 6042–6833 ms 主要含 UI 树读取与切标签，单列。首次与重启 PID 2945 → 3940。

| 输入 | VM 编译/复用 | 编译总计 | 其中 Lua | 到内容帧 | 到点击回调 |
| --- | --- | ---: | ---: | ---: | ---: |
| 首次 / 强停重开 | 3/0 | 323 / 585 | 273 / 468 | 2055 / 2076 | 2251 / 2322 |
| AA1 / AA2 | 0/3 | 6.24 / 0.58 | 0.46 / 0.23 | 592 / 565 | 1006 / 992 |
| 草稿 B / 撤销 A | 1/2 → 0/3 | 24.3 / 16.8 | 14.5 / 10.4 | 859 / 723 | 1273 / 1057 |
| 资源 R2 / 恢复依赖 | 0/3 | 1.99 / 4.67 | 1.15 / 1.15 | 686 / 618 | 1060 / 938 |
| 原生自动选编 A / 热 A / B / 撤销 | 2/0 → 0/2 → 1/1 → 0/2 | 1535 / 83 / 34 / 55 | 543 / 82 / 17 / 54 | 3396 / 1033 / 792 / 704 | 3691 / 1531 / 1240 / 1083 |
| 协程纯 VM 首次 / 热 A | 3/0 → 0/3 | 60 / 0.91 | 55 / 0.62 | 1997 / 522 | 2179 / 890 |
| 协程显式选编 A / 热 A / B / 撤销 | 2/0 → 0/2 → 1/1 → 0/2 | 860 / 12 / 95 / 76 | 207 / 4 / 94 / 74 | 2367 / 499 / 671 / 692 | 2551 / 891 / 1074 / 1055 |

- `B-vm` 编辑器至交接 145 ms，至运行页创建另 60 ms；绑定 11.38、发射 1.19。loader 结束至夹具 ready 264，至内容帧另 332。AA1、AA2、vm5–7 热跑到帧 459–592，Lua 0.18–0.46。设备注入前至设置文字后约 32–44（13 次，10 ms 精度）；后续绘制完成约 160–209（11 次，auto6 和 C-auto-back 的帧结束值无效留空）。初轮没有帧统计，保留空列。运行进程 RSS 单点见 CSV，不代表峰值。
- `marker.lua` 磁盘始终为 1。纯 VM A → B → A 摘要前缀 `811d0b → b20cbe → 811d0b`。仅资源变化读到 R2，代码摘要不变。移走 label.lua 后在编辑器报 `main.lua:5：缺少模块 label`，未交接；恢复后 DONE-A。未直接触发运行进程的缺依赖检查。
- 两档选编报告均仅 `label.lua`，2696 B DEX。草稿 B 改变代码摘要且 D8 命中。改选编目标为 C，自动 / 显式 D8 重新生成 334.64 / 267.71，恢复命中 0.38 / 2.58，摘要 `8a69db → b45e80 → 8a69db`。自动绑定含在 Lua 总计，独立 bind 只计可缓存 VM 路径。工程资源归档校验另计，未含 Android XML 链接、Java 源码、JAR/AAR 或导出。INFO 关闭后只剩夹具日志，点击有效。

### B5 十六标签首次重开

2026-12-24，`D:/NeLuaJ-Test/preview-1218/stageA-b5fullfirst.log`。`structure-run.ps1 b5fullfirst` 串行运行 `:workspace-core:test`（EditorDocuments 17、DraftJournal 5）和 `:native-ide:testDebugUnitTest`（FullDeckRecovery 4、DeckHistory 6、DocumentDeck 15、DocumentContents 6），XML 合计 53 项通过，零失败、零跳过。

[新反例](../../apps/ide/src/test/java/com/nekolaska/ide/FullDeckRecoveryTest.kt) 从独立私有状态副本重开。干净对照恢复 16 项；仅等长外改非当前 `main.lua` 后，该过期干净项被跳过，其余 15 项顺序不变，仍选中 `t12.lua`。手动打开读到外部新文，重启恢复 16 项。外改当前干净项时回退到最后成功恢复项，非当前草稿保留。当前与非当前同名草稿遇原文件外改或删除时均保留正文、基准版本、反向选区及冲突标记，直接保存被拒，另存成功且原文件未被覆盖或重建。私有正文先更新时采用新光标，其他选区不变。

以上为修复前 JVM 对照，不推断历史设备私有正文。

### B5 设备重开与同文草稿

2026-12-24，Android 16 x86_64。`D:/NeLuaJ-Test/preview-1218/auto-aot/stageA-e34ec1a4-51b7-445d-bdca-399d94fd16b9/`，脚本 `auto-aot/b5live.py`、`b5live.ps1`，重跑须换证据目录。真实点击隔离工程 `B5Live` 的 main、fix、input 及 13 个各 13521 字节的填充模块。保留首次重开前工程与私有文件 tar、摘要 JSON、首帧 XML 和截图。

- `rotated/beforeclean/clean`：旋转同进程，冷启换进程，16 项顺序和 `t12.lua` 反选 9 → 7 保持。`beforeexternal/externalsettled/manual/reopened`：等长外改干净 `main.lua` 只跳过该项，补开读到新文，再重启 16 项；改当前干净项回退到最后可恢复项。首次 `external.tar` 传输不全，未操作界面即重取。
- `beforemixed/mixed`：两份真实输入的草稿经过旋转和冷启，顺序、正文、基准版本、磁盘摘要及当前反选 31 → 28 一致。外改当前 `input.lua`、删除非当前 `fix.lua` 后首次重开弹出冲突。拒绝直接保存后分别另存，两份副本与草稿摘要一致，原文件未覆盖、删除路径未重建。另存重启时 ADB 短暂离线，恢复后 `copycheck` 与 `copies` 一致。
- `matchedbefore/matchedafter`：磁盘与草稿一致时冗余草稿被清除，但原导航保存正文摘要，新干净项使用磁盘版本，误丢一个标签。`stageA-b5matching-red.log` 复现。修正 `DocumentDeck.Entry.matchesNavigation`，仅对磁盘版本未命中的干净项补核正文摘要。`stageA-b5matching-green.log`：FullDeckRecovery、DeckHistory、DocumentDeck、DocumentContents、TabOverview、ProjectShelf 共 40 项通过，零跳过。覆盖安装前后 `nextbefore` 不变，`fixed/fixedagain` 连续冷启均 16 项，`main.lua` 反选 33 → 31，改记当前磁盘版本。`different` 仍跳过真正失配的干净项；`lastconflict/lastrejected` 确认冲突保存不改外部文件与私有草稿。对照图 `b5-comparison.png`。Debug SHA-256 `4961b1df466e9d6e81ec776d63dba0425429dd09d2c67f60743ed78b4e504512`。

容量竞争、多窗口和写入中断仍以 JVM 反例为据。本批未验证尚未写入私有状态的最后输入、低内存回收及 ARM64 真机。

### 第二轮界面与操作验收

2026-12-24，接第一轮本地改动。仍用 `D:/NeLuaJ-Test/preview-1218/structure-run.ps1`、真实 `b33deck/libs` 和下节相同的编译、测试、Debug 任务。`stageA-ui25merge.log`：IDE 595、打包 38，均零失败、零跳过。首包菜单过早访问窗口控制器，设备首次打开崩溃；延迟到搜索框挂载后读取，`ui25menu` 补验菜单。布局助手曾越过系统栏，改为挂到编辑器已避让的 `editorFrame`，`ui25frame` 构建后补验布局、查找、标签、菜单与底板共 90 项。最终 Debug SHA-256 `382a072eb3b5bb82ef096ebfbacee8d06f1349d2121c05c0f76ed8e1acbfa94a`。

Android 16 x86_64 分轮实拍：`auto-aot/stageA-f54dd9b2-fc3f-41d0-bc3a-62212ef7771b/`。`view-finalmenu.png` 为一级、圆角按压、二级及布局树筛选；Back 回一级、下滑关闭见 `back`、`swipe`。`view-finalcompact.png` 为 320dp、字体 1.3、深色、关闭动效后的菜单与键盘搜索。`view-wideime.png` 含横屏键盘。`api1/2` 在 555 个 View 匹配项间滚动，`hits/hits2/hitjump` 验证 63 处工程结果及第 4 行第 13 列跳转，`finaloverview` 切换同名布局，`finalfilter` 从 33 个子控件中筛得 Label 29。未逐项实测 Java 成员与资源筛选、所有冲突与归档路径；不据此推断真机帧率。

### 新版 IDE 界面验收

2026-12-24，验收时基于 `bfdd52fd` 的本地修改，随后纳入 UI 与 B5 检查点。此前远端 CI 只覆盖基线。[设计与分批范围](14-ide-product.md#新版-ide-界面改进)。本机证据根 `D:/NeLuaJ-Test/preview-1218/`，设备目录 `auto-aot/stageA-fa58a1e8-3fef-4fcb-86fc-9aef26c36729/`，脚本 `auto-aot/ui24probe.py`、`ui24.ps1`、`ui24strip.py`。只读 Android 16 x86_64、420dpi，使用隔离工程。图像及 XML 留本机。

**实际修改**（省略 `.kt`）：

- 编辑器：`EditorBar`、`EditorTabs`、`EditorContextStrip`、`EditorActions`、`EditorMenu`、`EditorCommands`、`EditorActivity`、`WorkbenchPanel`、`DebugWorkbench`。`EditorProblems` 与 `ProblemRows` 同时处理面板和输出列表。单文件长按标题看总览。原调试栏的标准 Lua 单文件入口移入更多操作。320dp 输出头空间不足时把重跑和复制放到输出操作菜单。
- 列表：首页 `ProjectsActivity`、`ProjectsAdapter`、`HomeNavigation`，文件树 `DocumentPicker`、`DocumentRows`，问题和输出见上。首页 600dp 起使用侧导航，扣除导航后按列宽和字体决定单双列。行位置以已提交列表为准，诊断保留原对象与修订校验。
- 其余：`IdeWindow`、`Views`、`GuideActivity`、`ProjectSettingsActivity`、`ProjectStartForm`、`AndroidApiBrowser`、`SettingsPage`、`SettingsControls`，两模块 `AndroidManifest.xml`，IDE `styles.xml` 和 `ic_more`、`ic_editor_comment`、`ic_resource_copy`、`ic_filter_output`；打包 `PackPage`、`PackColors`、`SigningUi`。`LayoutPanels` 直接复用更新的 `ic_more`。更新 `EditorActionsTest`、`WorkbenchPanelTest`、`ProblemRowsTest` 和[手机工程手册](../manual/phone-project.md)及生成的 `nelua_project.html`。

**构建和测试**：`structure-run.ps1` 内调用 `tools/with-test-temp.ps1`，本地离线、串行。`stageA-ui24first.log` 首轮仅菜单断言漏掉标准 Lua 调试，补齐预期后 `ui24merged` 定向 33 项及打包 38 项通过。`ui24sizes` 的 595 项中 3 项因未提供库而跳过；`ui24final` 直接传含盘符参数被脚本拆开，未执行测试。改用进程环境后 `stageA-ui24deck.log` 成功，XML 确认 IDE 595、打包 38，零失败、零跳过。复现时另起日志名：

```powershell
$env:ORG_GRADLE_PROJECT_neluaDeckLibs='D:/NeLuaJ-Test/preview-1218/b33deck/libs'
pwsh -NoProfile -File D:/NeLuaJ-Test/preview-1218/structure-run.ps1 ui-repeat :native-ide:compileDebugKotlin :pack-ui:compileDebugKotlin :native-ide:testDebugUnitTest :pack-ui:testDebugUnitTest :native-ide:assembleDebug
```

**设备对照**：分批使用同一模拟器。旧包 `beforeedit` / `beforetyping` 与最终 `completed` / `completedtyping`，同一 `PocketNotes24/main.lua`，1080×2340、默认字体。Sora 视图上下界 431–1936 → 210–2088，增加 373px（约 142dp）；软件键盘展开 431–1224 → 210–1313，增加 310px（约 118dp）。画面完整行约 29 → 37、15 → 21。`editor-comparison.png` 按上述两组并排。用可见键盘图，早期 `beforeime` 只有输入法状态，未显示键面。

- `grid`、`finhome`、`scrolled`、`scrolltop`：16 个工程，600dp 双列与侧导航、滚动新建按钮收放；`wideedit`、`wideime`、`selected`：848dp 文件侧栏、键盘与多选。`dupes`、`overview`：`lib/notes.lua`、`src/notes.lua` 及总览；目录测试用带展开状态的节点区分同名目录操作菜单。`dirty`、`clean`：隔离文件首行追加 abc 后菜单保存，脏点消失，磁盘首行读回 `--!neluaabc`。
- `issues`、`find`、`debugclosed`、`plainstart`：按需唤起、调试折叠保留四标签、标准 Lua 启动。`runstart` 保留信任确认；`filtered` 使用返回 table 的错误夹具核验只看错误；`flow` 用 80 次 print 和主动报错验证输出上限和末尾错误。`anchor1/2` 收起再开后 Sample line 60 顶边均为 1578px；`logjump` 回到第 3 行。`pack`、`finishdarkpack` 为打包确认页，未开始签名。
- 修正窄屏快捷文字换行、设置分段裁切及空结果 API 面板高度。`ui24deck` 后发现菜单键盘遮挡，`ui24keyboard` 仅加外层留白导致重复避让；最终 `stageA-ui24sheets.log` 重建 `:native-ide:assembleDebug`，弹窗外层统一消费窗口留白。320dp、字体 1.3 的 `sheetquery` 可直接点查 API，`sheettext` 键盘上方显示 TextView 匹配结果。`light-pages.png` 汇总各轮实拍，`dark-pages.png` 为最终包深色四页。最终 `apps/ide/build/outputs/apk/debug/native-ide-debug.apk` SHA-256 `baceed2ed619f1bc36042d8080dad4d14b6b8f1552ea0de02f8f3c155dee476b`。最后弹窗修订仅重建和设备补验，未重跑整套 JVM。

**边界**：未单独注入刷新忙态点击竞争、持续追加时同步回滚、系统关闭动画和破坏性冲突；未逐页覆盖帮助、签名弹窗与所有屏幕组合。ARM64、低内存真机和独立应用仍按原计划。当时 B5 暂停，后续见[设备重开与同文草稿](#b5-设备重开与同文草稿)。旧设备脚本中「+」、面包屑、常驻调试栏及顶栏保存定位已过时，新回归按标题、总览数量及更多操作定位。

### B5 前的压缩点核对

2026-12-24，文档整理。核对了以下三个文件的 SHA-256，并复查 C1 至 L5 的 16 份构建日志、6 个成功设备目录中的 `device.log` 与窗口 XML。首轮失败按各节保留，不另计通过数。本次没有构建、执行应用测试或复测设备。除 IDE 外，以下路径相对 `D:/NeLuaJ-Test/preview-1218/`。

| 实际文件 | SHA-256 | 证据范围 |
| --- | --- | --- |
| `apps/ide/build/outputs/apk/debug/native-ide-debug.apk` | `c706091877d56dcfd9a19d18b885f31901bb6cecaf7ff9b50a360b9f1679860c` | 最新 L5 第二批 IDE Debug，包含三档空模板和当时的帮助。本轮修订的帮助需下次构建才会进入 APK |
| `auto-aot/l3weight-214017/org.example.iter.apk` | `8bf204b985fc8c7562a8680f3457328b73c168a96991f7d0e2046793eef67f89` | 最近一次已记录的独立工程安装为 [L3](#l3-循环外数值输入)。此后模板构建、DEX 内容检查不替代新工程安装 |
| `third-after/classes.dex` | `afa2a1510e53a701de93fbdb520bb06a01ae3204cd69f02b21826d18b657abb5` | [架构第三批](#jvm-调用计划与发射)八个样本离线转换，仅用于比较字节码 |

**按场景取证。** 下列均为 Android 16 API 36 x86_64 内置纯 VM，各行使用不同构建和当时的夹具，不能合并为同一版本全量验收。旧 [L4 产物对照](#压缩点产物与范围)保留原摘要。

| 场景 | Lite | AndroidX | Material | JVM 定向通过 |
| --- | --- | --- | --- | ---: |
| [C1 返回](#c1-原生页返回) | 键、手势、默认及异常对照 | 键、手势、默认 | 键、手势、默认 | 79 |
| [C1 菜单](#c1-菜单与工具栏) | 工具栏、Activity、手动覆盖 | 工具栏、Activity | 工具栏 | 33 |
| [C1 外部结果](#c1-外部-activity-结果) | 选择、取消、URI 隔离、冲突与标志 | 选择、取消、URI 隔离 | 选择、取消、URI 隔离 | 76 |
| [L4 属性读取](#l4-属性读取与菜单形参) | Activity、菜单项 | 未测 | Activity、菜单项 | 69 |
| [L5 异步组合](#l5-原生异步函数组合) | 逆序、清理、退出 | 未测 | 逆序、清理、退出 | 97 |
| [L5 整组超时](#l5-整组超时与主动取消) | 超时、取消、重启任务 | 超时、取消、重启任务 | 未测 | 64 |

### L5 整组超时与主动取消

2026-12-24，证据根 `D:/NeLuaJ-Test/preview-1218/`。`apps/ide/build/outputs/apk/debug/native-ide-debug.apk` SHA-256 `c706091877d56dcfd9a19d18b885f31901bb6cecaf7ff9b50a360b9f1679860c`。97 项接口契约、35 项 TaskApi 签名与 2 项帮助生成器测试通过，离线帮助已同步。

- `stageA-l5deadline.log` 49 项，`stageA-l5deadlinemerged.log` 22 项，重叠 7 项，按方法去重 64 项通过。GroupDeadlineTest 2、OwnerRequestsTest 15、OwnerAsyncEventTest 34、AsyncApplicationTest 1、NativePageAccessTest 6、HostHintsTest 6。覆盖冷组一次性转移、等待点与回调超时、启动排队计时、嵌套取消、旧回复与超时都在队列时的恢复、销毁丢弃闹钟、子任务自取消、回调前句柄失活、原始错误文本及 68 轮交替成功和失败。
- `l5deadline.ps1`、`auto-aot/l5deadline.py`，设备证据 `auto-aot/l5deadline-0647a03c-1eee-4be8-bbc5-0550e609d6f3/`。Android 16 API 36 x86_64 只读隐藏 AVD，内置纯 VM。Lite 和 AndroidX 的 [ProbeL5](../../tests/runtime/pipeline/ProbeL5/main.lua) 均在 TIMEOUT 后显示 Sibling closed 与 Timeout，START 后于 Done B 时取消，重新启动得到 Done BA 与 Callback AB。继续 PING、启动并退出均通过。首次窗口读取为空后自动重试成功，无 NeLuaScreen 错误、崩溃或 ANR。
- 三档未签名独立模板 DEX 均含 GroupDeadline、launchGroup 和组超时消息，Lite 未混入 AppCompat Toolbar。暂停竞态由 JVM 反例验证，未实测设备深度休眠。没有在 Material、独立应用、ARM64 或 API 26 上做本批交互验收。未验证真实网络时延或阻塞 Java 调用的抢占。

### L5 原生异步函数组合

2026-12-24，`D:/NeLuaJ-Test/preview-1218/`。IDE Debug `apps/ide/build/outputs/apk/debug/native-ide-debug.apk` SHA-256 `448dbd84b0eac4dea7131f0e58adf07b0e964d4fa198969affe2ef7b08ed5944`。97 个 API 契约、35 个 TaskApi 签名与 2 项帮助生成器测试通过，离线帮助同步。

- `stageA-l5gather.log` 首轮编译器 45 项中 3 项失败。旧的协程页快捷请求枚举误测原生专属 page.external，改为按 nativeOnly 分流并另测普通状态未安装两项原生工厂；反例直接取 `Task.gather` 作为值不符合当前应用绑定规则，改在闭包中调用；强制 GC 后结果写入触发空 ownerGlobals，修正组合 userdata 的状态绑定。
- `stageA-l5gatherfix.log` 与 `stageA-l5gathermerged.log` 分次补验，按方法去重 97 项通过：OwnerAsyncEventTest 24、AsyncApplicationTest 19、AsyncIrTest 5、OwnerRequestsTest 15、OwnerLuaPageTest 17、ModernAsyncTest 5、NativePageAccessTest 6、HostHintsTest 6。覆盖逆序、同步和重复回复、组合前校验、嵌套等待、GC、对象身份、零值和尾 nil、叶请求超时、首错与晚到、关页清理、容量拒绝后 500 次同步复用、34 次未捕获失败后继续交互及子任务位置。
- `l5gather.ps1` 和 `auto-aot/l5gather.py`，证据 `auto-aot/l5gather-afc01593-bae7-405a-b63a-05a14cb814b1/`。Android 16 API 36 x86_64 只读隐藏 AVD，内置纯 VM。Lite 与 Material 两档 [ProbeL5](../../tests/runtime/pipeline/ProbeL5/main.lua) 均在等待期间收到 PING，先显示 Done B，再显示 Done BA 与 Results AB。子任务抛错时先显示 Sibling closed，父任务显示 Caught 和 Cleaned；再次点击及等待中退出通过。未见 NeLuaScreen 错误、崩溃或 ANR。
- 三档未签名独立模板 DEX 均含 LuaAsync$Gather 与 OwnerRequests$Group，Lite 未混入 AppCompat Toolbar。未在独立应用、AndroidX、ARM64 或 API 26 上做本批交互验收。设备使用延时模拟等待，不提供真实网络吞吐或并行计算结论。本批当时尚未开放组级超时和主动取消句柄，见[第二批](#l5-整组超时与主动取消)。

### L4 属性读取与菜单形参

2026-12-24，证据根 `D:/NeLuaJ-Test/preview-1218/`。IDE Debug `apps/ide/build/outputs/apk/debug/native-ide-debug.apk` SHA-256 `2f9004b8efaab75a6e3a38617122650a67a61e67f8159735f462a57f0b4a6f6d`。96 项接口契约、2 项离线生成器测试与帮助同步通过。

- `stageA-l4reads.log`：JavaSetterRulesTest 3、JavaGetterTest 2，IDE 首轮 41 项中 3 项失败。读取 syncUi 配置后部分普通 Java 成员缺少 trustedJava 提示；菜单残句的零宽补全词元无法用于严格 AST 解析。`stageA-l4readprobe.log` 验证授权说明修复和完整声明绑定，两个菜单残句问题仍可复现。
- `stageA-l4readmenu.log`、`stageA-l4readmerged.log`：改用原稿或补全恢复后的 NeLua 绑定，按形参的 UTF-16 起点关联，补验点号、冒号、导入投影、重赋、遮蔽、布局、属性读取与源码导航。LibraryCompletionTest 中真实库用例缺少参数而跳过；`stageA-l4readlibs.log` 使用 `b33deck/libs` 单独补验该用例，实际执行通过。按类与方法去重共 69 项通过，含 5 项共享规则与 Runtime、64 项 IDE，未重复统计失败重试。
- `l4read.ps1` 复用 `auto-aot/c1menu.py`，`MENU_CASES` 设为 `toolbar:lite toolbar:material`。证据 `auto-aot/l4read-05d09c53-ec27-42f8-b0d7-8a83eed221d8/`。Android 16 API 36 x86_64 隐藏只读 AVD，内置纯 VM。两档均核对 `activity.intent` 的 action 和 `activity:getIntent():getAction()`、`item.itemId` 和 `item:getItemId()`，完成 NEXT、OPEN、切换、溢出 RESET、导航与系统返回。首次窗口读取为空后自动恢复，日志未见页面错误、崩溃或 ANR。补全与跳转为 JVM 测试；本批没有复测 AndroidX、独立应用、ARM64 或 API 26。

### C1 外部 Activity 结果

2026-12-24，`D:/NeLuaJ-Test/preview-1218/`。IDE Debug `apps/ide/build/outputs/apk/debug/native-ide-debug.apk` SHA-256 `fd60a6159a9ee8196cbf05bd53e3abc48c81337fe55321e7c13c5d18797cfb1a`。离线帮助同步，96 项接口契约（含 34 个 TaskApi 签名）与 2 项生成器测试通过。

- `stageA-c1extcore.log`：ExternalRequestTest 3、OwnerRequestsTest 14、DocumentAccessTest 4、DocumentExportTest 5、PageRequestsTest 27、PageResultsTest 3。`stageA-c1extide.log`：ModernAsyncTest 5、AsyncIrTest 4、NativePageAccessTest 5、HostHintsTest 6。本批共 76 项，无失败、跳过。覆盖真实对象复制、原页令牌、跨状态拒绝、取消与晚到、重复及错码、四类已有请求双向冲突、重建仅保留游标和子页标量、冷请求诊断与原生配置补全。
- `c1external.ps1`、`auto-aot/c1external.py`，证据 `auto-aot/c1external-b22df5b8-0a9e-49c5-a0ae-e2bcf673647d/`。Android 16 API 36 x86_64 只读 AVD，内置纯 VM。[ProbeL4](../../tests/runtime/pipeline/ProbeL4/main.lua) 在 Lite、AndroidX、Material 均通过：Task.launch 启动不存在的目标得到 unavailable；创建请求后改写原 Intent 仍打开系统选择器；取消得到 cancelled，再选择测试文本得到 `External -1 unselected`，外部 URI 未自动登记给 file.read。随后菜单 NEXT 和系统返回可用。Lite 另验 NEW_TASK 返回 arguments；外部请求与 file.pick 冲突时前者可取消、后者 busy。五组通过，设备日志无 NeLuaScreen 错误、崩溃或 ANR。
- 首次在开机后立即推送测试文件被拒绝，第二次脚本把文件不存在的退出码当成失败。改为页面就绪后仅准备一次测试文件，两次均未跑到系统选择器，未改应用代码。旧目录后缀 `9c511a47-cd09-4433-9801-08280f3a748f` 和 `8e93ff48-0506-4ae5-8da0-f5beb8641403`。
- 独立模板三档编译打包与未签名 DEX 核对通过，均含 ExternalRequest、结果包装器与 openExternal；Lite 未混入 AppCompat Toolbar。独立安装、设备重建期间的外部结果、第三方自定义结果码、ARM64 和 API 26 未做本批设备验收。

### C1 菜单与工具栏

2026-12-24，`D:/NeLuaJ-Test/preview-1218/`。IDE Debug `apps/ide/build/outputs/apk/debug/native-ide-debug.apk` SHA-256 `881e2680278242d117df37e393e3de3a89361583a97b1ada7bf72147bec96e70`。离线帮助同步，95 项 API 契约与 2 项生成器测试通过。

- `stageA-c1menucore.log`：OwnerLuaPageTest 17、PageMenuTest 3、PageBackTest 3、ScreenOptionsTest 2。`stageA-c1menuide.log`：ModernIrTest 4、NativePageAccessTest 4。共 33 项，无失败或跳过。覆盖对象身份、错误恢复、重入、暂停、关闭、菜单重建、词法遮蔽、声明参数与草稿补全。和返回批有重叠。
- `c1menu.ps1`、`auto-aot/c1menu.py` 复用 `auto-aot/c1back.py` 的工程准备函数，证据 `auto-aot/c1menu-748b3e20-2c0e-4464-820a-f17ae9249659/`。Android 16 API 36 x86_64 只读 AVD，内置纯 VM。[ProbeL4](../../tests/runtime/pipeline/ProbeL4/main.lua) 改用 screen.show。Lite、AndroidX、Material 三档均验证 NEXT 选 Alpha、OPEN、NEXT 切 Beta、溢出菜单 RESET、导航按钮恢复列表、再次选 Beta 后系统返回、列表上导航退出。Lite 和 AndroidX 隐藏工具栏后，系统菜单键 82 打开 Activity 菜单，选择 NEXT 得到 Selected Alpha；Lite 手动覆盖监听器得到 Manual 101。首次抓取窗口为空，自动化重试后六组通过，日志未见 NeLuaScreen 错误、崩溃或 ANR。
- 三档独立模板构建和未签名 APK 的 DEX 检查通过：均包含 PageMenu 和两条分派入口，只有支持库档位包含 SupportToolbarMenu 与 AppCompat Toolbar。未安装独立应用，未单测 Material 的 Activity 菜单、支持库手动覆盖或其它系统版本。ARM64 由用户验证，API 26 暂停。

### C1 原生页返回

2026-12-24，证据根 `D:/NeLuaJ-Test/preview-1218/`。IDE Debug `apps/ide/build/outputs/apk/debug/native-ide-debug.apk` SHA-256 `dbca0cb9d4d4853a946848b6dc12b292c4057ae8345b58d098a7305c54aaf0b2`，含更新的随包帮助。接口检查 93 项，帮助生成器 2 项通过。

- `stageA-c1owner.log`：OwnerLuaPageTest 14、OwnerRequestsTest 14、PageBackTest 3、PageRequestsTest 24、PageResultsTest 2、OwnerAsyncEventTest 16。`stageA-c1merged.log`：ModernIrTest 3、NativePageAccessTest 3。合计 79 项通过，无跳过。覆盖首值、未注册、异步与错误、重入关闭、预算、启动与暂停、重建与旧注册、等待与晚到回复、子页/文档/权限/导出结果归属、绑定和 IDE 草稿提示。生命周期和请求边界以 JVM 回归为主。
- `c1back.ps1`、`auto-aot/c1back.py`，设备记录 `auto-aot/c1back-552de042-db80-4cd9-965d-0769c10f9592/`。Android 16 API 36 x86_64，只读 AVD，纯 VM，复制 [ProbeL4](../../tests/runtime/pipeline/ProbeL4/main.lua) 切换档位。`device.log` 确认 Lite RunActivity、SupportRunActivity$AndroidX、SupportRunActivity$Material。三档均选 Alpha、OPEN、返回键恢复 `List 1`、选 Beta、左边缘滑动恢复 `List 1`、再次按返回键回编辑器。Lite 对照：移除全局声明后详情直接退出；在回调中再次调用 Activity 返回只恢复一次，下一次抛错记录 `main.lua:53: ProbeBackError` 后回编辑器。首次读取窗口为空，脚本重试成功。未验证取消手势及预测动画。
- 独立模板三档编译与打包通过。在 `apps/runtime-template/build/outputs/apk` 的未签名 APK 中检查 DEX：三档都有 PageBack、hasBackHandler、backPressed；Lite 包含平台 Api33 适配器且不含 AndroidX 返回回调，另两档包含 SupportPageBack 和 AndroidX 回调。仅检查未签名模板，未安装独立工程。API 26 暂停，ARM64 待真机。

### 压缩点产物与范围

2026-12-24，以下是 **C1 之前的压缩点**。IDE 同一路径已被后续构建覆盖。最新文件与历史对照的区别见[当前开发检查点](#当前开发检查点)。除主仓 Debug 外，以下相对路径以 `D:/NeLuaJ-Test/preview-1218/` 为根。

| 产物 | SHA-256 | 可说明的范围 |
| --- | --- | --- |
| `apps/ide/build/outputs/apk/debug/native-ide-debug.apk` | `356d5b7d7e1acf8774ce3c2dad44b8ddb794df9c84f2106269dc507825e2f389` | L4 Lite 内置纯 VM 列表详情；未包含压缩前更新的离线帮助 |
| `auto-aot/l3weight-214017/org.example.iter.apk` | `8bf204b985fc8c7562a8680f3457328b73c168a96991f7d0e2046793eef67f89` | L3 循环外输入独立包，早于架构拆分和 L4，不能代替列表页独立验收 |
| `third-after/classes.dex` | `afa2a1510e53a701de93fbdb520bb06a01ae3204cd69f02b21826d18b657abb5` | 第三批八个编译器样本的离线 D8 对照，无设备运行结论 |

三批架构整理分别为 234、342、181 项 JVM 定向回归，L4 首批为 184 项（含一次桌面测量）。跨批次有重叠。以上为 C1 返回批之前的记录。

### L4 原生列表与动态桥

2026-12-24，`D:/NeLuaJ-Test/preview-1218/`。`stageA-l4bridge.log` 首轮共享契约 2、Runtime 49（含测量）、宿主 18、编译器 27、IDE 82 项。两项首轮失败：原异步测试用空键读取越界触发异常，修复空键访问后改用真实抛错的 getter，仍要求先 catch 再 finally；属性定义测试与生产入口分批编译，首轮取到旧实现。`stageA-l4merged.log` 合稿后补验宿主 4、编译器 1、IDE 14 项。两轮去重 184 项通过，无跳过。

- [IDE 反例](../../apps/ide/src/test/java/com/nekolaska/editor/NativeBridgeInferenceTest.kt)：浮点与十六进制字面量排序、属性和显式调用诊断、字段优先、按唯一匹配跳转 Java 源码、草稿失效、事件参数和同一列表工程的实时及工程提示。[监听器](../../runtime/core/src/test/java/com/nekolaska/runtime/JavaSetterDispatchTest.java) 覆盖含普通重载的事件简写、表、歧义、解绑和迟到调用。[数值转换](../../runtime/core/src/test/java/org/luajvm/bind/FloatingOverloadCostTest.java) 覆盖七类目标、精度、截断与特殊值。
- `l4-bridge-cost.xml`：[NativeBridgeBenchmark](../../runtime/core/src/test/java/org/luajvm/bind/NativeBridgeBenchmark.java)，`NELUA_MEASURE_BRIDGE=1`，桌面 JDK 21 模拟控件，5 轮预热、11 轮采样，各轮 4096 次（绑定解绑 256 对），下列为每次 p50 耗时 ns / 当前线程分配 B。类包装冷查 1365/944（保留进程缓存）、类命中 53/0、接收者命中 59/0、交替 `int` 与 `CharSequence` 选择 423/20、转换 147/24、已备参数调用 115/0、属性写 474/44。VM 构造 1849/188、属性写 1249/134、冒号调用 1077/134、监听器绑定加解绑 15286/1000、回调加属性写 2831/248。各项独立计时，不能相加或外推为 ART 延迟。保留逐次按值选择重载，暂不增设调用点缓存。
- Android 16 API 36 x86_64、Lite、纯 VM。IDE Debug SHA-256 `356d5b7d7e1acf8774ce3c2dad44b8ddb794df9c84f2106269dc507825e2f389`。`l4bridge.ps1`、`auto-aot/l4bridge.py`、`auto-aot/l4-19c594df-89a2-4ae6-bfee-1503a6ceb753/`。启动时窗口树短暂为空，脚本重读成功。[ProbeL4](../../tests/runtime/pipeline/ProbeL4/main.lua) 核对系统字符串资源与文本重载，列表选 Alpha、Beta 后分别显示 `Opened Alpha 1`、`Opened Beta 2`，解绑后再点保持 `Detached 2`，重绑后 `Opened Alpha 3`。模拟器已关闭。未测独立 APK、其他 Runtime、ARM64 或设备性能。当时尚未接入 C1 返回、菜单和外部结果，后续证据见[压缩点核对](#b5-前的压缩点核对)。

### JVM 调用计划与发射

2026-12-24，`D:/NeLuaJ-Test/preview-1218/`。第二批的 `class-compiler.jar` 作为改动前基线。`ThirdFixtures.java`、`third-fixtures.ps1` 和 `third-before/`、`third-after/` 保留八个样本、函数起始行、`javap -p -c -l` 输出及离线 D8 产物。基线准备时将未绑定的 `f` 和当前 Class 不支持的宿主 `print` 换成显式传入函数，前后使用相同最终源码。

- 覆盖受守卫 Java 集合、未知接收者、构造与连续调用、混合数值末参数调用、浮点累加、跨保护区跳转、闭包捕获、泛型循环和异常重抛。八个 Class 逐字节相同，函数行号和反汇编一致，含 16 处异常表、21 处行号表。D8 `--min-api 26` 生成相同的 13392 字节 `classes.dex`，SHA-256 `afa2a1510e53a701de93fbdb520bb06a01ae3204cd69f02b21826d18b657abb5`。此参数仅为离线转换设置，未启动 API 26 设备。
- `stageA-thirdplans.log`：手机 Class 编译器 `builderJar` 构建成功，181 项中 180 项首次通过。新 [JavaDispatchParityTest](../../compiler/vm/src/test/java/com/nekolaska/compiler/JavaDispatchParityTest.java) 对直接 VM 的裸 Java 异常提前读取消息，遗漏宿主 `LuaError.locateUncaught()`。只修正测试，保留异常类型、`mixed.lua:6` 和副作用次数断言；`stageA-thirdlocation.log` 补验该项通过。去重 181 项通过。
- [DirectCallPlanTest](../../compiler/vm/src/test/java/com/nekolaska/compiler/DirectCallPlanTest.java) 固定预算、变体和开放参数，[CleanupFlowTest](../../compiler/vm/src/test/java/com/nekolaska/compiler/CleanupFlowTest.java) 检查词法槽、重复循环与清理深度。沿用 Java 分派、模块内联、自动选编、主线程策略、数值回退、异常行号和清理差分。未重建 IDE/APK、未测 Android 设备或性能，不扩大选编范围。

### 结构化类型与绑定 IR

2026-12-23，`D:/NeLuaJ-Test/preview-1218/`。`stageA-typedbound.log`：语言前端 185 项、编译器 95 项、IDE 47 项通过。随后把分支合并、模块参数、目标槽及导出字段改为直接传递节点。`stageA-typedlink.log`：前端 186 项、编译器 9 项、IDE 31 项通过，新增分支节点复用反例。前两轮去重 328 项。

`stageA-typederasure.log`：`ContainerAnnotationTest` 4 项、`FunctionAnnotationTest` 5 项、`TypeImportAnnotationTest` 3 项、`DirectTupleCallTest` 2 项全部通过。覆盖标注擦除、纯类型导入、UTF-16 映射、尾调用展开、尾 nil 与重绑定。三轮去重 342 项 JVM 测试，无失败或跳过。

- [标注原稿](../../language/frontend/src/test/kotlin/com/nekolaska/language/StructuredTypeTest.kt) 与 [稳定推断](../../language/frontend/src/test/kotlin/com/nekolaska/language/ModernStableTypesTest.kt)：保留拼写、CRLF、非 BMP、嵌套可空、回调参数与返回方向、LuaDoc 冲突、解构与迭代。别名和条件分支复用原节点。`()`、`(nil)`、仅约束首值及开放尾项分开判断。
- [模块链接](../../language/frontend/src/test/kotlin/com/nekolaska/language/StructuredModuleResultsTest.kt) 与 [编辑器](../../apps/ide/src/test/java/com/nekolaska/editor/StructuredTypeConsumerTest.kt)：跨文件容器内的回调按导出身份比较，私有同名保持保守。可空结构与可空容器的成员候选不同，复合返回槽不参与 Java 标量重载打分。
- [绑定事实](../../compiler/vm/src/test/kotlin/com/nekolaska/compiler/BoundTypeFactsTest.kt)：同名遮蔽、捕获、重赋值、分区、默认参数同范围合成节点、十六进制及十进制溢出。合成 `DYNAMIC` 常量无法通过浮点叶函数证明。沿用 `NumericHintTest`、`MixedNumericLeafTest`、整数和浮点累加、循环外输入、自动选编与主线程策略反例。

本批未测设备、D8、APK 或端到端性能。完整跨模块回调签名、泛型和新语法均不在本次范围。

### 前端分析与兼容输出

2026-12-23，证据目录 `D:/NeLuaJ-Test/preview-1218/`。`stageA-frontbaseline.log` 在清理接口拆分期间编译失败，未用作基线。改用上批本地 JAR 和已有测试类运行 `front-cost.ps1 before`，见 `front-cost-before.log`。新增 [CompatibilityBudgetTest](../../compiler/vm/src/test/java/com/nekolaska/compiler/CompatibilityBudgetTest.java) 在旧产物上 5 项中 4 项失败，直接 VM、动态 Class、绑定和兼容编译的错误阶段均复现。

- [CompatibilityProjectionTest](../../language/frontend/src/test/kotlin/com/nekolaska/language/CompatibilityProjectionTest.kt)：`local x: Int? = nil`、`return x ?? 7, nil` 和 `--` 用 CRLF 分隔，原稿 43 字节，展开 126 字节。注释填充至 131060 字节时展开需 131143 字节。旧版丢失语义模型，`prepare/check` 均为 `LIMIT`；新实现能查询 `Int?`，直接 VM 与动态 Class 均返回 `7, nil`。预览单独报告超限，兼容编译返回 `TARGET/LIMIT`。原稿 131073 字节仍为 `FRONTEND/LIMIT`。
- `stageA-frontsplit.log`：前端 175、编译器 29、IDE 28 项通过，无跳过。[ModernLuaDocTest](../../language/frontend/src/test/kotlin/com/nekolaska/language/ModernLuaDocTest.kt) 覆盖同名遮蔽、插值和默认值、长字符串与长注释、CRLF 和非 BMP。另覆盖清理、原文映射、回调残句及工程草稿。
- `stageA-frontedge.log`：收紧清理发射接口后定向补验通过。新增多字节展开恰好 131072 字节及再加一字节的边界，以及 [CompatibilitySnapshotTest](../../apps/ide/src/test/java/com/nekolaska/editor/CompatibilitySnapshotTest.kt) 的近限成员残句、真实快照隔离和补全后类型查询。两轮合计去重 234 项。
- `FrontCost.java`、`front-cost-before.log`、`front-cost-after.log`：同一桌面 JDK 21、分别启动 JVM，单线程只测 `NeLuaSource.analyze`，每份输入预热 200 次后采样 301 次。43 字节 p50 275300 → 183000 ns，当前线程平均分配 16905 → 11602 B；130816 字节 p50 2589300 → 1430300 ns，分配 1742731 → 547353 B。后者两版均能展开，避免把提前失败当作性能对照。单轮数据只代表这两份带标注的短程序，不推断手机端延迟、峰值内存或完整编译收益。未测设备、D8 或 APK。

### L3 循环外数值输入

2026-12-23，`D:/NeLuaJ-Test/preview-1218/`。[实现边界](16-execution.md#循环外数值输入) · [循环外绑定测试](../../compiler/vm/src/test/java/com/nekolaska/compiler/LoopInvariantReductionTest.java) · [ART 对照](../../tests/runtime/art/AOT.md#同源对照)。

- `stageA-l3weight.log` 首轮 78 项中 3 个动态反例被静态参数检查提前拦截。改用变参函数传入未知值，另加带标注局部量初始化只执行一次的反例。`stageA-l3weightcheck.log` 定向 8 项通过。去重共 78 项功能测试与 1 项手动性能对照通过。验证循环头后的守卫、每个绑定一次拆箱、同名遮蔽、只读捕获、可变绑定、分区调用、元方法、浮点索引、整数回绕、调试与取消。
- `l3weight-212049/jvm.xml`，JDK 21，`NELUA_MIXED_BENCH=weight`。每批 20000 项、预热 8 批、交错采样 9 批。带标注 Class 中位 0.089 ms、当前线程分配 0.01 B/项；去标注 Class 为 4.969 ms、207.60 B/项。带标注 / 去标注直接 VM 为 7.572 / 7.593 ms，均为 159.19 B/项。此处只对比同一版有无标注，不单独归因于本批优化。
- Android 16 API 36 x86_64，IDE Debug SHA-256 `38a31cbcf2df76a4f65b60994f23f441e5e4b9077ce4d5630b04990a8d122146`。同一只读模拟器使用 `l3weight-212049/bench.zip` 的 `weight` 模式，独立进程按上批正序、新包正序、新包反序、上批反序运行。上批 `baseline.apk` 为[浮点循环累加](#l3-浮点循环累加)调试包。`{baseline,weight}-{forward,reverse}.log` 中四组均返回浮点 156812.5。下表只比较同一带标注源码的 `TYPED_CLASS`，单位 ns/调用，每次 500 项，不含构建和加载。

| 顺序 | 上批 p50 | 本批 p50 | 上批 p95 | 本批 p95 |
| --- | ---: | ---: | ---: | ---: |
| 正序 | 113405 | 12068 | 767399 | 50821 |
| 反序 | 81211 | 12872 | 429437 | 31703 |

带标注样例 DEX 由 4000 增至 4212 字节，去标注样例维持 3780 字节。本次传参样例两组 p95 都下降；与上一批常量样例不同，不能据此消除该样例反序 p95 的疑问。模拟器数据不代表真机页面收益，自动选编范围未扩张。

- Lite 工程 `auto-aot/l3weight-214017/`，同一个函数经只读别名依次接收 1.25、动态传入的整数 2 和 -0.5。逐次断言 156812.5、13.5、-1.5，IDE 内置 DEX 与独立 APK 均显示 `Score 156824.5`。独立 APK SHA-256 `8bf204b985fc8c7562a8680f3457328b73c168a96991f7d0e2046793eef67f89`，清单中 `iter.lua` 对应 `Chunk_343b40e3d783034f1d87013194af944d_Dynamic`。未测试 ARM64、API 26 或其他底包。

### L3 浮点循环累加

2026-12-23，`D:/NeLuaJ-Test/preview-1218/`。[实现边界](16-execution.md#数值循环累加) · [循环差分](../../compiler/vm/src/test/java/com/nekolaska/compiler/FloatingReductionTest.java) · [ART 探针](../../tests/runtime/art/AOT.md#同源对照)。

- `stageA-l3fold.log` 编译器 63 项（含一次手动性能对照）、运行时 5 项通过，无跳过。核对 `(JD)D` 后直接 `DADD`、普通与复合赋值、局部计算、超出 2⁵³ 的舍入、乘加顺序、整数回绕、负零、空循环、捕获、元方法和重绑定。指令探针和钩子禁用归约；对 8192 项循环在 `NumericFor.advance` 的第二次取消探测停止，清理仅执行一次，未写入最终结果。
- `l3fold-2051/jvm.xml`，桌面 JDK 21，同上批 20000 次计分、预热 8 批、交错采样 9 批。带标注 Class 中位 0.095 ms，当前线程分配 0.01 B/项（含每批固定成本，显示值经过舍入）；未标注 Class 为 3.499 ms、239.60 B/项。上批 `l3mixed-jvm.xml` 带标注 Class 为 0.716 ms、95.60 B/项。两批为独立 JVM，VM 对照也有波动，不把耗时差解释为精确加速比。
- `stageA-l3foldide.log` 生成 IDE Debug，SHA-256 `cae81b097723b075b7ea0421531cf2137c590ca82733e90889a697c885a9dde4`。同一 Android 16 API 36 x86_64 只读模拟器上，使用 `l3art-205051/bench.zip`，依次启动上批包正序、新包正序、新包反序、上批包反序四个独立进程。上批包保存在 `l3fold-2051/baseline.apk`，摘要与[上一批](#l3-混合数值特化)一致。下表取 `l3fold-2051/{baseline,fold}-{forward,reverse}.log` 的 `TYPED_CLASS`，每次调用 500 项，返回浮点 156812.5，单位 ns/调用，不含编译和加载。

| 顺序 | 上批 p50 | 新包 p50 | 上批 p95 | 新包 p95 |
| --- | ---: | ---: | ---: | ---: |
| 正序 | 63608 | 4400 | 1021458 | 31850 |
| 反序 | 35650 | 5208 | 184308 | 444950 |

带标注样例 DEX 从 4048 增至 4244 字节，未标注样例保持 3824 字节。两次 p50 都降低，反序 p95 升至上批的 2.41 倍，各组 VM 耗时也有明显波动。尚不能断言尾延迟或真机整页改善，未扩大自动选编范围。

- 同一设备 Lite 页面用 `total+=score(i,1.25)`，IDE 显式 DEX 与独立 APK 均显示 `Score 156812.5`。证据 `auto-aot/l3fold-211335/`，含 `module.lua`、截图和日志。独立 APK SHA-256 `336770550ec96c529566fb55751feb93297d3de215fea6bc479fe5a50af1c25d`，清单 `iter.lua` 对应 `Chunk_507c3cac163b3edb317448a58b0b1906_Dynamic`。未验证 ARM64、API 26 或其他底包。

### L3 混合数值特化

2026-12-23，`D:/NeLuaJ-Test/preview-1218/`。[执行约定](16-execution.md#函数级-aot-与直接调用) · [混合数值测试](../../compiler/vm/src/test/java/com/nekolaska/compiler/MixedNumericLeafTest.java) · [ART 探针](../../tests/runtime/art/AOT.md#同源对照)。

- `stageA-l3mixed.log` 首编发现表示改为位掩码后残留的旧属性读取，已修正。`stageA-l3numeric.log` 42 项含性能对照，唯一失败为测试假定字符串能自动转数值，源码 VM 实际报算术错误。改为 `pcall` 核对三条路径均报错，补 129 个四参数函数覆盖栈分派上限。`stageA-l3verify.log` 29 项通过并生成 Debug。去重 63 项功能测试和 1 项手动性能对照通过，覆盖参数偏移、分区、守卫失配、元方法、重绑定、开放实参、链式调用、负零、整数溢出与标签。
- 桌面 JDK 21，`NELUA_MIXED_BENCH=1` 启用 [MixedNumericBenchmark](../../compiler/vm/src/test/java/com/nekolaska/compiler/MixedNumericBenchmark.java)，证据 `l3mixed-jvm.xml`。每批 20000 次加权计分，预热 8 批、交错采样 9 批。Class 去标注 / 显式标注中位 2.908 / 0.716 ms，当前线程分配 239.60 / 95.60 B 每次计分；直接 VM 对应 3.471 / 3.460 ms，均为 159.19 B。没有把构建和加载计入循环耗时。
- Android 16 API 36 x86_64 只读模拟器，IDE Debug SHA-256 `9f3a310311884beef390e58df164d314c0c2a6a5875fb2eb6a8906a41e3cabcd`。`l3art-205051/forward.log` 与 `reverse.log` 来自两个独立 ART 进程。使用 APK 的 PhoneBuild 编译、加载并核对导出，入口留 VM，显式 Class 仅选 `logic.lua`。每次调用对 500 项计分，四组均返回浮点 156812.5，DEX 由 3824 增至 4048 字节。下表单位为 ns/调用，p50 / p95。

| 顺序 | VM 去标注 | VM 带标注 | Class 去标注 | Class 带标注 |
| --- | --- | --- | --- | --- |
| 正序 | 658414 / 5498754 | 619358 / 1324334 | 1053743 / 2183891 | 157185 / 809060 |
| 反序 | 1227895 / 2949538 | 954710 / 2283091 | 1530079 / 3408037 | 433557 / 1721603 |

本样例带标注的 Class 相对去标注 Class，p50 耗时比为 1:6.70 和 1:3.53。两次模拟器结果波动明显，未测 ARM64、端到端页面、独立 APK、设备分配量或稳定的构建摊销，不据此扩大默认选编范围。

### 跨文件类型与同步异常处理

2026-12-23，证据根 `D:/NeLuaJ-Test/preview-1218/`。见[类型导入导出](03-language.md#跨文件类型)、[同步 try](16-execution.md#同步-try)与[用户示例](../manual/language.md#跨文件复用结构类型)。

- `stageA-l1import.log` 前端 61 项，`stageA-l1importide.log` IDE 64 项，`stageA-l2try.log` VM/JVM 67 项。补充导出结构的容器身份、回收器根保护、关闭信号、迭代器第四值和 finally 错误行后，`stageA-l12roots.log` 前端 41 项、后端 35 项，`stageA-l12tryide.log` 复核导入相关 IDE 6 项并构建 Debug。去重前端 67、后端 73、IDE 64，共 204 项通过，无跳过。关闭测试注入 `CloseSelf`，不代表异步任务取消时延或长时间内存测试。
- Android 16 API 36 x86_64 Lite，IDE Debug SHA-256 `1be768db73bde9a65a95a770df458b67e6c6542e500f9d028d8483e964163d66`。`auto-aot/l12protected.py` 和 `auto-aot/l12try-202505/`。`cards.lua` 导出 `Row` 后立即抛错，`iter.lua` 只导入类型并使用别名。三轮循环遇到第二项抛出表对象，catch 核对身份后 continue，finally 每轮加 10，defer 每轮加 1。纯 VM、显式 DEX 和独立 APK 均显示 `Score 41`（2 + 6 + 30 + 3）。独立包 SHA-256 `618a94935071e71ea175075359a2c066524b68047612f7c8bfba1c13bb3c00f9`，清单中 `iter.lua` 对应 `Chunk_0a91014ab696487759928cd62921b586_Dynamic`，入口和类型模块留在 VM。
- 首次打开工程前模拟器 System UI 无响应（`failure.png`），选择等待后复用同一设备和工程通过，见 `resume.log`、`dex.png`、`dex-apk.png`、`vm.png`。未验证 ARM64、API 26、其他底包或挂起路径的 JVM 编译。

### 函数签名与同步清理

2026-12-23，证据根 `D:/NeLuaJ-Test/preview-1218/`。见[签名规则](03-language.md#函数签名与返回元组)、[同步 defer](16-execution.md#同步-defer)与[手册示例](../manual/language.md#回调与多返回值)。

- `stageA-l1fn.log` 前端 158 项中，旧跨模块用例发现括号调用缺项被提前升级为硬错误。已限于同文件可确定宽度的调用。`stageA-l12merge.log` 前端复核 53 项、VM/JVM 51 项、编辑器 58 项通过。覆盖精确返回数量、尾 nil、回调参数、类型擦除、源码映射、残句、第二槽成员提示、定义导航、异常替换、第四值和 VM 回退。
- `stageA-l12final.log` 前端 35 项通过；后端 26 项中新增 `repeat` 反例失败。首次诊断探针误用字符串方法，改正后 `stageA-l12order.log` 确认直接 VM 只执行 `T1`。`OP_CLOSE` 调用清理函数可能改写条件寄存器，现由 `VmEmitter` 先分支，再在两条路径分别关闭。`stageA-l12close.log` 36 项通过，源码 VM、直接 VM 与 JVM 均为 `T1T2`。本批去重前端 158、后端 89、编辑器 58，共 305 项分批通过，最后只补验受影响范围。
- Android 16 API 36 x86_64 Lite，IDE Debug SHA-256 `8aed440510d9d4dd5a605cdfa843ea351a2d9ece2f24f6a0d419500dde39e381`。`auto-aot/l12functions.py` 与 `auto-aot/l12-194511/`：计分模块通过回调返回翻倍的分数及 nil，跳过中间项，三轮 `defer` 均加 1。纯 VM、显式 DEX 和独立 APK 都显示 `Score 19`。独立包 SHA-256 `b3aeede2b84a01aee5459640769a2c9890970f9d7fe50d3a488debec25f039f3`，`iter.lua` 对应 `Chunk_8bd4509ff7037b85488c1f4cf2c6b663_Dynamic`。第二项改为 false，运行前提示第 2 个返回值需要 string?、实际 boolean，点按跳转 `iter.lua:2`。首次启动脚本替换路径出错，改为直接复用隐藏启动脚本；窗口树短暂为空后自动重读通过。未覆盖 ARM64、API 26、其他底包和 JVM `try`。

### L1 列表与字典

2026-12-23，`D:/NeLuaJ-Test/preview-1218/`。首轮 `stageA-l1containers.log` 的 `SemanticChecksTest` 发现普通 `table?` 的下标提示被升为编译错误，已将新增强检查限于显式容器契约。`stageA-l1contracts.log` 语言前端 143 项、VM/JVM 定向 18 项通过；`stageA-l1ide.log` 编辑器定向 73 项通过。合稿后由解析结果提供原始类型 token 范围，补字典点号读取后的判空补全。`stageA-l1final.log` 复核受影响的前端 33 项和编辑器 33 项，构建 Debug 成功。去重 234 项 JVM，无失败或跳过。

- 覆盖局部、参数、返回和结构字段，嵌套、可空层级和非空键；`>>`、`>=`、`>>=` 与紧邻等号的注解；64 层边界、CRLF 与 UTF-16 映射。验证空表、构造与赋值冲突、尾调用展开、nil 删除、缺项、循环类型、跨模块基本类型组合及文件局部类型隔离。编辑器覆盖成员残句、未闭合循环、判空、遮蔽、限定名、定义、高亮、Java 重载与数组反例。
- Android 16 API 36 x86_64 Lite，IDE Debug SHA-256 `b00e9414d3d313d33206abcec7e273f84c772c5a44ac82ca4a643b9d408abe7e`。证据 `auto-aot/l1-185355/`，脚本 `auto-aot/l1tables.py`。分别以纯 VM 和显式 JVM 运行相同的 `Row[]` 与 `Map<String,Int>` 计分模块。按标题累加 3 和 5，删除另一项，缺项回退 1，均显示 `Score 9`。显式选编的独立 APK 同样通过，SHA-256 `f234977f75dd912ccda5b590a0987e017514523f6ff86fd17bdab16bbfe0188c`，`modules.list` 中 `iter.lua` 对应 `Chunk_ad260b7ea4168ad006510db4523a3dfb_Dynamic`。首次窗口树短暂为空，重读成功。
- 将第一项 `points` 改为 `false`，运行前报告需要 integer、实际 boolean，点按定位 `iter.lua` 第 10 行（`bad-jump.png`）。`typed.png`、`typed-apk.png` 对应显式选编，`bad.png` 记录错误。未验证 ARM64、API 26 或其他底包。当时未覆盖 LuaDoc 容器、通用泛型、跨文件结构名导入和任意动态写入证明；后续导入见[跨文件类型与同步异常处理](#跨文件类型与同步异常处理)。

### J 收尾与 L1/L2 首批

2026-12-23。本机证据根 `D:/NeLuaJ-Test/preview-1218/`，`stageA-jl1.log`、`stageA-jl2.log` 和 `stageA-jlapp.log`。首轮编译器 71 项中 1 项失败：全局静态 `ipairs` 迭代器绑定到先前的 Globals。改为每个 IPairsFn 持有一个迭代器，保持同一环境内的相等性。IDE 51 项中两项夹具错误：`wrap_content` 前缀误写为 `wrap_p`，读取依赖分析结果未请求 `includeAdvice`。修正后定向补验，增加 4 项迭代用例；两轮去重按套件统计，编译器 75、IDE 51、语言 3、手机构建 14、Java 编译器 7，共 150 项。另有 SDK 桌面对照和运行包必需类审计用例通过。

- **J**：切换底包后，控件通用属性、属性值、Java 局部变量提示和 API 签名按对应配置核验；缺库后旧快照保持独立。Class 单份、累计、DEX 和加载清单超限分别报告。工程类、依赖、R 与 Lambda 辅助类合计 256 个时通过，257 个在 DEX 入缓存前拒绝，恢复原输入后可复用；Lua AOT 不占 Java 清单。没有调整上限。完整平台许可、共享索引及大 SDK 性能仍后置。
- **L1**：[列表推断](03-language.md#列表迭代推断)核对稳定同构元素、结构成员补全、参数类型、遮蔽、改写、异构、逃逸和不安全的列表访问。**L2**：源 VM、直接 VM、动态 Class 对照 `pairs`、`ipairs`、`next`、`__pairs`、短返回补 nil、false 控制值、每轮闭包、continue、break、耗尽、嵌套 return、无效第四值、迭代器/循环体/关闭异常。另核对普通自动选编与原生主线程保留 VM。

设备 Android 16 API 36 x86_64、Lite，复用同一个 Debug APK `5881405fb18d44216ae60af5a6b53ed63cc4a1b558f4214b1a0732fd131c427f`。脚本 `auto-aot/jl.py`，截图、日志及外部测试副本 `auto-aot/jl-182130/`、`auto-aot/jl-182432/`。

1. 协程页面显式选编 `iter.lua`。嵌套遍历、跳过第二项、调用该轮闭包、提前退出并关闭第四值，两端均显示 `Iteration 45`。独立包的 `modules.list` 确认 `iter.lua` 对应 `Chunk_dbe9913938e9f186d3c0c3687615b4b6_Dynamic`，入口仍用 VM。APK SHA-256 `2bcf4836d3dcf0da8ee83d9868fbdff96b618ed7d40981d4777e1beed086fbd2`。
2. 在八题工程外部副本的 `Card.java` 加入状态位。磁盘初值 0，草稿先后改成 z、y，每次都定位到 7:17。脚本首次跳转后误等文件标题，实际显示「第 7 行」，改为检查行号与错误变量后在同一编辑会话继续。草稿改为 1 后内置和独立包均显示 `Fixed` 前缀，翻面、换题通过，打包后磁盘仍为初值。40 类清单，APK SHA-256 `4328023c4f22f5f7cd3b5d318874962bb3d11dd85490d6d4321bce4b891e8b50`。
3. 该设备八题工程首次启动及单文件修正重跑，从自动化查找「运行」到读取目标控件分别约 12.92、8.23 秒，含界面查询、确认和页面启动。`:nelua` 进程 RSS 采样最大值分别 229916 KiB（19 次）及 175332 KiB（14 次）。两次之间有失败运行，单次样本不代表纯编译速度、实际峰值或缓存收益。未覆盖其他 Runtime、ARM64、API 26、挂起迭代器和长期内存。

### Java 平台 P1

2026-12-23，桌面 JVM 结果见[平台实验](25-java-platform.md#实测与取舍)。本机 `D:/NeLuaJ-Test/preview-1218/`：`stageA-p1first.log` 首次发现 View 的 NaN 结构比较误报；`stageA-p1verify.log` 归一化并单独核对位值后通过。`stageA-p1final.log` 三组计时完成，原平台 Java 编译器 19、真实依赖 1、混编 DEX 9 项均通过，无跳过；新增冲突反例选择了已被保留包规则拦截的 `org.json`，验证任务失败。改用默认平台可编译而 SDK 已定义的 `org.apache.http.params.HttpParams`，`stageA-p1collision.log` 定向重跑 `probePlatformVerify` 通过（`deck=true`）。未更换 IDE 平台、构建 APK 或启动设备。实验未代表 SDK 许可通过或完整平台已交付。

### B3.3 八题版与真实依赖

2026-12-23。[组装说明](../../samples/lua-cards/README.md#八题版与第三方依赖)。本机以 `D:/NeLuaJ-Test/preview-1218/` 为根，使用 `lib26/commons-csv-1.10.0.jar` 和 `lib27/circleimageview-3.1.0.aar`，输出 `b33deck/`。两份依赖的完整 SHA-256 由脚本核对。设置 `ORG_GRADLE_PROJECT_neluaDeckLibs` 指向组装后的 `libs`，启用两个真实库测试；`ORG_GRADLE_PROJECT_neluaCheckAndroid` 指向 SDK 37.2 的 android.jar。默认未设置时对应外部输入测试会跳过。

首错 `stageA-b33before.log` 对应 `Deck.java:1:1` 间接缺 `java.io.Reader`，后续还暴露自动关闭所需的 InterruptedException 和 CSVRecord.get 重载所需的 Enum。`auto-aot/b33-172000` 为设备脚本单参数展开错误，未安装 IDE；改为数组后 `b33-172047` 的设备日志确认 D8 拒绝 `CSVFormat$Builder$$ExternalSyntheticLambda0`。将归属检查从 ECJ 输出移至所有冻结 Class 后，混合依赖和无源码 JAR 都通过，保留合成类校验并回传具体冲突原因。

定向 JVM 共 54 项、零跳过：`stageA-b33mixed.log` Java 编译器 19 项含平台链接；`stageA-b33app2.log` DeckLibraries 1、PhoneLibraries 5、ProjectJavaDex 9、ResourceClasses 3；`stageA-b33editor.log` LibraryCompletion 11、LibrarySnapshot 6。包含真实候选、移除 JAR 后失效、缺库/缺 R、重载、AAR 最低 SDK 与权限、库内 Lambda 及两端共用的 D8 校验。测试只读依赖字节，不在编辑进程加载用户类。

Android 16 API 36 x86_64 Lite：`auto-aot/b33-172739/`。Debug APK SHA-256 `56fe81e9edd42453f2f7085654716d929ddae6feece340b7cdd615b9d92c37eb`，平台声明 `b807c16dbc4c48e16f492cd755c70d42eb79084d3bddbd0558d3db109aeb5998`。逐文件核对 8 份输入，IDE 与独立 APK 都翻开前两题、逐题切到第八题，检查最后一题状态，再回第一题。导出包 538314 B，SHA-256 `6729d4243874500826486878fc330ee7c37fead1b78bd2ff930ac389ee0897a5`，40 类含工程辅助类 2、CSV 辅助类 5；`res/raw/cards.txt` 与原题库逐字节一致，无原始 JAR/AAR/Java 文件。包内检出 CSV LICENSE 和 NOTICE，未检出独立的 CircleImageView 许可文本，分发前另核。未测大型 SDK、跨版本升级、其他底包、ARM64 和 API 26；API 档位提示未逐成员核验低版本设备。

### B3.2 Java 8 回调

2026-12-23，复用下节四份输入。B3.1 的 1:1 报错已消除。补齐 `MethodHandles` 后暴露 `LambdaMetafactory` 缺失；SDK 37.2 无该公开类，改用包内编译符号并验证普通工程不可引用。实测 ECJ 临时列表为空时 Class 仍含动态调用，改查最终指令。固定 D8 默认模式探针生成 `Flip$0` 与额外注解类，无来源回调；启用详细名称及 intermediate 后，来源回调与实际描述符对应。见[编译边界](16-execution.md#java-源码接入边界)。

本机 `D:/NeLuaJ-Test/preview-1218/`，各套件取最后一次相关结果，共 46 项 JVM 通过、零跳过。`stageA-b32asm.log`：Java 编译器 17 项含平台签名与错误行列；`stageA-b32app.log`：PhoneBuild 10、ProjectJavaDex 9、ResourceClasses 3，覆盖自动与 VM 选择、嵌套类多处捕获、冒名冲突、删除 Card 后定位 7:9、取消、缓存复用与改回匿名类。`stageA-b32mix.log` 的 DexImageCache 3 项、`stageA-b32trace.log` 的 PageClasses 4 项通过（两次构建的其他失败由后续批次修正）。宿主核对辅助类父加载器冲突及 Lua 导入限制。取消覆盖构建入口与缓存写入前，未单独测设备 D8 中途取消。

Android 16 API 36 x86_64、Lite、原生同步页面。IDE Debug SHA-256 `965d45d31870b0934ecb80f2e41e3517096eff14aa01fbced6f0830c4003e24f`，平台声明 `203a2568ef415761b80c5e9fde59eaefa13b4d4cd382e03f2f80beada4280251`。`auto-aot/b32-165705/` 保存四份输入、截图、日志和 APK。使用 `B32=1` 的 `b31device.ps1`，每份先核对设备源码字节，在 IDE 内点击两次，再内置打包、读清单、安装、显式 MAIN/LAUNCHER 启动并点击两次。首次窗口树为空后自动重读通过。

| Flip 实现 | JVM 测试 DEX | APK 清单（除 Card、Flip 外） | IDE / 独立往返 | APK SHA-256 前 16 位 |
| --- | --- | --- | --- | --- |
| Lambda | 1908 B | `Flip$$ExternalSyntheticLambda0` | 通过 / 通过 | `274ef96a164214b5` |
| 方法引用 | 1896 B | `Flip$$ExternalSyntheticLambda0` | 通过 / 通过 | `5b1e1711bed0fb2c` |
| 默认接口方法 | 2080 B | `Flip$1`、`Flip$Listener` | 通过 / 通过 | `e3aa2a6854fc875b` |
| 匿名内部类 | 1740 B | `Flip$1` | 通过 / 通过 | `c65eee7da027a6b0` |

尚未覆盖 ARM64、API 26、其他 Runtime、预编译依赖单独脱糖、复杂第三方 SDK、跨版本数据保留和所有 Java 8 语法组合。

### B3.1 原生翻卡

2026-12-23。`samples/lua-cards/mixed/phone` 是长期示例，工程外 `variants` 每次只覆盖 `java/cards/Flip.java`。`ProjectJavaMembersTest` 从实际入口截到 `Flip.bi`，四份源码均给出 `bind` 候选，运行快照包含对应草稿与未修改的 `Card.java`。此处核对 Lua 调 Java 的静态候选，不代表 Java 方法体已编译。

输入 SHA-256 前 16 位：`main.lua` 767c24df5045f081、`nelua.json` cb28d0f9de54c779、`Card.java` 041f61a924b4b33d；ECJ f7686c4960cf70c2、D8 ac178289e9a0c88d。JVM 与 B2.5 Debug APK 内的 `nelua-platform.zip` 同为 `3dfbe18e84b205d4a9d266644a3807d790090f0f1f8d20088d2b128f64dfae56`，105 项，含 Button 和 View$OnClickListener，无 `java/lang/invoke/`。Java 源码与目标 1.8，D8 最低 API 26、关闭脱糖。

`ProjectJavaDexTest` 从真实样例读取输入，分别核对 ECJ Class、`PhoneBuild` 自动选编后的 DEX 与 `assets/nelua.classes`。匿名版得到 `cards.Card`、`cards.Flip`、`cards.Flip$1`，默认方法版额外得到 `cards.Flip$Listener`。`PhoneDex.SingleDex` 要求 D8 返回的描述符集合与输入完全一致。

| 写法 | Flip.java SHA-256 前 16 位 | JVM 编译及 DEX | Android 16 内置运行 | 独立 APK |
| --- | --- | --- | --- | --- |
| 匿名内部类 | 81a4ce4abae36d03 | 3 个 Java Class，1740 B DEX | 正反面往返通过 | 安装、启动、往返通过 |
| 默认接口方法 | b812c9e84d00fe25 | 4 个 Java Class，2080 B DEX | 正反面往返通过 | 覆盖安装、启动、往返通过 |
| Lambda | 7a9dc75926a116af | ECJ 缺 MethodHandles，未进入 D8 | 启动失败 1:1 | 未生成 |
| 方法引用 | 6ff77b8c706b188d | ECJ 缺 MethodHandles，未进入 D8 | 启动失败 1:1 | 未生成 |

首轮预期命中 bootstrap 校验，实测更早失败。两份反例的表达式均在第 8 行，JVM 和手机首错均为 `java/cards/Flip.java:1:1: The type java.lang.invoke.MethodHandles cannot be resolved.`。1:1 是当前缺陷，未定位到表达式。B3.2 应将记录现状的失败断言换成相应的正例和精确定位反例。未改变生产编译器或扩大加载范围。

本机 `D:/NeLuaJ-Test/preview-1218/`：`stageA-b31.log` 中 ProjectJavaMembersTest 10 项通过，修订预期后 `stageA-b31final.log` 中 ProjectJavaDexTest 8 项通过，均零跳过。`auto-aot/b31-163547`、`auto-aot/b31-163925` 保存设备输入、截图、窗口树与日志。Android 16 API 36 x86_64、Lite、原生同步页面，复用下节 Debug APK。四份工程分别核对设备文件字节；成功两份由内置打包器导出，读取包内清单与上述类名一致，通过显式 MAIN/LAUNCHER 启动。首次窗口树短暂为空，自动重读后通过。匿名版 APK SHA-256 `b12180efe393605e019d9b90375c7c8f34f93d576ec0493ecf8fe991a9947252`，默认方法版 `79b3ec735adb218daf7e252d39a0c9b1e9da6575cb76b14263496592cfdaa102`。未测 ARM64、API 26、其他 Runtime、升级数据保留或失败变体的打包界面。

### B2.5 调试架构收尾

2026-12-23，`D:/NeLuaJ-Test/preview-1218/stageA-b25.log`：VmDebugger 8、ScriptDebugSession 10、NeLuaRun 13、DebugFrame 5、DebugSessionState 2、DebugSources 6、EditorBreakpoints 4、EditorOutput 14，共 62 项 JVM 通过，零跳过。覆盖标准 Lua 和 NeLua 尾调用越过、同函数尾递归、同名局部换槽、深栈及局部截断、树形编解码、传输预算、重复指令与过期暂停序号、32 轮停止确认后立即重启。Debug SHA-256 `e64eebe11fcd7b924fc21af35bdb27f5ad56ce82ecbe86ca753fcf34dd3650cc`。

同包 Android 16 只读模拟器：`b25.log`、`auto-aot/stageA-8b3a5833-0ff7-46c2-96b5-c20b2de41589/` 中同一次运行依次定位 `Api.java:4` 和 `main.lua:10`，标准 Lua 局部超限显示省略提示。200 项表，发送 30 轮停止及重启，在第 1、10、20、30 轮核对暂停行，继续返回 42。IDE 主进程 PSS 129723 → 133207 KiB。

`b25cycle.log`、`auto-aot/stageA-bde856cc-1877-4576-bb57-0ea83abd83ea/`：跨模块步进、两层字段及循环引用通过，另做 30 轮完整进入、暂停并返回编辑器。第 0、1、10、20、30 轮主进程 PSS 分别为 133711、132593、134466、132195、132077 KiB，Activities 均为 2。仅短时取样，不含隔离进程峰值，未验证小时级泄漏或 ARM64。未重跑全量 IDE 测试或发行矩阵。

### B2.4 步进与变量树

`D:/NeLuaJ-Test/preview-1218/` 下 `stageA-b24.log`：VmDebugger 5、ScriptDebugSession 8、DebugFrame 3、DebugSources 6、EditorBreakpoints 4 项通过。包含超过可见 16 帧的递归步出、跨模块越过时显式断点优先、原始表读取不执行元方法、残缺变量数据拒绝。`b24.log` 和 `auto-aot/stageA-7b55d4af-d55a-42ed-ad3e-d1ac4a765330/`：Android 16 只读模拟器浅色和 540 dpi 深色，入口第 2 行越过到第 3 行，重跑步入 maths.lua，展开两层字段和循环引用，查看调用方再回到执行帧，步出后继续返回 42。

首次窄屏长键换行，改为普通标识符显示字段名，数字、带点及特殊键保留括号。`stageA-b24final.log` 重跑 DebugFrame 4 项通过（两轮共 27 项不同 JVM 用例，零跳过）。最终 Debug APK SHA-256 `46602b52dde3dd53f9709e5c16e6942654d4c459b3a3096489df8f71e298257a`，`b24final.log` 和 `auto-aot/stageA-c116a7f8-f9d3-43b6-b1bc-f45517a7c93c/`：深色窄屏复测步进、nested、label、visible、self 循环引用、收起与返回 42。未实测尾调用、条件断点、监视表达式或原生页面暂停。

### B2.3 编辑器内调试工作台

`D:/NeLuaJ-Test/preview-1218/stageA-b23final.log`：DebugFrame 2、DebugSources 6、EditorBreakpoints 4、EditorOutput 13、WorkbenchPanel 4，共 29 项 JVM 通过，无跳过。Debug SHA-256 `a5328e3ae71e2a7b7d730a01f613147fa3ffaf78ebdf0207fb5b47bbee774ef8`。首版窄屏暂停行号被截断，缩短标题并调整按钮后再验。

Android 16 只读模拟器，`b23final.log` 和 `auto-aot/stageA-44ca1a8e-80a1-423f-a0bb-629233a49d81/`：浅色及 540 dpi 深色，跨模块暂停、Table 预览、切换调用帧、单步至第 5 行并显示 42、拖动栏头 230 px、收起展开、继续返回 42、再次启动与停止均通过。双标签长文档返回后坐标 91:1。`b23stale5.log` 和 `auto-aot/stageA-e17a85d7-6494-4d86-98c2-82cf3468191e/`：改稿后拦截自动启动，手动启动、停止后重设第 2 行、返回再进入命中、暂停中返回。较早的脚本未先展开调试栏或点到第 3 行，修正脚本后沿用同一包。未验证旋转后继续同一 VM 会话，离开前台会停止。

### B2.2 生命周期与输出恢复

`D:/NeLuaJ-Test/preview-1218/stageA-b22life2.log`，Debug SHA-256 `275b1aafcfe78252f8d0c3a996a568ef73e1e9fd75ba4ee388f7ebd129e393d5`。EditorOutput 13、NeLuaRun 13、DocumentDeck 15、EditorBreakpoints 4 共 45 项 JVM 通过，零跳过。覆盖就绪与结束去重、面板离开时记录输出、过滤、旧接收器在重跑及结束后不可回写。

Android 16 只读模拟器，`b22life.log` 和 `auto-aot/stageA-3be4be1d-80b2-4419-ba22-306b0d8cc75e/`：连点运行进入 #1；Material 按钮连点各有一次 DONE1 和 DONE2，横竖屏切换仍显示 Finished2。#2 启动 5 秒等待后退出，#3 重跑并跨过等待期限，未观察到旧输出；触发回调错误，再旋转编辑器，仍显示 #3 且能定位 main.lua:18。自动换行的可执行长行在续行点断点，暂停逻辑第 1 行，继续返回 42。

该轮末项因键盘遮住调试栏中断；首次单独复测未产生非空选区，不计通过。`b22select2.log`、`auto-aot/stageA-dd5e2f73-a0ad-4fd5-a73a-36ad78cf864e/` 的 before/after 截图：两个标签，选中第 91 行 `return selectedName`，调试暂停于第 90 行，停止返回后整段选区和顶部第 72 行位置一致。未测试杀进程恢复，运行输出仅保留在编辑会话内。

### B2.2 原生页面运行观察首批

`D:/NeLuaJ-Test/preview-1218/stageA-b22.log`：PageOutput 6、NeLuaRun 13、EditorOutput 11、RunScope 3 项 JVM 通过，无跳过。Debug APK SHA-256 `ae6b5a52bbfdfcd29aa3ea1ff58ab95185d352851c6794b6e8bec5f92b2bca81`。Android 16 只读 AVD，`b22-ui2.log` 与 `auto-aot/stageA-7203b15d-4243-4f75-bddd-83b9a4742a35/`：空 Context 启动失败提示及定位 `main.lua:2`；Material 页面就绪，点击后 Java 回调异常定位 `Api.java:4`，保留 Lua 调用和等待来源。首次异步跳转脚本点中同名源码，改用「定位源码」后，`b22extra.log` 与 `auto-aot/stageA-865c2874-3588-448e-a541-09f92782d1fb/` 确认等待行 9、错误定位行 10。首次脚本拼接错误未进入应用。

同包补验 B2.1：折叠隐藏行不显示错位断点，展开后切回 main.lua 命中 maths.lua:3，返回保留两个标签；长注释自动换行后续行标记落在逻辑行 1。未验长行实际暂停、非空选区与滚动恢复、旋转和重复点击期间的晚到回调。原生页面不挂起。

### B2.1 编辑器断点与调试快照

`D:/NeLuaJ-Test/preview-1218/stageA-b21.log` 构建成功，EditorBreakpointsTest 4、DebugSourcesTest 6、DebugFrameTest 2 项通过，零跳过。首次设备脚本重复点已展开的调试面板使其收起；修正脚本后复用同一 Debug 包。`b21-ui2.log` 和 `auto-aot/stageA-2d8fbed7-0d26-4422-a8f8-b09f62d424a7/`：Android 16 只读模拟器，编辑器点第 2 行后光标仍在 1:1，暂停、停止、调试页加跨文件断点、返回取消入口断点、命中 maths.lua:3、切回调用帧、继续返回 42、清空再进入均通过。未保存修改后旧断点停用，重设后再次命中。未验证折叠、长行换行、多标签选区及滚动位置恢复。仍为独立暂停页，断点限当前编辑会话。

### B2 脚本调试暂停页

`D:/NeLuaJ-Test/preview-1218/` 下 `stageA-b2-integrated.log`：VM 4、调试会话 7、IDE 8 项 JVM 通过，零跳过。首次窄屏单步后变化项落在屏外，改为置顶、保留类型、行号与源码分列。调整后 `stageA-b2-final.log` 生成 Debug APK，SHA-256 `2e86d049b64f829ca9f2452c11dc7ae04a41c45c09743e7e9cbe859d1e8e775c`。`b2-final-ui.log` 与 `auto-aot/stageA-d9930701-06bb-4f8e-9f48-1f2e0ae3891f/`：Android 16 只读模拟器，浅色和 540 dpi 窄屏深色均完成跨模块断点、调节面板、Table 预览、切换调用帧、单步 41→42、继续返回 42 和清空断点。仍是独立只读快照，未验收编辑器内断点或原生页面暂停。

### B1 运行诊断与错误定位

Android 16 只读模拟器，Material 工程 `OriginB1`，Debug APK SHA-256 `69fdb5cc0ca077411093b5a04afae657ef2a30cf9a54cadbe3404d7373ecbd47`。`D:/NeLuaJ-Test/preview-1218/b1-origin.log`：语言 7、运行时核心 21、异步事件 15、IDE 16，共 59 项 JVM 通过，零跳过。设备日志 `b1-ui.log`、`b1-fix.log`，截图在 `auto-aot/stageA-58086542-ff00-4672-a301-34a28a8428b4/`。

点击事件的 Java 异常定位到 `Api.java:4`，保留 `main.lua:6` 和恢复点 `main.lua:5`；等待后 Lua 错误定位第 10 行，恢复点第 9 行；同步错误第 13 行。点击 Java 错误并返回 Lua，制造未保存的 Java 编译错误，点击 `Api.java:4:7` 定位，改草稿后重跑显示 Fixed，磁盘未写回。运行时仅按快照内匹配的文件和有效行选择 Java 位置；缺少栈信息时保留原诊断。无独立 APK、混淆或完整异步栈验收。

### 阶段 A8 MaterialLive

**B5 接手时复核的原始证据。** 此处 16 个标签的工程名是 `A8Live`。在 `D:/NeLuaJ-Test/preview-1218/auto-aot/stageA-fc8f0b31-4806-4e9a-a4a5-a47dfb73f9e1/` 只读核对窗口 XML，按「切换已打开文件，共 … 个」及当前文件描述记录：

| 历史文件 | 标签数 | 当时显示的文件 |
| --- | ---: | --- |
| `full.xml` | 16 | `t12.lua`，第 1 行第 1 列 |
| `restored.xml` | 15 | `t12.lua`，第 1 行第 1 列 |
| `reopen.xml` | 16 | `main.lua`，第 9 行第 26 列 |
| `restart16.xml`、`done0.xml`、`done1.xml` | 16 | `main.lua`，第 9 行第 26 列 |

`scale/A8Live/` 中 13 份 `t00.lua` 至 `t12.lua` 各 13521 字节。原 `auto-aot/a8rest.py` 的 setup 在第二条导入前插入 CSV 断言；现存工程副本已把两条导入移到断言前。历史脚本和后来的副本不能当作相同输入。新验证从独立副本开始，分开记录语法修正与恢复行为。

本次未重放设备。XML 能证明界面计数与当前路径，无法证明全部路径、私有草稿和外改前后的字节内容。现有 `DocumentDeck.restore` 对指纹失配的干净项执行跳过，与此现象相符。是否有其他因素须按 [B5 对照设计](14-ide-product.md#b5-多标签草稿恢复)核实。

**以下保留当时的实验记录。**

**剩余验收 · A8Live。** 复用下方同一 Debug 包和 Android 16 只读 AVD。证据目录 `D:/NeLuaJ-Test/preview-1218/auto-aot/stageA-fc8f0b31-4806-4e9a-a4a5-a47dfb73f9e1/`。`api-signature.png` 显示工程 `demo.Api` 的 `lookup(int)` 与 `lookupX(boolean)`，浏览器列出 CSVFormat 和 CircleImageView。`repair-preview.png`、`repaired.png`：应用移除 nil 初始化，保存后逐字节读回 `local value -- note` 和下一行 `print(value)`，问题清零。`dot.png`、`stale.png`、`newcandidate.png`：弹窗打开后把磁盘声明 lookup 等长改名为 locate，首次点击仍为 `Api.`，第二次点击插入 `Api.locate()`，随后恢复 Java 文件。

`timings.json` 和 `*.frames`：3 标签下在两行 input.lua 交替输入 `Api.` 和 `Api.l`，各 10 次。取 gfxinfo framestats 中编辑器首个带 InputEventId 的帧 HandleInputStart 到编辑区及候选窗首帧 FrameCompleted，单位 ms，中位数 / 最大值：正常前缀 13.52 / 17.68、99.67 / 109.99；点号残句 24.54 / 30.70、100.59 / 124.65。窗口绘制包含补全等待；DisplayPresentTime 为 0，未包含键盘派发到应用前或实际屏幕呈现，未测中文输入法及满标签延迟。

`full.png`、`restart16.png`：13 个约 13 KiB 注释填充模块加 main、fix、input，16 标签。首次夹具把 CSV 断言放在第二条导入前，前端拒绝；外部修正后重启跳过已改写的 main.lua，恢复 15 个。补开后不改磁盘重启恢复 16 个。加载 Commons CSV 1.10.0 JAR 和 CircleImageView 3.1.0 AAR，实际断言 CSV 默认分隔符，未实例化 AAR 控件。两轮编译报告 29 个 Java 类，点击均返回 Accepted，退出仍为 16 标签。

`restored.mem`、`pss-live.json`、`post0.mem`、`post1.mem`：重启恢复后 IDE PSS 126812 KiB，两次运行期间 80 次采样最高 130319 KiB，退出后 124623、124783 KiB。独立 `:nelua` 进程 RSS 采样最高 239756 KiB，不与 IDE PSS 相加。采样间隔含命令耗时和 350 ms 等待，可能漏掉瞬时峰值；`pss.json` 属于初次夹具错误，已排除。设备日志未见 ANR、FATAL EXCEPTION 或 OutOfMemoryError。此结果不能推断长期泄漏或大型 SDK 成本。

`D:/NeLuaJ-Test/preview-1218/` 下 `stageA-a8-debug.log`、`stageA-a8-ui.log`、`stageA-a8-live.log`。Debug APK SHA-256 `a1598b89583e7f5864ba9dc899a84b4d630b1cf670d6386af7a642f9cf59bb29`。Android 16 API 36 只读 AVD，1536 MiB。基础夹具证据 `auto-aot/stageA-048ee97b-d991-49ee-b74a-c8da52558e80/`，扩展夹具 `auto-aot/stageA-8b533447-cf59-48e9-9fa5-866e81ae8be8/`，入口 `a8live.ps1`。

`Api.lookup(false)` 最初只有 int 重载，未保存修改 Java、撤销、重做后问题数 1→0→1→0，磁盘原文不变。扩展夹具含 81 个 Java 文件，磁盘合计 658777 字节，80 个额外类以注释填充。连续两次点击 Check 均为 Accepted；第二次报告 Java 编译 218 ms、D8 复用 6 ms。`help.png` 核对 `demo.Api`、`lookup(boolean)`、`String`；`main.lua:7:22` 跳至草稿 `Api.java:5:1` 再返回 `7:22`。两次运行退出后 IDE TOTAL PSS 为 124849、130185 KiB，仅为采样点，不能推断峰值或泄漏。未覆盖实际大型 SDK、满标签、查 API、修复与输入端到端延迟。

### 阶段 A 重构验证

2026-12-22 整理。以下均为此前定向 JVM 回归，日志根目录 `D:/NeLuaJ-Test/preview-1218/`。各批范围重叠，不能相加作为全量通过数。压缩前整理文档时未重跑测试。

| 阶段 | 已有证据 | 日志文件（省略 `stageA-` 和 `.log`） |
| --- | --- | --- |
| A7 | IDE 71、Java 编译器 9 项通过，零跳过。局部函数与回调表、混用时放弃推断、显式全限定 List/Map 的 get、Java 草稿变化与通配符回退。快照 128 份合计 1 MiB 往返并分别拒绝数量和字节超限，ECJ 编译 80 份含填充注释的源码。未测手机端 D8 与运行成本 | `a7-integrated` |
| A7 | IDE 66 项通过，无跳过。点击及触摸监听器参数、错误方法名与同名遮蔽、File 数组直接及局部索引、静态元表方法与实例字段共存。仅 JVM 编辑器路径 | `a7-receivers` |
| A7 | 局部工厂返回表的别名、第二返回值、分支新建证据和调用间隔离。首轮语言 43 项通过，随后旧 JDK 路径失效导致 IDE 测试进程启动失败；改用 Microsoft JDK 21.0.13 后 IDE 33 项补验通过，均零跳过 | `a7-factory-alias`、`a7-factory-ide` |
| A7 | 语言 42、IDE 33 项通过。覆盖局部字面量表的链式别名、遮蔽、改写、nil 删除、动态键与闭包失效；验证深层工厂返回表第 80 个字段补全和跨模块字段诊断。首轮发现同级 AST 节点访问顺序与声明顺序不同，改按声明位置归并；同行诊断按内容核对 | `a7-fields2` |
| A6/A7 | IDE 80 项、workspace-core 23 项通过，零跳过。三模块和一个资源文件：冷检查重算 3、重复 0、修改 API 1、再改布局 1、同时撤销 2，每轮遍历清单 2 次并复核 4 个文件。覆盖等长尾字节变化、流式版本边界、16 份输入、超过 8192 词元的第 6 个 Java 类诊断、批量草稿第 9 次写入中断与重启恢复。未测手机耗时和堆峰值 | `a6-a7`、`a7-workspace` |
| A6 | IDE 46 项通过，零跳过。实时与工程入口双向复用同一条 Java 警告；覆盖缺失类新增、草稿撤销、资源值和声明组、包名、迟到发布及超预算不替换。增量资源用例注入 AAR 符号集，真实归档替换成本未测 | `shared-inputs` |
| A6 | IDE 40 项通过。五模块中仅改 Java 方法体重算 0；改签名、加入或移除库、切换 Runtime 各重算 1。另测非当前 Lua 文件随 Java 草稿更新、超过原 32K 缓存阈值的源码复用、并发和磁盘版本复核 | `incremental` |
| A5 | 工程 Java 定义偏移、重载歧义和依赖内部类签名 33 项；符号帮助、API、导航和诊断 39 项，发布前校验另有补验 | `nav-integrated`、`shared-help`、`shared-help-final` |
| A4 | 语言 10、IDE 42 项。Java 草稿改变链式返回类型，旧候选失效；Lua 多返回实参定位到产生值的调用 | `java-calls` |
| A3 | 函数返回表 58 项，局部表写入和分支 59 项；同表赋值右侧读取旧值另验 2 项 | `factory`、`stores`、`stores-copy` |
| A2 | 声明与使用点 41 项、候选收窄 39 项、返回契约 56 项。区分零返回、单个 nil、括号单值和未知尾部，变参另有补验 | `semantic`、`visible`、`returns`、`returns-tail` |
| A1 | 快照与恢复 19 项。`Api.lookup(t.id).sc` 原文分析 1 次、恢复 0 次；末尾点号含缺 `end` 和 Material 回调 `v.` 各原文 1 次、恢复 1 次。后续带类型的局部前缀也为 1 次加 1 次 | `snapshot3`、`semantic` |

A6 的 `ProjectAnalysisTest.changedInputsOnlyInvalidateObservedDeclarationsAndVisibility` 比较 `Facts` 对象身份。五个文件是 `api.lua`、`lib.lua`、`ui.lua`、`pure.lua` 和 `math.lua`。这个结果只说明该夹具中的模块复用；没有统计整个工程的目录扫描、解压、字节校验、峰值内存或手机时延。A1 只统计经过快照的 NeLua 分析。下方 Android 16 记录早于这些重构，A8 仍需联验。

### 阶段 A · 跨标签草稿与单签名调用

2026-12-22，证据根 `D:/NeLuaJ-Test/preview-1218/`。`stageA-device.log` 的 Debug IDE SHA-256 `f2421541635f7b2a0d41f015633cc2ebc62ebba0761d94fe4393b8ea16dbf7e5`，Android 16（API 36）只读 AVD。`stageA-ui.ps1` 和 `auto-aot/stageA.py` 的通过记录在 `auto-aot/stageA-a2ed090f-dda0-44d1-8502-6a8ee68c13d0/`。MaterialLive 的 `Api.lookup(false)` 最初只有 int 签名，问题面板定位 main.lua L7:25。在 Java 标签将 `lookupX(boolean)` 改名为 `lookup(boolean)`，切回 Lua，修改、撤销、重做后问题数依次为 0、1、0。运行点击 Check 后异步回调显示 Accepted，磁盘 Java 源码仍与初始内容逐字节一致。前两次脚本停在旧问题标签和面包屑匹配，调整脚本后复用原包。

随后用 `stageA-single-before.log` 对照运行时和 IDE：单签名 `Boolean.parseBoolean(true)` 可执行但出现静态误报。修正 JavaArguments 对直接调用的字符串、布尔转换后，`stageA-single-after.log` 中 TrustedJavaTest 14、JavaInferenceTest 6、LibraryCompletionTest 7、ProjectJavaMembersTest 6、WorkbenchSuggestionTest 4，合计 37 项实际执行，零失败、零跳过。重载组仍按评分排除不匹配项。上面的设备包早于此修正。剩余：设备补全候选失效、修复前后连续重跑、输入延迟，以及接口代理与动态数组的转换边界。

<a id="analysis-baseline"></a>

### 阶段 A · 同一工程的补全和诊断

2026-12-21，日志目录 `D:/NeLuaJ-Test/preview-1218/`。`stageA-before.log` 复现实时检查漏掉工程 Java 形参错误、API 浏览器沿用旧 Runtime。`stageA-2.log` 和 `stageA-3.log` 记录含类型标注局部函数的 Material 点击参数丢失、未闭合函数中 `Api.lookup(t.id).` 缺候选。裸 `unknown` 是未声明变量；重载对照改用无标注形参。`stageA-1.log` 语言 120 项通过，Gradle 成功后外层临时目录清理遇到 JNA DLL 占用；后续用进程内 Kotlin 编译。`stageA-4.log` 最终 IDE 376 项通过，任务实际执行。两组 XML 均零失败、零错误、零跳过。

- `ModernAnalysisReuseTest`：同一普通或已检查结果连续三轮查字段、绑定、实参，类型分析各一次。残句无真实 AST，恢复样本单独一次。计数范围是单个 Parsed，不含整条 Sora 请求的解析和重试。查询预算和递归保护各自独立。
- `WorkbenchSuggestionTest`：相同 Lua 文本切换未保存 Java 签名，警告出现、消失、再出现，核对 emoji 和 CRLF 后的 UTF-16 位置。`LibraryCompletionTest` 用同一 JAR 对照 API 签名、成员候选、实时检查和工程报告，另用 AAR 验证 Runtime 变化使旧选择失效。工程检查只对当前 Lua 文件应用工程签名，不缓存含依赖的分析结果。仅错误模式保留原有过滤规则。
- `ProjectTemplatesTest`：Material 计时器中加入嵌套表和局部函数，核对异步参数类型、空行候选、残句字段及实参修复后重查。上述 Java 草稿、JAR、Material 三条完整 JVM 用例分别为 83、1356、335 ms，包含夹具与多次查询，未测设备输入延迟。

下一步：在 Android 编辑会话联验其他标签变化后的问题面板、撤销与重跑，记录正常输入与残句的端到端查询成本。未做设备、发行或全编译器验收。Java 单签名绕过评分、接口代理与动态数组的实际转换仍需对照运行时。

### Java 重载与嵌套表推断

2026-12-21，D:/NeLuaJ-Test/preview-1218/infer35b.log，语言 117、编译器 388、IDE 369 项通过（含增量复用）。Java 参数提示、返回对象筛选、重载诊断共用参数证据。验证平台构造器与实例方法、数字和字符串重载返回不同 AAR 对象、未知参数、Java 草稿变化、数值下标与同名字符串键、表写入失效。实时诊断只查允许的平台签名，工程检查额外查当前 Lua 文件的工程依赖，提示不阻止运行。未复测设备。Debug SHA-256 为 `fbd990c35b933ac5adcac72da58ec1d43e5244c4588f17bf306641f7fe15f7bb`。

### 返回值与表字段推断

2026-12-21，D:/NeLuaJ-Test/preview-1218/infer34d.log，语言 117、编译器 388、IDE 365 项通过（含 Gradle 增量复用）。验证多返回值与括号、跨模块传参、稳定别名、只读表函数、解构、分支与判空、异步结果、无标注局部变量补全与运算提示。编辑器对未检查的快照仅在 8192 个词法单元内按需补推断。动态写入、逃逸表和未知调用保留未知。未复测设备。Debug SHA-256 为 `7c563c2277450ac14accc40412eac542f5d5875a421a8ca8dc4ef87df0715265`。

### 同文件函数实参检查

2026-12-21，D:/NeLuaJ-Test/preview-1218/call33b.log，语言 112、编译器 388、IDE 364 项通过。检查类型标注与 LuaDoc 参数、稳定别名、同名遮蔽、闭包写入、默认参数、可空收窄、结构字段和已知返回值。WorkbenchCheck 在仅错误模式下仍报告实参位置，APPLICATION 编译准备在选择后端前拒绝类型已知不匹配的调用。动态方法、Java 重载和无类型契约的参数不在此检查范围内。未重复安装设备。Debug SHA-256 为 `d2a0fe6a0434b81e64dc8d0fa209c2bf9d4ee918f1f6f30b56e1881f3cecd741`。

### 空行变量与函数补全

2026-12-21，scope32c.log，语言 109、IDE 363 项通过。首字母、空行手动请求、局部遮蔽、闭包、函数值和已有括号分别覆盖。仅补全时使用临时调用表达式恢复不完整语句，保存仍取原文。

Android 16 AVD 的 UI 自动化未能通过无障碍节点找到浮窗，原脚本报错。沿用同一设备，通过截图与坐标点选复核，保存后读回 refresh() 和 visibleName，空行点「补全」同时显示两项。证据在 D:/NeLuaJ-Test/preview-1218/auto-aot/bench-2af44147-e1df-4be7-9916-758c56fdebb9。随后修正插入括号后空参数位置应优先显示签名，JVM 回归通过，未重装。最终 Debug SHA-256 为 `47ff96daa2ea41ee6012b2a1d595be5c573a3344cc1b0ec2adfce377367f6153`。

### 点击回调与工程设置

2026-12-21，主仓 Debug，记录在 D:/NeLuaJ-Test/preview-1218 的 editor31c.log、editor31d.log 与 ui31-art.log。运行时宿主 252、IDE 359、打包器 38 项通过。使用实际 Android 计时器模板验证声明、读取、defer、await 后的 Button 参数类型和成员，另测同名遮蔽、重新赋值与草稿失效。SDK 37.2 索引包含 6536 个类名，其中 2228 个含内部类分隔符，设备可见成员受系统版本和运行时范围约束。

Android 16 x86_64 AVD 使用 Demo2836 测试独立设置页、权限过滤、精确和大致位置联选、应用后保存并撤销，以及 View.OnClickListener 的 onClick(View) 查询。设备包 SHA-256 为 `73438865d14fe2b743bf4c5f725de1c0164da36d9d42af5ce0816f08ab2cd0eb`。随后调整英文标题和图标路径提示，更新离线手册，最终 Debug SHA-256 为 `ff25449a4a6a8f4125b9376f6385b6023632265a79a46b27758ad9b691d12958`。未重装文案修订包，未逐项验证实际系统授权，未更新上轮 RC 发行归档。

### 发行收尾与隔离检出

2026-12-21，Windows，JDK 21、SDK 37.2，依赖缓存离线可用。D:/NeLuaJ-Test/preview-1218 下保留 ship30-jvm.log、ship30-full.log、ship30-audit.log、ship30-relink.log。内测目录为 D:/NeLuaJ-Test/NeLua-0.1-Preview-RC-20261221。版本码 1，版本名 native-preview。没有修改发布版本或正式签名。

- [预检](../../tools/runtime-audit/README.md#提交前隔离检出)清点 24 个模块、985 个未跟踪文件，112 项删除均找到可能的替代路径，路径对应不证明实现等价。忽略区有 11 个备份和本机 apksig.jar，不进入源码树。两次通过外置 Git 索引检出得到同一 Git 树 `12637fadd6141c016b6c687204a3ddb222041207`，共 2409 个文件。树 ID 不是提交号。归档中的私钥头标记位于三个拒收敏感文件的测试用例。
- 较早的 ship30 树运行语言与运行时 CI 对应任务，918 项通过。完整树 ship30-full 从空工程输出目录构建 Debug 与 assembleCandidate，八个模块 712 项通过，其中 host-contract 15 项及 runtime-host 251 项与前一组重复。另通过 15 项 APK 审计测试、4 项发行脚本测试与两项手册检查。首次文档检查发现目录链接，已改为 SourcePane 文件并单独复核。
- Debug SHA-256 为 `0c106e032b3fd6eb3e25a6b39028d4d6c09fea788f368ba7f524f6be834ca885`。未签名 Release 为 `ec4a11558636b1726a794b4bb9da146da43a06a8f6402f5a64f40ae9077e7069`。核对了三档嵌入模板、发行清单、8106 个上游 R8 类名及平台通知。来源见 [D8](19-d8-toolchain.md)、[打包器](../../ide/packager/libs/README.md)、[Sora 和平台](22-platform-notices.md)。
- Sora 替换副本已离线重建，用 DEX 类表检查标记仅出现在替换包。内测目录提供源码包及上游资料，源码包包含后续维护文档修订，构建输入与上述完整树相同。
- 本轮不重复安装，运行记录沿用第十三批，独立安装与覆盖沿用第十二批。用户另测 ARM64，实际提交的 Linux CI、正式证书与最终分发材料仍待复核。

### 第十三批 单一 IDE 候选

2026-12-21，Windows 当前工作区，JDK 21、SDK 37.2、Gradle 离线，指定固定 neluaPhoneD8，未额外指定 neluaHybridIde。host-contract 15、phone-build 26、native-ide 356 项全部通过。覆盖非公开父类与桥接重载、第三方控件属性与回调、AAR XML 命名空间、依赖失效、API 检索、配置表单与 JSON。修复可见性转发桥误删继承重载的问题。测试按布局类候选与词法别名分别核对。审计脚本 14 项及离线手册检查通过。

本仓 apps/ide/build/outputs/apk 下 Debug SHA-256 为 `6df85046513785bdb4cbba2cbb2cd7c6d8517c3318c62999df557ed11975ce4b`，assembleCandidate 未签名 Release 为 `a619b8681e6cb695e975a1404a9868faee41a7b2278eeb36779937322de6e770`。候选审计核验上游 D8 归档、映射、8106 个类名、三档模板和发行清单。没有改变正式版本或签名。

证据在 D:/NeLuaJ-Test/preview-1218 的 preview29c.log、ui29-art.log 与 auto-aot/bench-23be329c-c5d6-490a-b575-363be5e57cb4。Android 16 x86_64 只读 AVD，1536 MiB，复用 Demo2836。工程中查到 CircleImageView 的 getBorderWidth 和 setBorderWidth，查看映射，切换仅用 Lua 虚拟机，树编辑修改 versionCode 后保存，回读确认未知字段保留，撤销、格式化、再保存后运行。包含 Java 与第三方库的 Material 页面正常启动，异步按钮和列表点击通过。未重复测独立应用升级，未在设备逐项验证补全弹窗。远程 CI、分发复核和 ARM64 实机仍待完成。

### 第十二批 Preview 候选

2026-12-21，Windows，Gradle JDK 21，SDK 37.2。证据在 D:/NeLuaJ-Test/preview-1218。由 git ls-files 的已跟踪现存文件与未忽略的未跟踪文件生成两个全新源码副本，排除原工程 build、.gradle、local.properties 和签名材料。snapshot-28.list、snapshot-vm-28.list 逐文件记录摘要。两份源码的差异仅为维护文档、审计脚本和工作流，Android 代码和打包输入一致。复用本机已缓存的依赖，离线构建。当前工作未提交，不是远程确定提交的干净检出。

- 混合版 candidate-28，ui28.log。457 个任务执行，workspace-core 89、resource-linker 4、host-contract 14、java-compiler 15、language 109、pack-ui 38、phone-build 26、runtime-host 251、embedded-runner 7、compiler 387、native-ide 340，共 1280 项通过，无跳过。另有 13 项产物审计测试通过。混合 Debug SHA-256 为 `afe9e9c9b4465b11cf4c1e38d193a9c117df0c7bb34937dde26341d7734a42d7`，未签名 Release 为 `f6a56eb50a439f53f26f94396cf7b7e001403eea86f1f18718bf3bbc8034e007`。两者通过三档模板、许可文件和 D8 映射核查。Release 和三个 Runtime 模板通过未签名清单检查。
- VM 版 vm-base-28，ui28vm.log。416 个任务执行，native-ide 340、pack-ui 38、embedded-runner 7 项通过，phone-build 20 项通过、6 项混合工具链测试跳过。VM Debug SHA-256 为 `913f7c86d6cb2e18ec73ee59ef691081e9778c2b2acaff76b22bd61d6350404c`，未签名 Release 为 `1e719d76f34c64fda2b50cac932e73590eb1ae25f18f169568e11dcd83dee5ad`。两者通过三档模板与依赖审计，未携带 D8、ECJ 或混合编译专用声明。三档模板与混合版逐字节相同。
- Android 16 x86_64 只读 AVD，1536 MiB，360 dp，ui28-art.log。安装混合 Debug，复用上批 CircleImageView、Commons CSV、工程 Java、测试 AAR 及 XML。内置根页和子页从 XML 构造 CircleImageView 并断言边框宽度 7 px。Lua 表元表、pcall 与 string.rep 通过，RecyclerView 选中第一行并刷新，异步点击打开子页并带结果返回。调试另一个两模块工程，在 maths.lua 第 4 行暂停，显示调用栈、含 label 的 Table 和局部变量 41，单步看到 42，继续返回 42。
- 同一 IDE 的模拟器实验密钥签署测试应用。独立冷启动与异步返回通过。再加入本机 NDK 28 从自制 C 源构建的双 ABI JNI 测试 AAR，测试应用版本码从 1 升至 2，覆盖安装成功，显式加载 x86_64 库返回 42。两个 APK 均通过独立导出审计，SHA-256 为 `f2290050ba33779d69c7866b67a33982e6a1a6566f945faeea87007708ad2b36` 与 `7bdb8710079b1ffd5ae21c459131a891c5ead753fa299a5d5780db9e357fb7f8`。测试工程 ZIP 另附许可与来源。IDE、Legacy 与正式发行版本号未改。
- ARM64 仅核对二进制与归档，未真机执行。资源重建、释放和过期点击有 JVM 用例，本轮未强杀进程验证恢复。没有 Linux 运行环境，未推送、未触发远程 CI、未核对正式签名升级。公开交付前仍需完成[发行条件](07-preview.md#发布前仍需闭环)。

### 第十一批资源挂载与 Maven

JDK 21，Hybrid IDE。resource-linker 4、host-contract 12、java-compiler 15、language 109、pack-ui 37、phone-build 24、runtime-host 244、embedded-runner 6、compiler 386、native-ide 334，共 1171 项通过，无跳过。IDE Debug SHA-256 为 `7da6fc2f4089eddd079c85da8261d2c79de50b075423bbaa77ed60b474617a00`。三档模板和 IDE 依赖审计、13 项审计测试、离线文档检查通过。CI 新增 resource-linker 测试，未运行远程 CI。

- 从 [Maven Central](https://repo.maven.apache.org/maven2/de/hdodenhof/circleimageview/3.1.0/circleimageview-3.1.0.aar) 获取 CircleImageView 3.1.0，SHA-256 `8e9965b54072ee159074a55df216e17d5a622c94ce915ef311b1a1f32660c7fb`。工程预放该 AAR、Commons CSV 和小型夹具。Android 16 x86_64 只读模拟器，1536 MiB、Material、目标 SDK 36。ECJ 编译 Java 对工程 R.layout.fixture 的访问，Lua 使用显式导入的 R 核对 ID，内置与独立均加载 XML 并断言文字 Native 89。Lua 构造 CircleImageView，写入边框宽度 7 并读回。子页从 R.string 读取同一工程资源后返回。独立包完成实验签名、安装、停止 IDE 后冷启动，SHA-256 `5b692b6468402a3f01da464c97b0179507268dc6d4f23738323ad075172cf78e`。
- 在另一空白工程的「从 Maven 导入」选择 Maven Central，预览上述坐标并确认。校验手机显示的 AAR 摘要与桌面一致，确认 libs 下同时存在 AAR 和锁文件。传递依赖、版本冲突、排除、取消、锁校验和回滚由 JVM 测试覆盖。未在设备验证 Google Maven、多库网络导入、API 30 以下、进程重建或自定义 View 的 XML 反射构造。演示工程 ZIP 另附 CircleImageView 的许可和来源文本。
- 首轮旧清单测试将库声明目标版本视为非法，已更新为检查合法数字和拒绝非数字，应用目标仍由工程决定。Windows 的 LibraryImportTest.changedRootAndWrongCaseDirectoryAreRejected 首轮目录替换断言失败，第二轮未改该用例即通过，仍需排查时间戳回退时的身份判定。日志位于 D:/NeLuaJ-Test/preview-1218/ui27.log、ui27b.log、ui27-art.log。

### 第十批真实库与原生资源

JDK 21，Hybrid IDE。host-contract 10、java-compiler 15、language 109、pack-ui 37、phone-build 21、runtime-host 242、embedded-runner 6、compiler 386、native-ide 319，合计 1145 项通过，无跳过。覆盖本地库方法签名、继承与返回链、缺失类型提示、清单越权拒绝及组件回读，三档模板重新打开二进制布局并核对属性、资源 ID。另测夜间颜色、样式、复数和数组。13 项审计测试通过。

- 测试库为 [Apache Commons CSV 1.10.0](https://repo.maven.apache.org/maven2/org/apache/commons/commons-csv/1.10.0/commons-csv-1.10.0.jar)，SHA-256 `2d06e6a07a636baf777ad8e659256f2119109dde23551c9b80c5422d424b808c`。AAR 为自制夹具，含 Java 类、私有 Activity、清单权限、values、raw 及 assets；未验证依赖 Android R 的大型第三方 AAR。
- Android 16 x86_64 只读模拟器，1536 MiB，目标 36。内置与独立验证 CSVFormat.DEFAULT.getDelimiterString()，工程 Java 调用另两个库返回 89，按钮异步更新与子页回传通过。IDE 实验签名 APK 独立冷启动，按包名查找 layout/fixture，由 LayoutInflater 加载并断言文字 Native 89。APK 包含许可文本和原始资源文件，不含输入库归档。桌面 AAPT2 回读确认 HiddenPage 的 exported 为 false、VIBRATE 及布局、尺寸、颜色、ID 和字符串资源。导出 SHA-256 为 `bceb7092b5fd1a5a03b9034df5bead6c4b0f95cc7031cfbd4f06d728472a7ed9`。
- 设备运行的是首轮 Debug `e5053954948aff07a26743713a06a2c5d4cb65ed6405d9b0067fa05f77d22f06`。首轮审计发现构建时离线文档更新，随资源扩展名校验对齐、低 API 兼容修正和补充测试一并重建。最终 Debug `4ef4d282849770720a3d7ed868de8a497555f829835fd0c227057cef1915994c` 已通过 IDE、三档依赖审计与帮助生成检查，未二次安装。日志在 D:/NeLuaJ-Test/preview-1218/ui26.log、ui26b.log、ui26c.log、ui26-art.log。首次构建的临时目录清理出现警告，未手动删除。
- 仅在独立导出链接 Android 资源。尚未验证手机 Sora 候选点选及 ARM64。没有生成工程 R 类、通用 Manifest Merger、Maven 传递依赖或 JNI。组件检查覆盖类存在性，不验证其实际 Android 基类与构造器。

### 第九批本地依赖与页面回传

JDK 21 离线构建，host-contract 4、java-compiler 15、language 109、pack-ui 32、phone-build 21、runtime-host 240、embedded-runner 6、compiler 386、native-ide 312，共 1125 项通过，无跳过。三档模板和 IDE 的依赖审计、13 项审计测试及手册检查通过。IDE Debug SHA-256 为 `b664d6da3facf5d8713f5bea2ea49d5d2bc530b1afe5614fbcd518cb9de8ff73`。CI 工作流增加 host-contract 测试，未触发远程构建。

- Android 16 x86_64 只读模拟器，1536 MiB，目标 SDK 36。使用自制小型夹具模拟两个本地库。JAR 的 NumberBox 返回 47，AAR 的 ImportedHelper 返回 42，工程 Client.java 调用两库求和。Lua 直接调用两类并断言结果，调用 Client.sum 后在工具栏显示 Linked 89。按钮文字从 AAR 的 values XML 读取。内置和独立均显示 TextInputLayout、辅助文字及 0/40 计数，完成异步点击及子页返回。
- 实验签名 APK 为 6347604 字节，SHA-256 为 `0f6795a792d51e37d5c05070e109910a5b143f93ae60db2f6f9e74dea5a0a921`。检查三类清单、AAR 文本资产内容、无原始 JAR/AAR，停止 IDE 后独立冷启动。日志在 D:/NeLuaJ-Test/preview-1218/ui25.log 和 ui25-art.log。设备工程直接放入 libs，选择器交互、旋转和进程死亡未在设备覆盖。导入校验、配置保存后迟到结果及重复回传由 JVM 测试覆盖。
- 范围限本地受信任的 Java 类与基础资源。未覆盖实际大型库、传递依赖、Android R、组件合并、JNI 和任意 AAR。第三方库分发许可由工程维护者核实。

### 第八批内置宿主与 Android 16

JDK 21，Hybrid IDE。第一轮独立编译 embedded-runner 未对齐支持库，离线模式找不到旧版传递依赖。按独立宿主版本约束修正后，合计 language 109、runtime-host 231、compiler 386、phone-build 19、embedded-runner 6、pack-ui 32、native-ide 300 项通过。后续为预览策略增加 1 项，定向重跑 WindowPaddingTest 8 项通过。最终 Debug SHA-256 为 `8bcb10894eaf08781bb108fc7a6c0af0c3249e8627af5673a8826ef563824528`。IDE 和三档模板审计通过，Lite 1008 类，AndroidX 6502 类，Material 8689 类。13 项审计测试、API 与手册生成检查通过。

- 复用本机模拟器程序，新建 D:/NeLuaJ-Test/neluaj-ui-avd-android16-20261221，Android 16 default x86_64 r02，只读启动，360 dp、1536 MiB。未下载 Android 15。构建日志在 D:/NeLuaJ-Test/preview-1218/ui24*.log。
- 在首轮通过版 IDE 中，两个 Material 工程分别设 targetSdk 35 和 36，edgeToEdge 均为 false。默认 strings.json 与 strings.chat.json 合并，按钮文字取自分片。两份实验签名 APK 均在设备安装，核对系统记录的 targetSdk，停止 IDE 后独立冷启动。可见开关、67% 进度和卡片按钮，异步点击、子页输入框与结果返回通过。目标 35 截图确认软键盘展开，目标 36 仅确认输入焦点。导出 SHA-256 分别为 `de64ca54773f22c4eaff7bb70f6d4db645bf22449557ceb5b45b736cc137d215`、`c70b3d4043ab4a8519bb95ff24462839291fe67555e3c1d58d2bb7d91f5d3369`。
- 对照发现 IDE 自身 target 34 引起系统栏颜色差异。末轮仅修正内置工程窗口模拟，重建并复测目标 36 的 SupportRunActivity$Material。状态栏、三键导航与独立包一致，子页可回传。工程依赖面板显示 15 处来源。未重复导出 APK。Android 15、深色切换、手势导航、旋转恢复和真机未实测。资源合并仅覆盖 NeLua 工程资源表，不支持任意 AAR。

### 第七批页面宿主与工程设置

JDK 21，Hybrid IDE。language 109、runtime-host 223、compiler 386、phone-build 18、embedded-runner 6、pack-ui 32、native-ide 294，共 1068 项通过，无跳过。含三档模板的二进制清单往返、权限与方向篡改拒绝、窗口留白、模板编译和 Sora 提示。补入内置 minSdk 检查后重跑相关 Android 模块，修正状态栏图标后重建 Debug。最终 IDE SHA-256 为 `530e5f99454a324a2f85c72c17fd21ab14f3bb2224b5a1a3025827edc2c9b3fc`。三档依赖审计通过，Lite 1002 类，AndroidX 6496 类，Material 8683 类。另有 13 项审计测试及离线 API 生成检查通过。

- Android 14 x86_64 只读 AVD，360 dp，1536 MiB。首轮新建 Material 表单，填写 Neko 后提交并看到问候。工程设置显示最低 28、目标 35，权限页可筛选已选的 VIBRATE。自动化首轮缺少内置运行辅助函数，并用中文定位英文权限页，已分别修正和补验。
- 首轮独立包的透明状态栏在浅背景上使用白图标。修正后同一 Material 工程内置与独立均为深色图标，工具栏标题变为 Ready，异步点击从 Click 变为 Done。工程请求竖屏、边到边和 VIBRATE。IDE 实验签名后在模拟器独立安装，核对实际 targetSdk 35，停止 IDE 后冷启动，进入子页调出软键盘，点击 Return 向首页交付 Returned。导出 APK SHA-256 为 `edc9c12fc1f4948dd087898bdc1502e0b30cc831dbf0d2e5b58f2cd70d9e9d92`。
- 日志在 D:/NeLuaJ-Test/preview-1218 的 ui23、ui23b、ui23c 构建记录和 ui23c-art.log。未覆盖强制边到边系统、底部输入框滚动、深色模式、配置重建、危险权限实授、ARM64 真机和正式密钥升级。内置运行未切到 AppCompatActivity。

### 第六批模块调试与编辑验证

JDK 21，混合 Debug SHA-256 `e3f87a4fed2c629a74c732d412e4e9820b43d4cf4097172021b70c46889174ee`。汇总 language 109、compiler 386、runtime-host 215、phone-build 18、embedded-runner 6、native-ide 284、app 定向 67 项通过，无跳过。Standard 的 Kotlin、Java 编译通过，未切换默认底包。首轮暴露 Standard 引用了依赖 IDE 的草稿与文件历史代码，现从该源集排除。隔离环境测试分别验证前端拒绝未声明的全局名称及 VM 不提供宿主对象。IDE、三档 Runtime 与 13 项审计测试通过。

- Android 14 x86_64 只读 AVD，360 dp，1536 MiB。在 main.lua 启动 NeLua 调试，命中 maths.lua 第 3 行，显示 n 和 value 为 41、调用方 main.lua 第 2 行，单步至第 4 行后 value 为 42，继续执行返回 42。
- 同屏显示未使用变量与冗余初始化建议。预览并应用移除 nil，保存读回 `local value -- note`。布局助手在 Class 按钮上显示已绑定的 onClick、allCaps 及可添加的长按事件。Material 输入表单新建并运行，提交 Neko 后显示问候语。未使用变量的安全更名、成员插入与撤销、异步恢复错误链、三档模板覆盖由 JVM 测试验证。
- 模块调试只执行源码快照，未开放 Android 页面暂停、异步单步或 Java 调试。模拟器英文系统下共享诊断动作仍有英文标签。未验收真机、旋转恢复和本轮独立 APK。未使用正式密钥。
- 本地证据在 `D:/NeLuaJ-Test/preview-1218/` 的 ui22.log、ui22b.log、ui22-art.log 和 auto-aot/bench-b346029d-f4c9-4712-9bb7-ec7ed5f2e1a9。前两份构建日志合并看，第二次重跑隔离调试测试和 Standard 编译。

### 第五批类布局与 Material 独立运行

JDK 21，Android 14 x86_64 只读 AVD，360 dp，1536 MiB。混合 Debug 首轮 `bf630e4dd9b19c8d68bf69f501a399ad09a7078c8f65203a7035e52f335fcc1f`。native-ide 271、runtime-host 212、编译器定向 17、phone-build 18、embedded-runner 4 项通过。含 Lite 与 AndroidX 档位拒绝、三档模板编译、原字符串布局、别名和事件占位、MaterialButton 成员候选与工程草稿失效。设备新建 Material 计数器，点击 +1 显示 1。进入布局助手查看 LinearLayout，选择 MaterialButton 并确认属性面板显示真实类和 ID。

补充重名导入反例并再生离线手册后，最终 Debug SHA-256 `19ea023740a5e54454cd4430970dff71a9b24b6fb2998b0a1b1e7ea7ebec4c2a`。native-ide 271 项复跑通过。IDE 和三档 Runtime 审计通过，13 项审计测试通过。

第二份工程 Demo21 使用 MaterialCardView、别名导入的 MaterialButton、radius、cornerRadius、allCaps 和内联 async onClick。IDE 运行及独立包都在点击 Click 后等待 150 ms，恢复到 Done。仅在授权的只读模拟器使用实验签名，APK 6,339,091 字节，SHA-256 `ba58b8f43f9c3736e3eaa471cf7a246ba2fbcc1f670729515dcd91eee7b2d8eb`。打包结果页需下滑查看安装操作。检查产物含 res/layout/main.luac，再通过 ADB 安装，强停 IDE 后冷启动。没有使用正式密钥，未验证任意自定义控件、Sora 真机交互、旋转、暗色切换或 ARM64。

日志在 `D:/NeLuaJ-Test/preview-1218/` 下 ui21、ui21b 及对应的 -art.log。截图和工程在 auto-aot/bench-328e11ee-7db4-4cbd-8cbe-404504ce5a8f 和 auto-aot/bench-dccff0dc-85e5-47a9-8b05-02ffa03959c8。

共享模板另跑 app 的 NeLuaTemplateTest 与 NeLuaProjectTest.defaultLayoutIsPreviewableAndIncludedInPhoneSnapshot 共 6 项，通过。日志 ui21legacy.log。仅检查共享模板与工程快照，未更改 Legacy 运行入口。

### 全屏新建、模板预览和原生页面

2026-12-21，JDK 21。首轮混合 Debug `781d2f89b0ec0b347fe78d34fc001467dcce942e74727666d8e3d6daf8932591`，Android 14 x86_64 只读 AVD，360 dp。查看新建页、问题面板和更多操作。横向选择模板，新建并在 IDE 内运行，计数加一、表单提交 Neko 后清空、首页传参和详情确认返回通过。日志位于 `D:/NeLuaJ-Test/preview-1218/` 的 ui20.log、ui20-art.log，截图在 auto-aot/bench-f59bb973-04d0-46ec-a85b-16423748c4c1。

创建按钮图文对齐并同步手册后，最终 Debug `e1688292586fc16ebd7ec80b6fc0a7d2099554c4689ae6652f47b4733785df78`，见 ui20b.log。native-ide 260 项通过，含全部五个模板的布局解析、原生入口与手机 Bundle 编译。13 项审计测试、IDE 与三档模板及离线手册检查通过。未重复安装最终包，未测独立导出、ARM64、简洁起步与计时器的设备运行。

### 工程入口、配置、命令和快速修复

2026-12-21，JDK 21，Android 14 x86_64 只读 AVD，360 dp。首轮混合 Debug `e6d026b39f679ccacec2f660044d625c26b5a5b1cfdbfbea1dc2111f8db61da7`，runtime-host 205、native-ide 260 项通过。实测选择简洁起步、打开更多操作、在工程设置中输入非法包名、原位纠错、写回草稿并保存到磁盘、从系统选择器导入 ZIP。英文系统下共享工程设置使用英文资源，校验器消息仍为中文。

首轮修复样例使用了 Legacy 的冗余 nil 初始化，新前端未产生该建议。未使用局部变量仅提示。改用拼写错误，确认预览、应用、保存后读回正确标识符且保留行尾注释。日志位于 `D:/NeLuaJ-Test/preview-1218/`，见 ui19.log、ui19-art.log、ui19retry.log、ui19typo.log。

调整导入操作排布、统一描边输入框并增加问题与修复预览高度后，最终混合 Debug SHA-256 `48c459f0fe078e9a6f2cf84700f44a2e0446010e4ace76971e4ddb9ffadc5555`。native-ide 260 项通过，IDE 与三档模板核验通过。复测新建、ZIP 导入、问题行修复 usernmae 为 username 并保存通过，未重复测配置、未测撤销点击和 ARM64。见 ui19b.log、ui19b-art.log 和 auto-aot/bench-99cd2b36-2a84-4cee-bf5c-a9490c978042。

### 窄屏文件抽屉、查找替换与属性编辑

2026-12-21，JDK 21，混合 Debug SHA-256 `b5797e9b0745664cafdc2e6bf617d0d675ede6996e5828b1165ef8b774b57861`。native-ide 257 项通过，含表单高度与列表拖动偏好隔离。

Android 14 x86_64 只读 AVD，1080 × 2340，480 dpi。查找 show 命中两处，折叠再展开保留替换文字，批量替换为 launch 后保存并读回两处。进入及退出多选、展开 res/layout、打开嵌套 main.lua，编辑标题并核对应用前磁盘不变、保存后更新。日志在 `D:/NeLuaJ-Test/preview-1218/` 的 ui18.log 和 ui18-art.log，截图在 auto-aot/bench-3a8830f4-321a-4464-b563-7f789f78c6c6。

同包补测软键盘。首次脚本启动停留在桌面，同一模拟器重开后确认输入法可见，替换三行均完整显示，仍能看到五行代码。见 ui18ime-retry.log 和 auto-aot/bench-9af535d6-7fa5-4331-8b2e-5486dcb64689/ime.png。

### 第四批 Material 控件与界面文案

2026-12-21，JDK 21，混合 Debug SHA-256 `9880f59521b7c2ece3001cf30466cffa6b0d201f0d43638302d9caa391b4f680`。phone-build 18、runtime-host 205、embedded-runner 4、pack-ui 29、native-ide 256 项测试均通过，无跳过。13 项审计测试及 IDE 与三档模板核验通过。

Android 14 x86_64 只读 AVD 验证换色和深浅切换、工作台四栏、文件树、布局助手编辑前后磁盘内容、打包确认页。手册搜索首次脚本点到同名输入框，改点搜索结果后打开 Task.background 并关闭通过。未实打用户包，未测 ARM64。证据在 `D:/NeLuaJ-Test/preview-1218/` 的 ui17b.log、ui17-art.log、ui17-retry.log 和 auto-aot/bench-e232b2a7-fb46-4154-9a6e-9f20acfeb798。

### 第四批手机界面

2026-12-21，JDK 21，Android 14 x86_64 只读 AVD，1536 MiB。混合 Debug 最终 SHA-256 `e7f9851f5f3a755786a216b24725e94325971444b3bf903c9b93f9af5f619aad`。native-ide 253、pack-ui 29 项 JVM 测试通过，未跳过。13 项审计测试、IDE 与三档模板核验、文档生成器及清单通过。

- 初版 `e89c35722ea7768f57661a6788a3d07e5e524f75d1e78e3aefd83412c70003b5`。从系统主题切换深色、青碧、浅色、湖蓝。工作台依次打开问题、查找、输出和调试；布局助手改文字并在应用前核对磁盘未变，应用后保存再读回。打包页接收湖蓝色并显示工程与构建阶段。随后调整查找输入工具栏、布局面板选中样式和字段宽度。
- 最终包在深色青碧下拖动工作台面板并输入查找，源码符号栏已让出空间。布局助手从控件树选择 title，切换日间预览后 IDE 维持深色。文本从 Serendipity 改为 Updated，撤销后再次修改、应用并保存通过。打包页在独立进程沿用同一主题，检查至「等待确认」。阶段归组、计时和取消走单测，未在设备生成或签署用户 APK。未覆盖旋转恢复、进程回收、极窄屏及 ARM64。
- 本地证据在 `D:/NeLuaJ-Test/preview-1218/`，构建和设备日志前缀 ui16、ui16b，截图目录分别为 auto-aot/bench-028da3a5-0eb4-4552-97eb-c4dd1a5990ae 和 auto-aot/bench-c49d3e09-5126-4cd1-b888-d957411a6075。

### 隔离脚本调试与工程工具

2026-12-21，JDK 21，Android 14 x86_64 只读 AVD，1536 MiB。首轮混合 Debug SHA-256 `db412179efda4efc1f08a09d4f9843b5f5a18fa198251346a79b2555b0c7133e`。证据在 `D:/NeLuaJ-Test/preview-1218/` 的 ide15.log、ide15-art.log、auto-aot/bench-5bc46494-c71f-4bdc-9444-f5a44f2a1b75。

- 在未保存到其他位置的单文件快照上，隔离进程断于第 2 行，局部 x 为 40，单步至第 3 行变为 42，继续后输出及返回均为 42。再次启动并停止。使用标准 Lua 文本编译器，非页面入口或直接字节码调试。
- 在临时工程浏览日夜颜色、尺寸和文本，按值搜索 Hello 跳至 strings.json。导出键 load 改为 fetch，预览定义与调用，应用后未改磁盘，全部保存后核对两文件。唯一候选 Button 无需选择，保存后核对导入。首次脚本用焦点窗口的无障碍树找非焦点帮助浮窗失败。截图 failure-popup.png 可见两个签名，左移光标后 moved.png 已关闭浮窗。

最终混合 Debug SHA-256 `7824869f19b53db51a3e5dca96ef44d8fda8e5dd0344650b4a2e6449ac1b9d17`。runtime-host 205、embedded-runner 4、native-ide 244 项测试通过，无跳过。13 项审计测试和 IDE、Lite、AndroidX、Material 模板核验通过，独立模板禁止包含调试器。79 条 API、33 个 TaskApi 与 6 个 ViewMethod 签名检查及生成器、文档清单通过。

最终包复测隔离调试、两文件重命名与保存。截图核对语法着色、当前行与断点、分色差异和底栏上方的撤销提示。非焦点帮助显示两种签名，光标从 1:10 移至 1:9 后关闭。见 ide15b.log、ide15b-art.log 和 auto-aot/bench-fa600b8f-57d2-4066-9fd2-560175e511c4。未覆盖 ARM64、独立应用安装和远端 CI。

### 工程编辑与接口契约

2026-12-21，Android 14 x86_64 只读 AVD，1536 MiB。测试仅使用独立临时工程。首轮混合 Debug SHA-256 `1455359a0897df6d91d6512876759dcb6dc189a98847d2fc7e3565822899d668`。证据在 `D:/NeLuaJ-Test/preview-1218/` 的 ide14.log、ide14-art.log、auto-aot/bench-cc903a43-d9f0-45c7-9896-a9ed5ddd8140。

- 搜索 Task.background 并打开契约。光标处选择 android.widget.Button 导入并保存，对比旧版、恢复到缓冲，先验证磁盘未变，再保存并核对原文。两文件静态 require 重定向通过预览、应用到草稿与整体撤销，核对原文件。Lite 切至 Material，配置仅在保存后写入磁盘。布局助手搜索 text，候选从 Hello 改为 World，预览时磁盘仍为原文。
- 范围限内置 Runtime，未测试下载、合并第三方库。重构只涉及指向现有模块的静态引用。接口清单核对结构、来源符号和任务签名，不代表执行了所有示例。未搭建 MCP 服务，未测真机、独立发布包或远端 CI。

最终混合 Debug SHA-256 `01a2292c0564970c70e777538ee33a25ec204cdae2986c3a60bf78ac18ada420`。单条 JSON 复制动作已移到原生阅读器，静态资产不再包含无效操作链接。收紧依赖窗口的提示与按钮布局。通过 native-ide 234 项 JVM 测试、13 项审计测试、IDE 与三档模板核验、46 条契约及 33 个 TaskApi 签名检查、2 项生成器测试和文档清单。复测搜索、单条复制并粘贴检查 JSON 头与语言字段、切换 Material 草稿及保存。见 ide14b.log、ide14b-art.log、auto-aot/bench-6d5687a3-d815-4e58-8763-8d41a13d31b8。

### 开发者中心与光标帮助

2026-12-21，JDK 21 混合 Debug SHA-256 `1f329c954e95d24daf15af8898901f8981687be87a7e70673907a50e208bb812`。混合配置 native-ide 218、phone-build 18 项 JVM 测试通过，无跳过。纯 VM 配置另跑 phone-build，14 项通过，跳过 4 项 Java 和 D8 测试，见 ide13vm.log。生成器 2 项测试、资产一致性、文档清单、13 项审计测试、IDE 与三档内嵌模板核验通过。

- Android 14 x86_64 只读 AVD，1536 MiB。浅色搜索 loadlayout、按手册筛选、打开原生页面入口、切目录、返回和续读通过。编辑器从更多菜单查询 table.insert，显示两种签名并进入手册结果。首次脚本点到屏外复制链接，未作复制证据。深色复测改为点可见示例，粘贴至搜索框检查 Column 和 padding。单测另核对保留缩进、特殊字符与原文转义。
- 本地证据在 `D:/NeLuaJ-Test/preview-1218/` 的 ide13b.log、ide13-art.log、copy13-art.log 与 auto-aot/bench-3eb296ac-21e2-4751-a3af-51591f9d5471、auto-aot/bench-7e9c5b5a-b882-47a1-8715-0e317349444b。报告按编译产物统计，未改变选编，未重测推理加速比。本轮不覆盖 ARM64、独立应用安装及远端 CI。

### 数值循环、布局挂载与编辑器

2026-12-21，JDK 21 混合 Debug SHA-256 `928403b652561c8ad4bd45800c0eee9416b473367e5792ceba81e2bb10e0d810`。compiler 383、runtime-core 53、phone-build 18、runtime-host 202、native-ide 214，共 870 项通过，无跳过。基线为下节的 b94d2bea。证据在 `D:/NeLuaJ-Test/preview-1218/` 下的 opt12、opt12b 构建日志、同名 ps1 与 -art.log。仅 Android 14 x86_64 只读 AVD，1536 MiB。未测 ARM64 和独立发行包。

- 布局与参考页使用首轮包 `40445103ef03fe7ddd536aa548ad5b0b07ac0d04d34302b7cdf4183c276c85cd`。全 VM 加载 lua-releases 布局并增加 24 个文本控件，先旧后新各 5 次，含冷启动样本。只计时 `loadlayout(spec, views)`，不含构表、setContentView 或首帧。合并索引、减少临时对象并在挂载时着色后，中位数 39.92 → 33.99 ms，范围 30.22–79.41 / 24.27–49.70 ms。可见树与点击行为一致，波动较大，不能据此承诺稳定加速。手册搜索 loadlayout、打开章节、跨页恢复与返回清空通过。

- 首轮手写识别 AUTO 反序从 2.393 变为 3.687 ms。将矩阵与向量的逐项读取分开、右矩阵外表检查移出循环后，用最终包重新做旧→新、新→旧对照。999 项 Class 求和 p50 正序 50.28 → 11.17 µs、反序 108.43 → 4.26 µs，点积 75.90 → 7.45 / 138.21 → 5.71 µs，平方和 77.32 → 7.30 / 149.09 → 6.27 µs。
- 手写工程 9976 权重，13 组合成输入，每种方式预热 13 次、计时 39 次。AUTO 正反序 p50 分别 3.816 → 2.378 / 3.795 → 1.868 ms，p95 为 7.643 → 5.322 / 6.095 → 5.050 ms。VM 的 p50 也从 51.813 → 42.094 / 56.471 → 45.464 ms，存在系统漂移，不能把差值全部归于代码。inference10/verify12.py 对照 1040 项分数最大误差 0。只计推理，不含编译和 UI。
- 首轮脚本误点路径栏打开了文件抽屉。修正坐标后在最终包打开 4 个文件，换行产生未保存修改，通过标签列表切回 main.lua，关闭 three.lua 时选择保留草稿，核对磁盘原文不变。见 auto-aot/bench-e3432c06-6768-4ddc-b26a-4c573c207784。13 项审计测试及 IDE、三档模板内容核验通过。

### AOT 矩阵、布局与首页

混合 Debug SHA-256 `b94d2bea418ecef955e6c717c6570748bfc0fa165f940508457902332072d6cf`。JDK 21，compiler 381、runtime-core 52、phone-build 18、runtime-host 200、native-ide 210，共 861 项通过，无跳过。13 项 Python 审计测试、IDE 与三档模板内容核验通过。证据位于 `D:/NeLuaJ-Test/preview-1218/` 的 opt11.log、opt11.ps1、opt11-art.log 及 auto-aot/bench-a42ad4af-7181-4349-8629-74fbfe9f2b68。Android 14 x86_64 只读 AVD，1536 MiB，未测 ARM64、签名发行版或独立安装。

沿用下节 9976 权重、13 个固定输入和上一批混合 Debug。此次使用普通协程页策略下的自动选编，未强制选取任何模块。两版四个独立 ART 进程都确认逻辑模块进入 Class，实际预测函数由本次 DEX 加载器提供。正序旧→新、反序新→旧，每个进程各预热 13 次、计时 39 次，VM 与 AUTO 交替。inference10/verify11.py 检查 1040 个分数与独立参考，最大绝对误差 0。

| 预测函数耗时 | p50 正序 / 反序，ms | p95 正序 / 反序，ms |
| --- | --- | --- |
| 上批 VM | 75.175 / 61.323 | 111.372 / 75.260 |
| 上批 AUTO | 35.601 / 33.135 | 55.413 / 43.837 |
| 本批 VM | 69.562 / 70.794 | 88.083 / 90.412 |
| 本批 AUTO | 4.334 / 4.520 | 10.654 / 11.964 |

相对同轮旧 AUTO 的速度为 8.21 / 7.33 倍，同进程相对 VM 为 16.05 / 15.66 倍。新 AUTO 构建 832 / 856 ms，旧 AUTO 为 784 / 808 ms。收益限定为此稠密矩阵前向推理，未计模型准备、界面及图像处理，没有测识别准确率。该工程不用于证明跨模块内联或 Java API 加速幅度。

使用 Lua 版本查询工程的 [main 布局](../../samples/lua-releases/phone/res/layout/main.lua)。ART 独立状态各 21 次，首次 require 中位数 VM 186 / 188 μs、Class 137 / 144 μs，缓存命中均约 8–9 μs。Class 首次 p95 为 1829 / 868 μs，高于 VM 的 598 / 318 μs。真实 Activity 再用同一布局分别运行三次，确认自动模式布局模块进 DEX。loadlayout 创建控件中位数 VM 17.63 ms、自动 20.41 ms，setContentView 分别 11.14 / 7.61 ms。样本小且顺序固定，未计首帧绘制，不支持整页提速结论。

首页三个标签均在同一 ProjectsActivity，选中状态随切换更新，三个截图中导航项纵坐标均为 1999–2214。验证打开手册、设置搜索及返回工程。仅对本次新建的 ProbeDelete11 验证归档、错误名称拦截、确认删除和目录消失。未操作已有工程。删除过程并非原子事务，若中途发生外部改写，已删除的文件不会自动恢复。

### AOT 多参数与手写数字识别

混合 Debug SHA-256 `7cf66691dd21ca05004a7a3edc971c42b5e6e007c04e0818d98feef4c470323e`。JDK 21，compiler 373、runtime-core 49、phone-build 18、runtime-host 200、native-ide 206，共 846 项通过。13 项 Python 审计测试、IDE 与三档模板内容核验通过。新增 Java 候选签名、返回值传播、整数循环、八种数组和乘加的指令与语义对照，见 [AOT 设计](20-aot-performance.md)。

在授权的本地工程副本中使用原 MnistClassifier 的两层前向传播与 9976 权重。只解析四个数字矩阵，不执行模型文件。网络 784→128→10。把旧 import 换成模型表注入，维度错误分支改为 assert(false, ...)，计算循环保持原样。13 个固定 28×28 输入含十个七段笔画、空白和两条斜线。模型与输入二进制 SHA-256 `ff0bc70187d075016dfe6cfb6acded17c11e915cc90d6b237d1a0fd67189e88d`。私人源码、权重和样本均留在 D 盘。

[ART 探针](../../tests/runtime/art/InferenceComparison.java) 使用 Android 14 x86_64 只读 AVD，1536 MiB。两轮按旧→新、新→旧独立进程配对，VM 和显式 Class 轮换，预热各 13 次，测量各 39 次。仅计预测函数，不含构建、加载、UI、预处理和核验。下表为正序 / 反序，单位 ms。

| 后端 | p50 | p95 |
| --- | --- | --- |
| 上批 VM | 59.899 / 48.761 | 96.754 / 61.543 |
| 上批 Class | 48.086 / 42.020 | 75.159 / 54.369 |
| 本批 VM | 60.098 / 58.790 | 88.077 / 81.235 |
| 本批 Class | 27.814 / 27.818 | 38.121 / 47.341 |

本批 Class 中位耗时比上批 Class 低 42.2% / 33.8%，同进程速度约为 VM 的 2.16 / 2.11 倍。独立 Python 标量前向计算逐项复核四进程各两后端、13 组的 10 项输出，共 1040 项，最大绝对误差 0。不能据此推断分类准确率或单项优化贡献。VM 的反序结果慢于基线，应保留为后续对照。未覆盖真机、整包迁移、自动选编及安装体验。

本机证据在 `D:/NeLuaJ-Test/preview-1218/`。opt10.log 为构建，opt10b-art.log 包含集合、数组和函数链回归。首轮推理参数出错，修复后发现两个次序均先建 Class。上表仅使用纠正次序、等量采样后的 opt10c-art.log 和 inference10/verify.py。ArrayList、int[] 跨版结果方向不一致，暂不宣称普遍提速。

### AOT 类型传播、调用链与原生数组

JDK 21 混合 Debug，SHA-256 `d3f8f4062dd56c2a62f92c16592fcefd875b9933894189736e855e2420beea22`。compiler 362、runtime-core 48、phone-build 18、runtime-host 200、native-ide 206，共 834 项通过。13 项 Python 产物审计测试通过，IDE 和三个模板均查到 CompiledListCall 与 CompiledIndex。JVM 差分覆盖构造及返回列表、别名及重绑、非法下标、元表、嵌套调用回退、数组读写和两种后端的组合调用。

基线为下节的混合 Debug，保存在 `D:/NeLuaJ-Test/preview-1218/opt8-base.apk`，同目录有 opt9b.log、opt9-final.ps1 和 opt9-art.log。Android 14 x86_64 只读 AVD，1536 MiB。按[同一探针](../../tests/runtime/art/AOT.md)正序旧→新、反序新→旧，每组各自独立 ART 进程，12 批预热、21 批采样。表内为两轮 p50，单位 μs/次完整函数。各轮结果校验通过。倍数按同进程 VM 时间除以 Class 时间，不能当成新旧版的加速比。

| 负载 | 上批 Class | 本批 Class | 本批 VM | 本批相对 VM |
| --- | ---: | ---: | ---: | ---: |
| ArrayList 100 轮 add、size、get | 340.22 / 1156.13 | 231.89 / 247.64 | 301.12 / 251.31 | 1.30 / 1.01 |
| int[] 分配、写入及读取 255 项 | 385.84 / 275.02 | 167.36 / 92.58 | 302.63 / 197.02 | 1.81 / 2.13 |
| double[] 同上 | 390.99 / 335.53 | 92.13 / 120.33 | 167.96 / 201.63 | 1.82 / 1.68 |
| 四层 inc，500 轮 | 99.74 / 103.92 | 76.60 / 80.04 | 172.87 / 186.90 | 2.26 / 2.34 |
| scale(inc(i)) 单赋值归约，500 轮 | 27.83 / 29.70 | 19.65 / 52.51 | 132.63 / 323.59 | 6.75 / 6.16 |

旧版 ArrayList 两进程耗时相差超过三倍。直接点调用本批已接近或超过同进程 VM，不能给出稳定的跨版提升百分比。提前提取方法的 BOUND_CLASS 为 464.02 / 401.16 μs，仍慢于 BOUND_VM 的 256.97 / 155.47 μs。四层链反序 Class p95 达 411.68 μs，高于同轮 VM 276.81 μs。单赋值归约在上批就已有优化。尚未核验 ARM64、真实交互、Release 和导出安装，本次未调整全 VM 及自动选编策略。

兼容变更：Java 方法返回的 List 方括号和 pairs 从 1 起改为从 0 起，构造与返回路径一致。Lua 表、ipairs 和 UI 行号不变。旧版依赖列表下标 1 取首项的工程需迁移，见[数组和列表](../manual/language.md#数组和列表)。

### AOT 同步组与 ArrayList 对照

JDK 21 混合 Debug，SHA-256 `6453e9a437cbf7e6f3c4a57a8bb9abea5ccb80302ed0b095911d73cc1f4872b1`。compiler 350、runtime-core 44、phone-build 18、runtime-host 200、native-ide 206，共 818 项通过。首轮测试发现 Java 构造器与方法返回的 List 包装不同，已在[手册](../manual/language.md#数组和列表)说明并测试两条路径，没有改变旧下标。IDE 与三个模板内容审计通过。

证据目录 `D:/NeLuaJ-Test/preview-1218/`，见 opt8b.log、opt8.ps1、opt8-art.log。用[同一探针](../../tests/runtime/art/AOT.md)分别加载第三批混合 Debug 和本轮 APK，Android 14 x86_64 只读 AVD，1536 MiB。每个场景分独立 ART 进程，先旧后新再新后旧，反向轮交换计划顺序。预热 12 轮、采样 21 轮，结果与预期校验，SHADOW 与 AUTO 同摘要。以下为两次 p50，单位 μs/整次函数，排除构建与加载。

| 场景 | 上批 Class 或 AUTO | 本批 Class 或 AUTO | 本批 VM |
| --- | ---: | ---: | ---: |
| 入口中 500 次求和调用，自动选择 | 163.47 / 202.68 | 78.85 / 51.37 | 174.08 / 132.37 |
| 500 次 scale(inc(i))，显式 Class | 597.95 / 554.23 | 93.22 / 108.08 | 360.62 / 329.97 |
| 新建 ArrayList，100 轮 add、size、get | 1735.18 / 660.18 | 1321.80 / 1168.40 | 691.43 / 660.08 |
| 同上，循环外先取方法值 | 699.90 / 267.38 | 721.20 / 729.18 | 428.15 / 366.15 |

自动组把调用循环从 VM 移入 Class，样本 DEX 从 2812 增至 3744 字节，构建从 133/172 ms 增至 310/290 ms。反向轮自动组 p95 达 1057 μs，不保证尾延迟。ArrayList 直接写法包含逐次成员读取与绑定，预取写法走通用调用，差额不能单独归给反射。基线进程漂移大，未证实 Java 快路径有稳定净收益。此轮不代表真实页面、发布版或 ARM64 表现。

### 应用能力第三批

- 基线 96725f1 的工作区使用 [隔离检出](../../tools/runtime-audit/README.md#提交前隔离检出) 生成候选 Git 树 `e5c57cbe9044fcfe4af5c204d478e61b239fab1f`，2,208 个文件。源清单 `D:/NeLuaJ-Test/n3/paths.txt`。包含未跟踪输入，不是已推送的提交。后续补充的文档不在该树中。工作区 Git 索引未改。
- Windows、JDK 21、SDK 37.2、Build Tools 37.0.0，离线复用 Gradle 依赖缓存。外置 ECJ 3.33.0、上游 r8lib 与映射按 SHA-256 校验，R8 9.2.4-dev 映射 8,106 类。两个独立空目录执行 native 矩阵，日志在 `D:/NeLuaJ-Test/preview-1218/n3hy.log` 和 `n3vm.log`。未实际触发 GitHub Actions。
- 混合版 420 个任务执行，262 项测试通过。VM 版 411 个任务执行，247 项通过，4 项需要 D8 的 ProjectJavaDexTest 只在混合版执行。另有 17 项 Python 审计测试通过。两版 Debug、未签名 Release 与 Lite、AndroidX、Material 模板的内容检查通过，Release 与模板的清单和未签名检查通过。两组的三个模板逐一同哈希。

| 变体 | Debug SHA-256 | 未签名 Release SHA-256 | Release 字节 |
| --- | --- | --- | ---: |
| 混合 | `53ac804365535e7f28be319cf5f229a339bee401f05e379ba3a2cc127677557b` | `50f9072d0bcd996f6a66f8fda2f2b8e5edd3fd69b9cce50d51e1047b075aa7da` | 32,399,524 |
| VM | `933d2cb4ca97524bd88bfcb7fd7353ec4102f12006a0265693eb547b47772168` | `d68a277f27fcabfe034cb155cac24abdfa6e6a0199154eb1e937470f85d9a3bc` | 23,559,720 |

#### Lua 版本查询工程对照

Android 14 x86_64 只读 AVD，1536 MiB。证据位于 `D:/NeLuaJ-Test/preview-1218/appcap3-device.log`、`auto-aot/appcap3.py` 和 `auto-aot/bench-725fe94d-e6c3-44bc-863c-839de3d5cc8b/`。同一混合 Debug IDE 内复制两份 [Lua 版本查询](../../samples/lua-releases/phone/main.lua)，仅全 VM 设置 jvmModules 空数组。自动模式将 lookup_status.lua 和两个布局转 DEX，入口、详情页留 VM。两组均先确认信任，强停 IDE 重开后测首次运行、原样重跑、在 Sora 给 main.lua 行首插入换行后用草稿运行。运行与导出用户代码摘要逐组一致，磁盘原文不变。独立包先启动一次校准，随后各强停再启动三次，空输入触发格式反馈通过。未计网络往返。

| 操作 | 全 VM | 自动 AOT |
| --- | ---: | ---: |
| IDE 重启后首次运行 | 2.132–2.556 s | 3.705–3.992 s |
| 热重跑 | 1.170–1.566 s | 1.108–1.373 s |
| 修改入口后运行 | 1.327–1.787 s | 1.283–1.722 s |
| 独立包首次观察到就绪的中位数 | 1.737 s | 1.686 s |
| 导出 APK 字节 | 476,614 | 476,453 |

计时从主机发出点击或启动指令起，轮询截图匹配启用的查询按钮及收藏读取结果，再用 UI 树确认。区间为前一次未命中和首次命中截图的返回时间，包含 ADB 与截图开销，非精确帧时间。IDE 每场景一次，安装后各三次。自动热改命中 D8，VM 热改复用 4/5。独立包中位差 51 ms 小于约 0.4 秒采样间隔，不能据此断言启动加速。未更改选择策略。用户选择 ARM64 真机留待后续。

- Auto.apk SHA-256 `9a316c66356c87c8f8c2256680e60320051b6fc249883d1d5c38ecae52fc923e`，用户代码 `8ccf1914832d00145751346c2536ebc4d9b3bc56e39619b5b831c73d7d459d06`。
- VM.apk SHA-256 `4c51d8973edc3027944682501cf5965510007a57c16219e43681e3e9e2fd98de`，用户代码 `da77fc0143bee3385b04ab9fc1ef89a03ac2fdf25d9562f380a1dcc18aad7e65`。两包均通过内容与代码摘要审计。

### 应用能力第二批

- JDK 21 离线混合 Debug（D8 + ECJ），`D:/NeLuaJ-Test/preview-1218/appcap2.log`。language 106、runtime-core 42、compiler 340、java-compiler 11、phone-build 18、runtime-host 200、native-ide 206，共 923 项通过，无跳过。配置模块本身无独立测试，本次在 IDE 测试覆盖 trustedJava 的配置草稿、检查、运行和打包。另覆盖 ECJ 跨文件列号、包装异常、长模块名、异步栈、日志配额、旧位置和过滤。
- 初测发现回调出错后返回 IDE 时列表可能停在错误上方。调整为返回前台时集中刷新并定位，重跑 native-ide 单测与构建（appcap2b.log）。最终 IDE SHA-256 `b2cc9cb88aa2ed9dd968eae1c9080e04d435fee176613943b07b36ce6f985904`。
- Android 14 x86_64 只读 AVD，1536 MiB。证据在 `preview-1218/appcap2b-device.log` 和 `preview-1218/auto-aot/bench-11fd921c-674e-42f0-8257-71a603057d2d/`。AppCore 混合工程点击触发第 6 行异常，页面仍可用，返回直接可见错误。点击定位后在 Sora 插入注释，未保存即重新运行，点击显示 Fixed，D8 复用，再从打印记录定位第 5 行，核对磁盘原文未改。此项仅覆盖内置运行，未复测独立包、真实网络服务、全 VM 对照及 ARM64。

### 应用能力第一批

- JDK 21 离线混合 Debug（D8 + ECJ），`D:/NeLuaJ-Test/preview-1218/appcap1b.log`。language 105、runtime-core 42、compiler 340、phone-build 17、runtime-host 194、native-ide 202，共 900 项通过，无跳过。首轮发现冷任务契约测试统一传单个标量，已改为传真实请求表和文件参数。HTTP 正向 GET、POST 使用 JVM 本地服务，另测编码、超限、拒绝跳转和取消上传。
- IDE SHA-256 `7d35dff987f35cbb435f3ae3a49d009c7c2d16fd775aba17058171279f426c54`。Android 14 x86_64 只读 AVD，1536 MiB，使用 `preview-1218/appcap1.ps1` 与 `auto-aot/appcap1.py`，合成工程 AppCore。设备 POST 使用保留域名 example.invalid 触发失败，断言只尝试一次、未被误判为参数错误且页面能继续更新。未连接外部业务服务。

- 证据见 `preview-1218/appcap-device.log` 和 `preview-1218/auto-aot/bench-cf770c6c-1765-41e0-b5da-02db73cd0009/`。IDE 首次 fresh 1026、强停重开 again 1026、独立安装 fresh 1026。每次均断言 g.pick(g) 与 g:pick()、二进制读写、目录列举、拒绝上级路径。main.lua 走 VM，calc.lua 自动转 DEX，Java 源码混编。两次运行与导出用户代码 SHA-256 均为 `c5231975e41a90c069c107f25d82c4b53d169582b3ca4e18e82fa314244e0831`。导出 mix.apk SHA-256 `3d676b1ed76c9ebcbd7038854b65180f082e7595790f8d7442b40a068d2d7136`。check_native.py 核对 IDE、三个模板及导出包通过。Sora 本轮为单测，未重新验收输入法或 ARM64 真机。

### VM 第四批混编复用与异步压力

2026-12-20，混合 Debug SHA-256 `5f41465e28c08ecafb87a4355ee4739e9b3fbfda2266520dcd203b5b7e66afe7`。JDK 21 离线，compiler 335、java-compiler 10、runtime-core 39、phone-build 17、runtime-host 181、native-ide 199 共 781 项通过。首次新增的计算键测试与旧源码编译器不一致。改为明确断言，另用显式暂存的样本对照，重跑 compiler 通过。产品代码未在两次间改动。旧源码路径对 t[swap()] 在 swap 改绑 t 后读到 3。第三、四批手机直编都先取接收者，均返回 1、4、4、nil、3。局部表读取样本的 5 条 MOVE 已消除。

Android 14 只读模拟器 1536 MiB，在 IDE 工作台连续运行 AutoReuse。Java Greeting、data.lua 的 Class 与 main.lua 的 VM 同时参与。两次都是 :nelua PID 2501，显示 Answer 16，用户代码摘要同为 `8ced49d496d965d54bd96bd394fcb39bdb3c7123c154572444f6c0136e138396`。第一次执行 D8，第二次复用一个 VM 模块和 DEX。JVM 另验入口修改仍可重用 DEX，Lua Class 或 Java 变化以及移除 Class 必须重建，不能因命中绕过信任检查。

[独立 ART 探针](../../tests/runtime/art/PRESSURE.md) 使用第三批及本批 APK 交替顺序。下表是两轮各 21 个批次的中位数，计时和分配分开。每格按第一轮 / 第二轮排列，耗时单位 ns/操作，分配为 ART 进程字节数差值除以操作数。

| 场景 | 前包耗时 | 本包耗时 | 前包分配 | 本包分配 |
| --- | ---: | ---: | ---: | ---: |
| 包装对象 | 94 / 95 | 83 / 57 | 80 / 96 | 80 / 96 |
| 包装并首次绑定 | 388 / 437 | 417 / 462 | 160 / 160 | 160 / 176 |
| 固定签名 | 587 / 571 | 626 / 645 | 64 / 64 | 64 / 80 |
| 重载 | 539 / 535 | 503 / 606 | 64 / 64 | 64 / 64 |
| 属性写入 | 328 / 389 | 327 / 381 | 32 / 32 | 32 / 48 |

两包均已包含第三批绑定优化，不能由此计算该优化本身收益。首次绑定和固定签名耗时均有上升，不排除布局、预热与调度差异。只作为后续单变量实验基线，不宣称调用已加速。

100 个 OwnerLuaPage 关闭后注册数 0，弱引用仍有 8 个存活。长驻 LuaPage 120 个请求完成 60、取消 60，另 20 次在请求未决时关闭，保留并重复触发迟到回复。每批关闭后注册数均为 0，第 10 次采样存活 1，第 20 次 11。未据此排除泄漏。七次循环取消至返回中位 0.039 ms，最大 0.277 ms。未测阻塞调用或实际 Activity 长时内存。

证据在 `D:/NeLuaJ-Test/preview-1218/` 的 vm4.log、vm4b.log、vm-fourth.log、bench-e58c3f4c-138d-4b9a-ba4c-3c199391f680 和 auto-aot 同名目录。

### VM 第三批与第二批原包复测

2026-12-20，在第三批构建前按第二批原脚本重跑相同 E、A、B 包。8 组同码配对超出 5% 的次数由 6 降至 3，12 组独立 APK 复测由 11 降至 8。AB 同运行时字段耗时两轮下降 30.6%、39.5%，条件分支下降 6.6%、8.5%。EA 字段改为 −2.5%、+2.5%，未复现第一批字段退化。环境变化可能影响结果，未控制宿主机游戏负载，不能断言因果。此处只比较历史包，不能用于归因第三批性能。

第三批混合 Debug SHA-256 `72643b37aefc002f3178ecd4b1e7830b7a1d12b09be81557609842150b09c961`。JDK 21 离线验证 compiler 324、runtime-core 39、phone-build 16、runtime-host 181、native-ide 199，共 759 项通过，无跳过。含方法缓存与重载、整数键与字符串池、队列取消和混合缓存隔离。

Android 14 只读 AVD 1536 MiB，安装 IDE 后从工作台连续运行 AutoReuse 两次。默认自动模式将 data.lua 编成 DEX、main.lua 保留 VM。两次都显示 Answer 16，:nelua PID 都为 2249。VM 复用数由 0 到 1，仅省入口发射。用户代码 SHA-256 均为 `9d212a0020458f8760b2d16876dc0957e554ac4e5ca61602df4d577e97475855`。不代表跨进程、重启、D8 或 Java 缓存命中。

同一 AVD 另起 ART 进程执行[压力探针](../../tests/runtime/art/PRESSURE.md)。预热 5 次后创建、恢复、暂停、关闭 100 个 OwnerLuaPage，每 20 次采样，注册状态数均回到 0。堆已用量从 2158448 字节升至第 80 次的 7323536，再降至第 100 次的 1555424。末次弱引用仍有 12 个存活，未证明全部回收。七次长循环取消均只清理一次，发出请求至返回中位 0.183 ms、最大 0.262 ms。仅验证 Lua 循环，不覆盖阻塞 Java、网络或 Activity 内存。

现场在 `D:/NeLuaJ-Test/preview-1218/` 下的 vm-second-retest.log、vm3.log、vm-third.log、bench-527e430e-bf82-49fb-bd46-52a88e3e9beb/result.txt 和 auto-aot 同名目录。尚未单独量化 Java 分配量及第三批端到端净收益。

### VM 第二批回退排查与字段优化

混合 Debug SHA-256 `4e61b2afd052572b6ff4bdf4aab2b79c26c13ab2ec24716f3c7885d569ded209`。JDK 21 离线构建，runtime-core 35、compiler 317、phone-build 15、runtime-host 180、native-ide 199，共 746 项通过。覆盖短字段长度与常量索引边界、并行赋值、元方法、比较跳转、局部关闭、Java 实例调用与重入、小整数初始化顺序。Android 14 只读 AVD 1536 MiB，独立 ART 进程，不安装 IDE。

[探针](../../tests/runtime/art/VM.md) 对应三个 APK。E 为 991ac9d，A 为 05b570c，B 为本次 4e61b2a，均取 APK 摘要前缀。EA 用 A 的运行时执行 E、A 的字节码，AB 用 B 的运行时执行 A、B 的字节码，在同进程交替热批。最后一列是分别运行两个 APK。每格为两轮单次均耗中位数变化百分比，新除以旧再减一，负值为耗时下降。探针加长了热批，不直接比较之前的绝对时间。

| 场景 | EA 同运行时 | AB 同运行时 | AB 独立 APK |
| --- | ---: | ---: | ---: |
| 计数 | −93.3 / −92.0 | −32.5 / +6.9（同码） | −30.9 / −47.4 |
| 累加 | −46.6 / −30.7 | −0.6 / −0.3（同码） | −6.5 / −39.3 |
| 小函数调用 | −34.6 / +25.9 | +16.7 / −20.3（同码） | −33.2 / −31.1 |
| 字段 | +20.4 / +47.8 | −37.0 / −35.5 | −38.7 / −24.4 |
| 文案查询 | +7.4 / +45.7（同码） | −21.3 / +5.7 | −34.5 / −23.7 |
| 条件分支 | −2.3 / −3.3 | −11.4 / −9.3 | +20.2 / −32.9 |

第一批的累加回退未复现。文案查询 EA 字节码一致，不能将波动归因于生成指令。小函数调用方向不稳定。字段在 EA 复现变慢，在 AB 两组对照中均下降，值得保留优化，但这不证明原回退的根因。分支只在同运行时方向一致。8 组同码配对中 6 组漂移超过 5%，12 组独立 APK 重复中 11 组超限，不能承诺稳定加速。没有单独测 Java 分配或整数缓存收益。25 模块重编、单改复用 24、撤销复用 25 和删除依赖拒绝仍通过。

本机证据在 `D:/NeLuaJ-Test/preview-1218/` 的 vm2.log、vm-second.log 和 bench-045bf597-d168-4874-a249-9f3d45788a45/samples/results.txt。后续先在低噪声真机复核字段与分支，再用分配计数隔离 Java、整数工厂和循环调用。保持现有自动选编策略。

### VM 第一批发射与模块复用

2026-12-20，混合 Debug SHA-256 `05b570cc3edca232d46c9e66e9f9bee8b2658d45a4f6cf72c3c876ca69fe999a`。对照历史同源实验使用的 `991ac9d007ad4229eb5fd9980015e151e3a13b3710ae6911ce12ac6a7d8dc47f`。JDK 21 离线验证涉及 runtime-core 30、compiler 310、phone-build 15、runtime-host 180、native-ide 199 项。首次联测中有一个新断言失败，修改测试后重跑整个 compiler，通过 310 项。未在两轮之间改动产品代码。

旧源码编译器在 `local a=3`、bump 将 a 加一并返回新值时，`a+bump()` 得到 8。手机直编先保存左操作数，得到 7。回归同时固定直编的五个返回值，并用显式暂存左操作数的样本做跨后端对照。不能把旧源码编译器当作所有副作用顺序的唯一判据。

桌面三次独立运行，对应[历史样本](21-runtime-optimization.md#一次独立核实)。`s=s+1` 循环体变为 ADDI、MMBINI，FlatIFor 由拒绝改为接管。`s=s+i` 变为 ADD、MMBIN，保持接管。`s=s+inc(i)` 仍含 CALL，未接管。结果依次为 500、125250、125750。泛型循环增加对数组、哈希及空槽扫描的取消轮询，JVM 用例覆盖退出清理与不重复执行。

Android 14 只读模拟器，1536 MiB。[独立 ART 探针](../../tests/runtime/art/VM.md) 使用两个 APK 作类路径，未安装、未操作 UI。新旧版本均返回 7、6、3、7、7。新包在同一进程编译 25 个模块，首次、原样重编、仅增加 nelua.json、改单个模块、撤销的复用数依次为 0、25、25、24、25。删除被引用模块后拒绝编译。该序列证明了复用范围，未证明跨进程热启动或首屏收益。

每场景每个 APK 独立进程，两轮交换顺序。下表为热批内单次均耗中位数，单位 ns。前四项每次含 500 次迭代。两侧各场景的同包复测漂移均超过 5%，只记录方向。计数循环两轮下降，其余四项两轮均上升，须在低噪声环境复核，不能据此宣布整体提速。

| 样本 | 旧包一 | 新包一 | 旧包二 | 新包二 |
| --- | ---: | ---: | ---: | ---: |
| counter | 168016 | 32500 | 387583 | 81516 |
| sum | 43316 | 73933 | 48833 | 53150 |
| call | 361750 | 442983 | 526333 | 602833 |
| field | 529950 | 640116 | 658733 | 705466 |
| lookup | 1651 | 1971 | 2112 | 2302 |

本机证据位于 `D:/NeLuaJ-Test/preview-1218/` 的 vm1.log、vm1b.log、vm1-ops.log、vm-first.log、bench-defb9a0c-936a-4cd8-997f-47853d682bb1/samples/results.txt。

### 同源循环四方案对照

2026-12-20，混合 Debug SHA-256 `991ac9d007ad4229eb5fd9980015e151e3a13b3710ae6911ce12ac6a7d8dc47f`。JDK 21 离线编译器 294、手机构建 15 项通过，无跳过。仅验证[实验选择和分组](20-aot-performance.md#当前落地范围)，不改变默认策略。Android 14 只读 AVD 1536 MiB，使用 Debug APK 作 ART 类路径，未重装 IDE。两次独立进程，第二次反转编译与执行顺序。现场在 `D:/NeLuaJ-Test/preview-1218/` 的 c9.log、aot5.log 及 bench-312ca6a1-1aa4-4318-a64c-ddcd059be35f。

[同源基准](../../tests/runtime/art/AOT.md) 每次调用执行 500 次加一累加，期望 125750。各方案轮转，预热 12 批，测 21 批，每批 6 次。下表为批内单次均耗的 p50 和 p95，单位 μs，构建与装载另计。

| 计划 | 进程一 p50 / p95 | 进程二 p50 / p95 | 导出循环函数 |
| --- | ---: | ---: | --- |
| VM | 521 / 817 | 599 / 1264 | Lua 闭包 |
| LEAF | 487 / 1271 | 320 / 740 | Lua 闭包 |
| GROUP | 217 / 488 | 228 / 477 | 同步组生成类 |
| AUTO | 485 / 834 | 505 / 1956 | Lua 闭包 |

影子计划两次均建议 GROUP，实际产物摘要都与原 AUTO 一致。AUTO 与 LEAF 也同摘要，DEX 2812 字节。GROUP 为 3744 字节。GROUP 运行中位数对应 VM 的 2.40 / 2.62 倍吞吐，构建却需 500 / 363 ms，其中 D8 为 489 / 351 ms。LEAF 构建 199 / 176 ms。不能将运行阶段的收益外推到点击运行的总耗时。

宿主机同期有一次独立 PowerShell 查询启动因内存不足失败，相同摘要的 AUTO 与 LEAF 计时也有明显波动。两进程结果和摘要断言完整，收尾时 adb 关闭指令异常，已按端口和 AVD 名称单独关闭并核对进程退出。仅作探索，不能作为默认切换的真机证据。

### 扩展平台声明、二进制数据与栈直调

2026-12-20，混合 Debug SHA-256 `c60f4cd5c0647fb02ba1f3aa5b4b73f545e27c4409cf109af13827e8191c219e`。JDK 21 离线构建，SDK 37.2 核对发现 Arrays 和 Collections 漏标 final，修正后 95 份源码生成 105 个类型（含内部类型，43231 字节）。核对只覆盖声明及擦除签名，不能保证旧 API 级别可用。843 项通过，含 compiler 283、runtime-core 28、runtime-host 180、language 105、phone-build 13、java-compiler 8、native-ide 199、pack-ui 27。

同一 Android 14 只读 AVD、1536 MiB、两次独立进程，沿用[交替采样](../../tests/runtime/art/AOT.md)。单位为 ns，取单次均耗中位数。

| 样本 | VM ① | 自动 ① | VM ② | 自动 ② |
| --- | ---: | ---: | ---: | ---: |
| lookup | 523 | 527 | 530 | 547 |
| leaf | 345 | 351 | 347 | 326 |
| vm-loop | 87085 | 109740 | 82404 | 94451 |
| class-loop | 98041 | 36576 | 75580 | 32776 |

整段 500 次循环生成 Class 的收益为 2.31～2.68 倍。VM 循环内反复调用特化函数依然多耗时约 15%～26%。栈直调省去了命中时的参数打包，未消除 VM 调用帧与返回值装箱。两轮 VM 基线也与上次不同，不能用跨批绝对时间估算改动收益。下一步优先识别整个同步调用链，避免只提取循环中的微小函数。

本机证据在 `D:/NeLuaJ-Test/preview-1218/` 的 c8c.log、aot4.log、auto-aot/bench-bf191ce4-87e4-452c-a9db-66215d4277a4。

FunctionMix 通过 Java 的 ArrayList 和 Intent 读写索引，Lua 校验小端整数和字节的 pack、unpack、packsize，再调用 calc 模块与入口特化函数。替换 Java 源码后内置运行由 First 变为 Second，数字均为 41。停止 IDE 后独立 Lite APK 也显示 Second 和 41。两端用户代码 SHA-256 `eecbf61fd2f6c389ed1648abb1e6eb69ea8cd9e3847996ee65edad4e5f163cbc`，独立 APK SHA-256 `6c8cda57af4684f7bd6beb8629844a6ba5da41b3ee3909fc46d107097270d2bb`。三档模板及导出 APK 结构审计通过，AndroidX 和 Material 未重复安装。

### 内置 Java 类型、标准库与整数循环

2026-12-20，混合 Debug SHA-256 `bfc4cb0b372c384ec2e6b496453bbd326331ff6eafbacf3535430569bed72301`。JDK 21 离线使用固定 ECJ 与 r8lib。首次对照查出 VM 整数循环丢失累加器初值，已修复并用固定结果覆盖连续循环、条件写入、浮点初值。复测 830 项通过，含 compiler 281、runtime-core 28、runtime-host 176、language 105、phone-build 13、java-compiler 4、native-ide 196、pack-ui 27。证据在 `D:/NeLuaJ-Test/preview-1218/` 下的 c7b.log、aot3.log 与 bench-1b328dd4-cb1a-4f81-9b08-162a932ea350。

沿用下节 Android 14、1536 MiB 和[交替采样方法](../../tests/runtime/art/AOT.md)。整数累加循环连同纯函数进入同一 Class 后，先检查函数身份和实参，再以 long 累加。500 次循环结果均为 125750。两进程中位数如下，单位 ns。

| 样本 | VM ① | 自动 ① | VM ② | 自动 ② |
| --- | ---: | ---: | ---: | ---: |
| lookup | 1067 | 1371 | 1538 | 1297 |
| leaf | 849 | 941 | 904 | 929 |
| vm-loop | 231750 | 166383 | 224383 | 258650 |
| class-loop | 217900 | 83383 | 164400 | 58266 |

整段循环稳定获益，跨边界短调用未见稳定收益。上述数字不含构建及装载时间。

同一 AVD 安装 IDE，确认私有目录没有平台 JAR。FunctionMix 使用含 View.getId 声明引用的 Java 类、calc.lua 模块和 main.lua 局部函数。JSON 解码、计算和编码得到 `First {"n":41}`。替换 Java 源码后直接运行得到 `Second {"n":41}`，未再次确认。导出 Lite APK 和第二次试运行的用户代码摘要均为 `4d21c24f08be12898a8ccc0b0be19eb3da67d38f4812939e1de6b716f1c988ac`。停止 IDE，独立安装运行得到相同内容。系统另存取消返回 cancelled，重试写入 result.txt 返回成功。现场与两个 APK 保留在同名 auto-aot 子目录。

更正离线 AI 参考中残留的 JSON 限制后重建 Debug，SHA-256 `b635c2546aa05c46b715fc853b2316e917b790768efc718611aac8792a43c691`。逐项比较只有 assets/NELUA.md 和 assets/res/doc/nelua_ai.html 内容变化，未重复安装。三种模板、IDE 及导出应用的包审计通过，导出 APK SHA-256 `e6e16702059c6d39e7d7e4b208ebc6c9bcce416f33d36d146ac8a77240ccd118`。

### ART 同进程性能与工程运行提醒

2026-12-20，Debug SHA-256 `8bcd79f0fe73b40857315ac8f550a6abd5c9d9ce520501c9df7c593f9dbb9585`。编译器 278、手机构建 13、IDE 193 项通过。包含浮点常量与局部计算特化、短字符串常量、Java 源码成员提示、草稿失效、离线链接和工程确认范围。证据目录 `D:/NeLuaJ-Test/preview-1218/`，参见 c6.log、aot.log（上轮包）、aot2.log（本轮性能）、bench-f836c887-eb8a-431b-9c00-6b693085558d。

[对照方法](../../tests/runtime/art/AOT.md)使用 Android 14 只读 AVD、1536 MiB、两个独立 app_process。每进程交替两条路径，预热 12 批再采 21 批，表格记录单次均耗中位数，单位 ns。不是整页响应或真机成绩。

| 输入 | VM 第一次 / 第二次 | 自动编译第一次 / 第二次 |
| --- | --- | --- |
| Releases 的网络错误提示分支 | 1102 / 1416 | 988 / 1323 |
| 单次加一，含 Java 调用边界 | 631 / 737 | 953 / 860 |
| VM 循环调用加一 500 次 | 191568 / 225377 | 217385 / 231805 |
| 整模块编译，循环与加一同处 Class | 143966 / 205973 | 136684 / 162386 |

本轮首次 lookup 工程编译用时 VM 58–79 ms、自动 345–365 ms，固定 VM 先跑。后续小工程 VM 约 1–3 ms、自动 67–127 ms。不能把产物覆盖率当成加速比。上轮同探针的整模块结果也出现过反向波动。后续优先让循环和被调用函数留在同一后端，实测调用边界与装箱成本再扩大自动提取。

设备补测见 `auto-aot/c6a/again.log` 和 `settings.log`。初次工具安装平台时 Windows adb 在二进制输入中途截断，模拟器也拒绝创建硬链接。改为 ASCII 传输、私有目录解码核验和不覆盖重命名，实测安装和重复安装成功。旧脚本的失败日志保留。随后同一 AVD 上首次确认运行 FunctionMix，强停 IDE 后再次打开同工程直接运行。两次均显示 First 41，用户代码摘要相同。设置中实测关闭、重新开启，权限指纹变化和全局关闭的判断另有单测。未重复打包验收。

### 函数级 AOT 和 Java 工程混编

2026-12-20，JDK 21、固定 r8lib、ECJ 3.33.0 和本机 Android 37.2 平台类型。日志 `D:/NeLuaJ-Test/preview-1218/c5b.log`。compiler 277、runtime-core 28、phone-build 13、runtime-host 166、language 105、native-ide 185、pack-ui 27、java-compiler 4，共 805 项，无跳过和失败。开发 Debug APK SHA-256 `b12ef32d4b7f4cae4308be13c738642fba04433e499c113de1d19d0537cab25a`。离线手册在构建后同步，以工作区生成页为准。

- 检查生成方法和 INVOKESTATIC、LADD、DMUL、IRETURN 指令，差分覆盖重绑定、参数副作用、整数溢出、混合数值和元方法。发现并修复 LuaValue.not 对 nil 的错误取反。覆盖 VM 入口携带伴随函数时的原始参数、缓存、跨状态隔离、异常清理与不可提取反例。
- Java 测试覆盖多源码、语法错误行列、草稿冻结、导入候选失效、平台和重复类冲突、可信边界、编译取消、Lua 全 VM 加 Java DEX、混合 DEX 与加载器隔离。测试没有证明所有动态调用能静态化，也未测量速度收益。

Android 14 只读 NeLuaJ_UI、1536 MiB，证据目录 `D:/NeLuaJ-Test/preview-1218/auto-aot/c5a/`。通过调试安装私有测试平台文件，IDE 中运行 FunctionMix。输入工程由测试脚本写入，第二次运行前强停 IDE 并替换磁盘 Java 源文件。未自动操作输入法，未在设备上验证未保存 Java 诊断跳转。

| 检查 | 结果 |
| --- | --- |
| 首次执行 | Lua import demo.Greeting，结合 calc.lua 的乘法与 main.lua 的局部加法显示 First 41，用户代码摘要 `4d090f97ae33f68295999f7d907ca31c0c61b9d7c22986d7676d155c686981f0` |
| 修改同名 Java 类、重编和打包 | Second 41，运行与打包用户代码摘要均为 `ff64a5930432b32e6ba09c235ea099b408f0494c97cbd792e761db74be874db2` |
| 独立安装 | 测试签名 mix.apk SHA-256 `1ae2c6518f87e1daed57f9e34551f40e7b943b8c0bc32574e5532e0fe04d7e50`，强停 IDE 后启动显示 Second 41 |
| 产物核对 | 逐个解包 DEX 用 dexdump 核对。classes3.dex 仅含 demo.Greeting、calc 整模块和 main 伴随类。可见 invoke-static、(J)J 的 add-long 与 (JJ)J 的 mul-long。模板 classes2.dex 仅含合成的 RecordTag，无编译器实现。未发现 Java 源码、平台 JAR 或独立 Class 文件 |

补测不包含 ECJ 和 D8 的 VM 开发配置。见同目录 c5vm.log，phone-build、native-ide 和 pack-ui 的 Gradle 测试任务成功，依赖外部 Java 平台的两项按条件跳过。任务完成后 Windows 仍占用本轮临时 JNA DLL，with-test-temp.ps1 清理返回 1。未停止其他进程或删除共享缓存。

### C3 后续 · 同步模块与 Java 编译探针

2026-12-20，JDK 21，固定 r8lib。见 `D:/NeLuaJ-Test/preview-1218/c4final.log`。compiler 271 项、phone-build 9 项通过，无跳过。混合 Debug 构建成功，SHA-256 `f024451315a5c49b7fcff1e5eef6ef976653b1bca3743326db7d4058cd2735be`。此包尚未安装，不沿用 C3 的设备结论。

- 直接对照 VM 与生成 Class 的首次 require 路径、重复加载身份、多返回与末尾 nil。覆盖依赖链、循环、跨异步边界保留 VM、显式清单拒绝及 D8 生成。原生页面仍禁止 require 所在模块入选。验收只覆盖已知静态依赖，不代表任意动态回调可跨 Class 挂起。
- Releases 真实工程桌面 PhoneBuild 选中 3/5。lookup_status.lua 是业务模块，另两份是与 VM 逐键比对的静态布局。一次混合编译约 1.82 秒，三份模块生成的 DEX 6552 字节，对应 VM 字节码 1816 字节，未计索引和 APK 压缩。尚无设备启动、更新、峰值内存或运行收益结论，继续按业务价值评估静态表是否值得默认编译。
- ECJ 3.33.0 [独立探针](../../tools/java-probe/README.md)在 JDK 21 限制为 java.base、64 MiB 堆时，读本机 SDK 37.2 平台类型，内存 Java 8 草稿先成功，错误方法与语法错误分别定位 4:29、4:35，修改后得到不同 Class。Android 试验缺 parser1.rsc 和 readableNames.props 都会阻断初始化，必须保留资源。

- Android 14 只读 NeLuaJ_UI，1536 MiB，独立 app_process 载入 ECJ 与探针（ZIP 2272603 字节）。保留 org/eclipse 下所有非 Class 资源后通过相同正反例，手机重编输出 520 字节 Greeting.class，取回桌面用固定 D8 转换，user.zip SHA-256 `4e61f725f967c98dd298034d215317091837202037cb98cd4e995644265dc778`。证据 `D:/NeLuaJ-Test/java-probe/art4.log`。本机平台 JAR 只在隔离 AVD 使用，未接入 IDE，也未验证 Lua 导入或独立应用加载该 Java 类。

### C3 工程实战

2026-12-20 · Android 14（API 34）只读 AVD，1536 MiB。证据根 `D:/NeLuaJ-Test/preview-1218/auto-aot/`，内置 D8 的 `c3.apk` SHA-256 `e31548dcf4e06c0b53246df79a4d88fe0fcf58f71eef0b04b0cd6e1200ec37d7`。`build-c3.log`：PhoneBuildTest 7、CardsProjectTest 4、ProjectAnalysisTest 16、ProjectTemplatesTest 9、HelpBookTest 2 全过。配置草稿三态往返、补全诊断靠单测；设备用已落盘工程。

同一 IDE 生成下列实验 APK，逐组比对试运行与打包的完整用户代码 SHA-256，五组一致。表中列前 12 位。用 `assets/modules.list`、`.luac` 和 `apkanalyzer dex packages --defined-only` 核对实际生成类（`*.apk.classes.txt`）。分母含入口和布局，按模块数统计。所有包自带相同的 `classes.dex` 和 `classes2.dex`，本批用户 DEX 位于 `classes3.dex`。

| 证据 | 用户代码摘要 | DEX 模块 | 试运行及独立 APK |
| --- | --- | --- | --- |
| `c3first/AutoDex` | `d398d2710982` | 2/3，rules 和布局 | 循环、闭包、表、长度、多返回，显示 `v=7:0 / 7` |
| `c3matrix/OnlyVM` | `7d38b888e7ef` | 0/3，`[]` | 同上，原 APK 独立启动见 `c3vm/` |
| `c3matrix/Explicit` | `6292a6d457bc` | 1/3，仅 rules | 同上 |
| `c3first/Releases` | `f2e02a4712fa` | 1/5，lookup_status | 查询 Lua 5.4.7，收藏、返回、重开恢复。IDE 断网重试、99.99.99 禁用收藏、取消返回和重开见 `c3retry/` |
| `c3first/Sketch` | `f7a2464cc9a8` | 0/4 | 私有画板副本触摸绘制、后台居中保存、重开恢复。未覆盖模型识别和原格式文件导出 |

脚本 `accept.py` 通过 `all.ps1` 串行执行。首次恢复网络时脚本被 ping 非零退出打断，去掉 ping 后按页面实际结果补验。空清单首次误以 `classes2.dex` 存在判断用户 DEX，改查生成类并复用同一 APK 补验。两个失败均保留原日志，未重建 IDE。

### D8 依赖核对

2026-12-19 对固定 R8 9.2.4-dev 与历史 `provenance/hybrid-final.apk` 做只读类定义核对。`d8-audit/class-summary.py` 的输出见 `d8-audit/result.txt`：31,814 个定义类中 14,988 个位于 R8 包，固定 JAR 的 8,106 个类均保留，未在定义名中命中 Trove4J、JAXB、TXW2、activation 等。只证明这些包的类定义范围，不替代方法引用和资源追溯，也不适用于后续未检查的构建。记录与限制见[D8 工具链](19-d8-toolchain.md#固定-apk-的实际类定义)。

**最新 VM Debug · 2026-12-19**：`D:/NeLuaJ-Test/preview-1218/b2/properties/vm-b2.apk`，SHA-256 `f2a69d6ac6d5d163cb9bb6c42d5ce4608c59090f6e924a72a9333648eeda3ef7`。该包只补验布局助手，六条路径的原始合稿包保留在 `b2/native/`。

本页保留 12 月 18–19 日的记录：[工作台](#2026-12-19-工作台查类与批量移动) · [原生页面产物](#压缩前产物核对) · [规模与快照](#2026-12-18-工程快照工作台与规模验证) · [签名与低内存](#2026-12-18-签名替换与低内存方法入口验证)。

- [12 月 17 日：原生页面、迁移与发行演练](06-1217.md)
- [12 月 16 日：工作台、单包迁移与三档 Runtime](06-1216-ide.md)
- [12 月 16 日：语言、宿主与编译实验](06-1216-runtime.md)
- [12 月 15 日：双后端与早期应用](06-1215.md)

## 2026-12-19 工作台查类与批量移动

### 布局助手窄屏修正

最终版 `b2/properties/scroll/`：定位移到标题，两层底部各保留两个原生按钮。Android 14 普通屏与 320dp 深色 1.3 倍字对照 `layout-page.png`、`layout-parent.png`、`edit-id.png`、`edit-dark.png`。返回属性保留列表位置，脚本补上滚回顶部后，同包通过新增、移动、移除、撤销、布局树和编辑框定位，八份原文件未变。窄屏长类名会换行，列表末行可滚动查看。

以下为中间版 `b2/footer/vm-b2.apk`（SHA-256 `bbeba0a18f253e459a9edacae1300c9617fbf50f541fde244ba6cc27983198b7`）的裁切修复记录。

`b2/native/followup/layout-parent.png` 显示移除子树后「完成」只露出一部分，原点击脚本仍能命中。属性列表改为先给三个等宽操作预留高度。`b2/footer/build-footer.log` 构建成功，`b2/footer/verify/device.log` 与 `layout-parent.png` 记录 Android 14、420 dpi 的定向复验。普通手机和 320dp 深色 1.3 倍字下三个按钮均完整显示，高度 126 px（48dp）。普通屏完成新增、上移、返回源码和两次撤销；窄屏移除子树后回到父容器，进入布局树，重新选中父容器并定位源码，撤销后八份文件字节不变。未重跑其他工作台路径。

### 六条路径合稿与早期构建

本机目录 `D:/NeLuaJ-Test/preview-1218/b2/native/`，见[原生操作对照](design/b2.md#原生工作台)。旧版 `c2/vm-c2.apk` SHA-256 `b0fa96e592b47ab72872889ea2926eac448c961891478d96802f5213c76281d3`。Android 14 x86_64、1536 MiB 只读 AVD，Notes 本机工程。`before/` 记录查类、输入法和查类后直接进树时未展开第二个目录的情况，`before-move/` 从打开工作台开始单独跑完旧版移动并复核字节。

`build-first.log`：[EditorDocumentTreeTest](../../core/workspace/src/test/java/com/nekolaska/io/EditorDocumentTreeTest.kt) 7 项、[EditorFileBatchTest](../../core/workspace/src/test/java/com/nekolaska/io/EditorFileBatchTest.kt) 10 项通过。新增用例验证目标目录被替换、预览后目标新建、同名冲突消失时不追加写入、撤销只提交本次回执。该轮随后在 IDE 编译阶段遇到标题接收者和滚动参数类型错误，与工作区用例结果分开记录。

`build-after.log`：修正接收者和滚动参数后，AndroidApiIndexTest 4、DocumentBranchesTest 4、EditorActionsTest 4、HelpBookTest 2 通过。首个 VM Debug `after/vm-b2-first.apk`，SHA-256 `5a530b56f9973382b45a91b6fd5014884ae1d41ed0adaffa68943148e74a119a`。`after/review-0.png` 核对直接查类、成员筛选与返回，`after/review-1.png` 核对跨目录选择和冲突提示。`after/cancel-target.xml` 显示第一次返回时后台编辑器先取消了选区，目录页仍在；后续将文件树的按键分发提前到编辑器消费返回之前。

`build-second.log` 的相同 14 项 IDE 测试通过。`second/vm-b2-keypaths.apk` SHA-256 `7d47730c178864c8093341f3c7ee7de1e8b307dacdc08e5b3b823adfec0b4340`。`second/device.log`：普通手机查 `TextView`、筛选 `setText`、返回 35:15；查类前后行号栏对照相同。两源移动、部分冲突、撤销、退出目标页及多选通过。320dp 深色 1.3 倍与 2400×1700 宽屏分别查类，前者检查移动冲突，后者复制到 shared 后撤销。打开文件不可移除；直接输入 `Edited` 只替换所选类名，六份磁盘文件原始字节均未变化。`second/review-0.png` 至 `review-3.png` 为截图拼图。宽屏右侧面板遮住了部分被查名称，合稿后将其移入文件树占用的宽度。

`build-merged.log`、`jvm-results.txt`：`vm-b2.apk` 初次合稿 SHA-256 `621a3ceb04744e80e47310c4503e21bc0371a7623901b94209be83c5942dad5b`。IDE 13 组 60 项、打包 4 组 11 项通过；与本轮工作区 17 项合计 88 项，不重复累计中间包。Gradle 返回 0；退出时临时 JNA 映射仍占用文件，外层临时目录包装脚本报错。随后核对 APK 和 XML，释放后仅清理该次生成的临时目录。

**B2 合稿结论**：19 组无失败、错误或跳过。`merged/device.log` 记录运行、打包、工程查找、三文件草稿替换与整体撤销、宽屏 API 和多选移动。`followup/device.log` 补齐首页继续编辑、同名搜索和连续布局。两处脚本查找失败源于同一条匹配规则：普通文件只有路径，有状态才带逗号。修正设备脚本后只复测受影响场景，APK 没有变化。详情见[六条路径与截图](design/b2.md#合稿后的六条路径)。

内置运行和打包报告的用户代码 SHA-256 都是 `c5fc493e0543e7abc7c281ef901d044375c55a58762d8035b4f4d21cf221bba4`。本轮核对到安装与导出入口、签名信息展开、摘要与模块报告。未用正式密钥，未将结果当作独立安装或发布验收。

## 压缩前产物核对

2026-12-19 复核 12 月 18 日的记录和文件。以下目录均相对于 `D:/NeLuaJ-Test/preview-1218/`。设备为 Android 14 x86_64、1536 MiB 只读模拟器。设备验收与随后更新提示、模板或手册的构建分别留证。

| 范围 | 设备上安装的 IDE / 手机打包产物 | 完成设备验证后的 IDE / 审计 |
| --- | --- | --- |
| [C1 原生异步事件](#2026-12-18-原生异步事件) | `c1/vm-c1-device.apk`、`c1/probe27.apk`，见 `c1/device-second.log` | `c1/vm-c1.apk`、`c1/updated-audit.log` |
| [C2 原生控件与多方法监听器](#2026-12-18-原生控件与多方法监听器) | `c2/vm-c2-device.apk`、`c2/probe28.apk`，见 `c2/device-first.log` | `c2/vm-c2.apk`、`c2/final-audit.log` |

两个样例各自的内置运行、打包报告和独立包复算摘要一致。`c2/vm-c2.apk` 是 B2 改动前的对照包。上述证据只覆盖下方记录的场景，不代表混合版、进程死亡恢复或正式发行候选通过。

旧后台任务 `sh_288b9ecb2001GIC7rBuDQGooP9` 由用户手动取消，状态为 `cancelled`。它使用旧 SDK 输入串行联建混合版与 VM 版，和上表已完成的验证独立。该通知不计入构建失败，也不需要自动重启。后续如需混合版，按[当前工具链](19-d8-toolchain.md)和[交接中的验证入口](../HANDOFF.md#按需验证)执行。

## 2026-12-18 原生控件与多方法监听器

`D:/NeLuaJ-Test/preview-1218/c2/`。`build-slider.log`：SynchronousProxyTest 7、TrustedJavaTest 9 通过。设备使用 `vm-c2-device.apk`（SHA-256 `14638e31673488618b76666070593014fbc9bd01210f46b386a1bbb74f7afd58`）。Android 14 x86_64、1536 MiB 只读 AVD，`device-first.log`：在内置运行及强停 IDE 后的独立 APK 上分别执行 [Probe28](../../tests/runtime/pipeline/README.md#原生多方法监听器)。`loadlayout` 绑定的 Box 中首个子控件就是页面构造的 SeekBar。代码赋值 15 → 25 时计数为 1，拖到 80 后异步松手事件恢复，两端此轮均为 20。属性赋 nil 后进度 90、事件数仍为 20；显式 setter 重绑后进度 100、事件数 21。独立 APK `probe28.apk` SHA-256 `639c0f175ffb46f5f307bc0e055895204dc5042bf8738c673a97fdbe1183d8ee`。内置运行、打包报告、独立包复算的用户代码 SHA-256 均为 `4f8f0880b1dee79bde234ae5748c202f5c758c976fa3f2028d3e68643886fd5a`。

编辑器首轮 `build-hints.log`、`audit.log`：ProjectAnalysisTest 15、AndroidApiIndexTest 2、JavaImportHintsTest 2、HelpBookTest 2、HostHintsTest 6 全部通过。直接构造的控件和静态 ID 使用同一套可写属性和监听器判断。动态添加的控件留在 Lua 局部量里，静态预览不执行构造器，未实现任意 Java 类名作为静态布局节点。

收紧空前缀的候选后，`build-compact.log` 的 ProjectAnalysisTest 15、JavaImportHintsTest 2、HostHintsTest 6 再次通过。输入 `slider.onSeek` 可见监听器表提示，输入 `slider.prog` 可见配对的进度属性。最终 VM Debug `vm-c2.apk` SHA-256 `b0fa96e592b47ab72872889ea2926eac448c961891478d96802f5213c76281d3`。`final-audit.log` 核对内置三档模板与 `probe28.apk` 代码摘要。此包更新了编辑器与随包手册，设备动作对应上方 `vm-c2-device.apk`。

## 2026-12-18 原生异步事件

证据在 `D:/NeLuaJ-Test/preview-1218/c1/`。`build-owner2.log`：JDK 21，离线单工作进程，runtime-core 21、runtime-host 72、compiler 49，共 142 项定向用例全部通过。包含 [OwnerAsyncEventTest](../../compiler/vm/src/test/java/com/nekolaska/compiler/OwnerAsyncEventTest.java) 15 项：逆序完成、即时与重复回复、挂起期间 GC、异步箭头、子函数与开放多返回、异常等待行、超时重试、关闭清理、指令预算、代理解绑、重入和错误返回类型。首次设备复现见 `first-diagnostics.log`：`v.equals(v)` 首个实参被当作接收者移除。修正单方法参数个数判断后继续使用原调用复验。

Android 14 x86_64、1536 MiB 只读 AVD。`device-second.log`、`runner-c1.log`、`apk-c1.log` 与 `events.log` 对应 [Probe27](../../tests/runtime/pipeline/README.md#原生异步事件)。设备使用 VM Debug `vm-c1-device.apk`（SHA-256 `923b4cc84c49165d8473db4a7b80dca8b8951471eef10db866b70403b7a2c13f`，替换计时器模板前），手机实验签名独立应用 `probe27.apk`（`24be4557887a36648ab8ae94d2a802ee5d67d3706f55c57b8c04d522bd86c548`）。内置运行与打包报告的用户代码 SHA-256 均为 `1d4109bec5755dfe52d554b87f198188e2e3762f1eba8440e303f135c4413c9e`。独立应用在强停 IDE 后冷启动。

- 两端均在第一次延时返回前处理 Ping 和第二次延时。两次事件各写回一次，长按消费为 Hold 1，未多触发普通点击。启动、恢复和 View 写入记录均为 `thread=main`、`same=true`。独立应用两次延时启动相隔 245 ms，第一轮约 1003 ms 后恢复。
- 第三次延时期间打开系统选择器，超过一秒不写回。返回取消后延时恢复并显示 `cancelled`。再次选择，连续等待 `file.pick` 和 `file.read`，同一个 TextView 显示 23 字节测试文本。屏幕旋转保留实例，第四次延时正常完成。
- 第五次延时期间，内置运行直接退出，独立应用改变字体大小触发重建。两端旧事件均先 cleanup 后 destroy，没有 resume 或 write；独立应用的新控件身份从 12640275 变为 69040212，计数重置且 Ping 可用。进程死亡、系统选择器中途被杀、实际设备性能及混合版另验。

更换计时器模板、点击与长按提示及离线手册后，`build-ide.log` 的 ProjectAnalysisTest 14、ProjectTemplatesTest 9、NativePageAccessTest 1、HelpBookTest 2 全部通过。`vm-c1.apk` SHA-256 `2947c36d551d3e403024351991a5f16796639ecfa564393a28d522114c211b19`。`updated-audit.log` 已核对三档模板、随包资产及 `probe27.apk` 的用户代码摘要，与上面的运行、打包报告一致。`audit.log` 是切换模板时旧 IDE 与新源码资源不一致的中间记录。

## 2026-12-18 静态布局结构编辑

沿用 `D:/NeLuaJ-Test/preview-1218/management/`。`vm-layout.apk` SHA-256 `e402a7bc4f779a378f0aa6ab363914f26c9a9f184e67079666eb1041c79fd8d4`。`layout-compile.log`：本轮 VM Debug 通过，定向 32 项无失败或跳过，包括 [LayoutStructureTest](../../apps/ide/src/test/java/com/nekolaska/editor/LayoutStructureTest.kt) 8 项、LayoutFieldsTest 5 项、LayoutValuesTest 5 项、HelpBookTest 2 项、ProjectMovesTest 5 项、ProjectWorkspaceTest 7 项。工程补修覆盖外部替换导致原目录与目标均无法确认时，保留移动记录、阻止错误认领，其他工程仍可打开；原目录回到目标位置后可以完成收尾。未重跑上一批的全部测试。

`layout-run.log`：Android 14、1536 MiB，打开模拟器临时工程 PanelTest 的布局文件 view.lua（位于 res/layout 目录）。在 Column 中添加 Button，重复 ID `submit` 留在表单，改为 `nextButton` 后预览并应用。上移 `group` 时内含的 `submit` 一起移动，排序为 group、submit、first。深色 320dp 宽、1.3 倍字体下移除 group，预览列出受影响 ID 和子控件数，应用后只保留 first 和根节点。三个操作都通过「已修改布局 · 撤销」回到原始编辑内容（界面比较归一化换行），每次撤销后用 `exec-out` 比对磁盘 CRLF 原始字节。未执行样例 Lua。限制见[布局助手与工作台](14-ide-product.md#android-工作台现状)。

## 2026-12-18 工程管理与跨文件替换

目录 `D:/NeLuaJ-Test/preview-1218/management/`，设备使用 Android 14 x86_64 只读 AVD，1536 MiB、独立 ADB 端口 5068。测试使用新建的本机样例 Notes、Busy，两个工程应用名和包名相同。设备强停发生在操作完成后，写入中途的中断由 JVM 故障注入覆盖。

- `vm-first.apk` SHA-256 `c8c6ca4837125344592be8eb067aac9393146d980fcb431bb4ddbc0cac0a2d59`，`run2.log`。预览 main.lua、other.lua 两处 Origin → Changed，应用、整体撤销、再次应用并保留草稿。多选移除 alpha.lua、beta.lua，重命名到已有 Busy 被拦住，改名为 Work 后归档。强停、重开、深色 320dp 宽 1.3 倍字体找回工程和两个文件，读回五个磁盘文件的原始字节全部相同。再次强停后两个标签均恢复 Changed，宽屏双栏显示。`run1.log` 为初次脚本只匹配可见文字、未识别新建按钮无障碍描述时的失败记录。
- `build2.log`：补全恢复记录容量、损坏隔离、另存找回与替换后诊断失效，调整窄屏工程名和复选框。VM Debug SHA-256 `19f3bdee04f5e4e64512b1859f84e464c2a84d94d33b7fc52d9c5d598275a52c`。工作区 87 项、IDE 162 项无失败或跳过，VM 和三档 Runtime 审计通过，离线手册和文档清单通过。
- `run3.log` 使用 `vm-management.apk`（上述 `19f3bdee…`）核对替换草稿、文件多选、重名冲突、归档重开及五个文件字节。恢复后再次移除 alpha.lua，用 beta.lua 的内容占用原位置，再单选「另存找回」为 alpha_copy.lua，读回确认新文件是原始 alpha.lua，现有 alpha.lua 仍为占位内容。强停重开后两个草稿和宽屏文件树均可用。
- 定向测试见 [ProjectMovesTest](../../apps/ide/src/test/java/com/nekolaska/ide/ProjectMovesTest.kt)、[EditorFileBatchTest](../../core/workspace/src/test/java/com/nekolaska/io/EditorFileBatchTest.kt)、[ProjectReplacementTest](../../apps/ide/src/test/java/com/nekolaska/ide/ProjectReplacementTest.kt)、[DraftJournalTest](../../core/workspace/src/test/java/com/nekolaska/io/DraftJournalTest.kt)。外部改写、目录替换、失败回滚、进程重开、后写修订保护和旧名复用按各用例范围解读。共享存储权限中断、设备断电及真实多窗口竞态仍缺完整设备证据。

## 2026-12-18 工程快照、工作台与规模验证

证据目录 `D:/NeLuaJ-Test/preview-1218/workbench/`。JDK 21、离线 Gradle、API 34 x86_64 只读 AVD、1536 MiB，MemTotal 1505432 KiB，独立 ADB 端口 5068。项目用[规模夹具](../../tests/runtime/pipeline/SCALE.md)在新目录生成，按目录放入模拟器，传输校验使用 `exec-out` 读回配置的原始字节。未用本轮样本验证 ZIP 导入。历史 `scale-check.log` 是首次文本换行断言失败，以 `scales.log`、`api-device-run.log`、`draft-run.log` 为准。

**最终 Debug**：`vm-api.apk` SHA-256 `4f75901814eb18392d0468f5a10b7035ed89bfb551720d1628de7beb3dc4cc5a`；`hybrid-api.apk` SHA-256 `5da184dc4d852794ab8b9356e9fc936136d07aab62bb25184d5116b9d54d7a35`。两个变体和三档模板通过审计。IDE 153 项无失败、无跳过。此前合稿同轮验证 phone-build 6、pack-ui 27（两个变体各一次）、runtime-host 161、runtime-async 14、PhoneBundleTest 10 项；补充副作用断言后 ModuleBundleTest 7 项通过，覆盖生成方法报错后仅一次调用、显式重试和缓存命中。界面微调后另跑 PackPresentationTest。Python 审计 12 项、上游映射、手册和文档检查通过。未执行远端 CI 或正式签名。

**用户操作**：最终混合 Debug 从编辑器查 `TextView`、筛选 `setText` 重载、点复制导入；Lite 工程查 `MaterialButton` 显示需要 material。工程查找命中 `validate.lua:2:32`，打开并执行返回命令，检查打包摘要展开/收起、输出只看错误和重置。另从输出面板切到查找，把选中的 `Required` 改成 `Missing`，不保存就运行及打包，打包前后读回的源文件字节均未改变。内置运行和强停 IDE 后的独立 APK 都显示 `Missing`。运行报告、打包摘要与独立包复算的用户代码 SHA-256 同为 `956f3a971c238ae318955813df8f8518ee503325bbf003bd0c59296e70a2ac13`，不同于原始中型工程。`draft.apk` SHA-256 `04c4cacaabc0630d11ef9d97352e0c40830cd61855b70453dab67ee7bc2f7ea2`。

**规模验收**：在 API 浏览、折叠行视觉及手册更新前使用 `hybrid.apk`（`df5ec16659ceb0af22854cd200edf4930ba303f553cf7800530ea9687e7b9f87`），同一 IDE 切换自动与显式空清单。三组均验证空输入 `Required`、Alice 结果、打包及独立安装后强停 IDE 再跑；[用户代码摘要](../../tools/runtime-audit/README.md#用户代码摘要)由三处核对。129 模块在编辑器提示「模块超过 128 个」，重新打开中型工程仍能运行。确认页取消后可以返回；320dp 宽、1.3 倍字体、深色下确认页可见两个操作。

| 模块 / 策略 | Alice | 用户代码 SHA-256 | 含界面操作秒 | 打包进程 RSS 采样最高 KiB | 系统可用采样最低 KiB |
| --- | --- | --- | ---: | ---: | ---: |
| 32 自动，1 个 DEX 模块 | Accepted 406 | `c5ee4df64e78e42c43d38765c28706c876623385c0ab4a0a41368e6b46f71cba` | 14.57 | 174020 | 421392 |
| 120 自动，1 个 DEX 模块 | Accepted 6786 | `aac8ee592a179d84cbe7c340b8b19af5eceaf9425bd09471175d5abc5d45196a` | 12.75 | 240780 | 367904 |
| 120 强制 VM | Accepted 6786 | `23d540ea1dd073f9433061f776cef7e40df98e1cf82a1720f9aaf68da4fa988e` | 12.38 | 231348 | 370952 |

120 模块包含 1535208 字节 Lua 和 4 MiB 文本资产，长文件使用注释填充。采样从查找开始按钮到安装入口出现，间隔 300 ms 加 ADB 开销；包含 UI 自动化、首次密钥等差异。记录用于复核能否完成，不用于推断后端性能。未覆盖高复杂度 AST、系统强杀、重建时的系统对话框回调和进程 PSS。

## 2026-12-18 签名替换与低内存方法入口验证

补齐 OpenJDK 声明入口后的非插桩 Debug：`vm-notices.apk` SHA-256 `870be77755bf838158d3967e80374064f502a46798c5e6a099c2ab5c5ac235c9`，`hybrid-notices.apk` SHA-256 `08590ff059230f108a2b2f71a7e4b16009d746b227228e4b087d2a3d298c0e2b`。两包声明与三档模板审计、ThirdPartyNoticeTest 通过。另在全新 1536 MiB AVD 环境安装 VM 版，首次打包生成 PKCS12，强停 IDE 再打开并打包。两次证书一致、成品逐字节相同（SHA-256 `34b285dfa8bd49bc94a413496cbd6b1f9d135934db27da032204e0cb991ac82c`），首次安装与覆盖安装均成功。见 `fresh-measure.log`。下表内存与方法入口证据来自补声明前的构建。

证据 `D:/NeLuaJ-Test/preview-1218/signing/`。新版只使用 Google Maven apksig 9.5.3、Bouncy Castle 1.80.2 和旧实验 JKS 只读恢复代码。两个 Debug 变体各通过 phone-build 4 项、pack-ui 24 项，审计测试 12 项通过。首次 JKS 测试的证书字符串仅大小写不同，归一化测试期望后通过。APK 审计拒绝旧扩展、Spongy Castle 和用户应用中的签名依赖。

Android 14 x86_64 只读 AVD，1536 MiB，实际 MemTotal 1505432 KiB，dalvik.vm.heapsize 576m。使用无文件头的 Probe26 副本。上一轮 VM Debug 首次生成测试身份，随后新版 VM、混合和探针 IDE 覆盖安装。四次实验签名证书一致，所有成品均成功覆盖或首次安装。替换前后 VM 成品的 SHA-256 均为 `36f8e55429d5a55bea2694378627fa38e1254de39e781b3a621355b9e62e7805`。混合成品 `57bdf0b56870c772f4c264eb292bfa3c7c8175efcf2b2edc984eb9bd2548fd59`。

| 普通 Debug | IDE SHA-256 | 打包进程 RSS 采样最高 KiB | 系统 MemAvailable 采样最低 KiB | 含界面自动化秒数 |
| --- | --- | ---: | ---: | ---: |
| VM | `d81ad92d97128dde45923c0fbc49ab24c7e35b591131c951852daca05ff0032f` | 185764 | 477668 | 7.28 |
| 混合 | `b46c166d4cff3e9f94268828c5486687c0262d164e678f48de886aa7728ef0cf` | 185956 | 462504 | 10.12 |

仅在开始打包到显示安装按钮之间采样，间隔为 300 ms 加 ADB 耗时。RSS 含共享页，不是精确峰值或全应用 PSS。单个小工程在受限内存下成功，不覆盖系统强杀或极限工程。

[测试探针](../../tests/runtime/pipeline/probe26-entry.patch)仅在专用编译器构建临时使用，恢复后复核源文件摘要。探针 IDE `0a79bd3aa908ac53e1e1c4d249b3d3a527d6fd43670bad05e0a0794f66ba7064`，探针成品 `f1820c1c77033356ea81cb82feeed243765a2830f8b8159f51a50b3e38cf0235`。`measure.log` 中内置运行 PID 4578、强停 IDE 后独立应用 PID 5241 的 `Chunk_2f41fa0814053a0c9771c689d9f2d44e_Dynamic.fn0` 入口均为启动 0、空输入 1、Alice 2；结果依次 Required、Accepted。VM 对照均为 0，业务结果相同。独立应用 classes3.dex 反汇编确认日志、if-eqz 与两个业务字符串同在 fn0。仍需另验同名未保存模块替换、失败不重跑与大工程压力。

## 2026-12-18 上游编译器和实验签名收敛

`D:/NeLuaJ-Test/preview-1218/provenance/`，同一工作区、JDK 21、离线构建。上游 [R8 JAR 与映射](19-d8-toolchain.md)校验通过，8106 个类均有映射记录。`test_native.py` 12 项通过，两个 Debug 变体各通过 phone-build 4 项和 pack-ui 23 项，无跳过。覆盖实验 JKS 事务恢复、缺失时拒绝轮换、证书不一致拒签和 PKCS12 重签后 V1 标识替换。三档模板与上批摘要相同，混合版不含 SDK 包装类。未使用正式签名，未执行远端 CI。

- `vm-final.apk`：19 DEX，16775 类，SHA-256 `c1f80ca909368a098f0f317df27f3337c21230bc694514f44281bbcede0474f9`。
- `hybrid-final.apk`：22 DEX，31814 类，SHA-256 `71735fa5a4f125a44d41b5e241ad76ef024743adfdaa3667a7f0f8677b6cc870`。

Android 14 只读 AVD：在独立 ADB 端口用同一 Probe26 先后完成 VM 和混合版打包、同版本覆盖安装。停止 IDE 后两份独立应用均启动，空输入点击 CHECK 得到 Required。两份 APK 均通过应用审计，SHA-256 分别为 ad41132227e8baca8163f94ed145cf71eb97740a4e5f632fc8d8cce58236f186 和 22349219bfc88010f94cd79eba66d9281288267c17a5485f486863e84f0a1316。未插桩验证实际方法入口。

## 2026-12-18 单包打包确认与发行输入

主仓 `96725f1` 加本机未提交工作区，JDK 21，证据目录 `D:/NeLuaJ-Test/preview-1218/`。`verify.ps1` 串行构建内测混合版和 VM Debug，分别保存产物。首轮 VM 遇到缺 D8 先于编译锁报错，调整为打包确认页提前检查显式 AOT、执行层仍按原占用顺序处理。首次常驻进程占用临时 JNA DLL，最终用 `--no-daemon`。两轮最终构建均成功，每个变体 phone-build 4、pack-ui 22 项，VM 另有 native-ide 141 项，均无失败或跳过。含冲突副本前 64 字符相同、另存正文不同的恢复用例。`test_native.py` 12 项、SDK D8 复核、两版 IDE 及三档模板审计通过。离线手册和文档清单通过。

| Debug 样本 | SHA-256 | Probe26 打包结果 SHA-256 |
| --- | --- | --- |
| VM | `12626dd9a7ef0ad68c41fa41e42ba0ce5b104425b0ccbb1f03f133ce152bc137` | `fd3598e43154bde9db4eaa7247d51c30c7bb5fa3228eaa54b014dcb646df8f23` |
| 混合内测 | `101395ef5e242d4d9e6d16dd4c88673b21c81384330153f0f4c9b3d98e650122` | `b9b792ff53c16c099a655a3459ec4602e74cdaf2390a349fb988d0780ce6a0d4` |

Android 14 只读 AVD，`device.ps1` 和 `device.py` 使用同一份 Probe26。两版从编辑器打开确认，核对编译策略、开始打包、展开收起摘要和查看模块报告。VM 另验取消后重试、从导出选择器和安装授权设置返回。直接取回打包器缓存 APK 做 `--application` 审计：VM 2 DEX / 891 类，混合 3 DEX / 892 类，报告显示 `validate.lua` 入 DEX。未用本轮包实测完成系统安装或文件导出、编译错误返回、独立冷启动、实际方法入口或低内存。未构建正式包，未执行远端 CI。
