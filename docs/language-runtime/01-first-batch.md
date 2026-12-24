# A 阶段 · 用一个扩展语法检验候选内核

> 历史选型与复现记录。后续工作以[首次预览目标](07-preview.md)为准。

[总览](README.md) · [选型依据](02-compatibility.md)

本页保留 A 阶段的上游原版对照。后续本地修复见[语言模块与本地内核](06-1215.md#2026-12-15-语言模块与本地内核)。使用同一检出目录和 `-LocalOfficialOnly` 可单独验证本地核心与上游测试资源。

**首批问题**　已有的 LuaJ++ 工程表达式，能否通过当前语法树安全地转换成标准 Lua，在候选内核上得到相同结果，并把报错定位回原文？先只验证局部变量的 `+=`。它能同时检验名称绑定、求值顺序、运算符语义和源码映射。

## 实测结果

2026-12-15，Windows，Microsoft OpenJDK 21.0.12.1，Gradle 9.7.1。[上游固定提交](https://github.com/zhihulite/luajvm/tree/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d)，MIT。只编译 core 的 Java 源码，不执行上游 Gradle 插件，不引入 Maven 仓库。测试脚本见 [probe.ps1](../../tests/runtime/probe.ps1)，原始记录在 `D:/NeLuaJ-Test/runtimeA/`。开发机的绝对路径不作为仓库依赖。

| 固定样例 | LuaJ++ 原文 | luajvm 原文 | luajvm 展开或临时对照 | 解释 |
| --- | --- | --- | --- | --- |
| 同名局部初始化 | 5 | 5 | 无需展开 | 初始化式读取外层 |
| 多返回 | 1, nil, 3, nil | 同左 | 无需展开 | 四项，保留尾 nil |
| 两次调用累积顺序 | 3, "12" | 同左 | 无需展开 | 只验证标准表达式 |
| 乘法右值、方言矩阵、内层遮蔽三例 | 14、3、1 | 加载拒绝 | 14、3、1 | 非标准运算符须先展开 |
| 中文及 emoji 注释、CRLF、nil 加法 | 第 3 行运行错误 | 第 3 行加载拒绝 | 第 3 行运行错误 | 映回原文第 3 行，不推测列 |
| 残缺右值、成员、索引、全局目标 | 仅检查 | 不执行 | 不生成 | 严格入口拒绝或返回不支持 |
| [任务队列](../../tests/runtime/async.lua) | true | true | 无需展开 | 同步与排队完成、重复、异常、取消及迟到 |
| Java 点、冒号、取出方法 | 成功、失败、成功 | 均成功 | 同候选原文 | 对应写入 dm 和 dcm |
| pick(int/long) 单独传 4294967297 | long 4294967297 | 同左 | 同左 | 冷调用一致 |
| 先 pick(1) 再传大整数 | int 1，long 4294967297 | int 1，**int 1** | 绕过缓存后与旧桥一致 | 参数类相同，数值范围不同 |
| StringBuilder 先追加 1 再追加大整数 | U+0001 后接 4294967297 | "11" | 绕过缓存后为 "14294967297" | 旧桥小整数转字符，候选热调用截断 |

**决定**　进入隔离 B 原型。保留上游编译器和 VM 作为候选，Java 桥必须单独评审。脚本断言能够复现固定提交上的截断，并在第二个 JVM 只覆盖临时编译的 JavaMethod，验证禁用命中后恢复正确签名。运行成功表示反例得到复现，生产代码没有打补丁。

### 复现

在本体根目录用 PowerShell 7 运行。文件夹已存在且提交一致时跳过 clone 和 checkout。可用 `-OfficialOnly` 单跑上游聚合入口，省略 `-Official` 只跑项目对照。

```powershell
$repo = 'D:/NeLuaJ-Test/runtimeA/luajvm'
./tools/with-test-temp.ps1 git clone https://github.com/zhihulite/luajvm.git $repo
git -C $repo checkout --detach 5ab07663c5cec6866caf2f7fb2b5e101cd008a7d
./tools/with-test-temp.ps1 pwsh -NoProfile -File tests/runtime/probe.ps1 -Checkout $repo -Official
```

- `official.log` 用 javac --release 21 编译主源码和测试源码，复现上游 officialAllTests 的 RunLuaFile、120 秒、断言及六项 luajvm 参数。5.5.1-tests 聚合入口输出 final OK。保留 T 库和 `_port=true`，跳过 CLI 和平台相关片段，日志列出 files.lua 和 %a 修饰符未测。未运行全部上游门禁、C 对照或 ART。
- `dual.log` 记录本体 465 项 JVM 测试及 [RuntimeProbe](../../tests/runtime/RuntimeProbe.java) 的独立进程结果。通过 [临时 init 脚本](../../tests/runtime/probe.gradle) 取实际测试类路径。旧 Android JAR 缺 JVM 栈映射帧，混合对照进程与本体单测同用 `-noverify`，上游独立套件未用该参数。每例新建 Globals，候选在 finally 关闭，旧环境随进程释放。使用文本流加载与显式多返回调用，候选的 Globals.load(String, String) 会立即执行，不可用于只编译检查。
- 旧 JAR SHA-256 `1f9a89b40319f84627074ff0324436cbb19dd2be67014e88858d566c89b9d355`。由 [RuntimeJarPatch](../../gradle/runtime-patch/src/main/java/neluaj/build/runtime/RuntimeJarPatch.java) 处理指令、闭包、编译器、编辑器、Globals 和 LuaTable，过滤 25 个类，由本体源码接管 12 组字符串及 JSE 类。实测装载过滤后 JAR 和应用 classes.jar，具体范围见 [LuaJRuntime](../legacy/LuaJRuntime.md)。
- `frontend.jar` 由 Gradle 自带 Kotlin 2.4.0 编译器仅使用标准库编译 LuaToken、LuaAst、LuaAstParser、LuaAstBindings、LuaAstIndex。A 阶段的布局分词、会话快照和严格编译检查留在原工程。[展开器](../../compiler/application/src/main/kotlin/com/nekolaska/editor/LuaLocalLowering.kt) 当时仅在测试源集，后续已迁入 compiler 模块，拒绝函数调用等复杂表达式。现有预算覆盖 UTF-8 字节与词元数量，解析器内部深度耗尽仍可能与语法拒绝合并。后续再拆细失败原因。

## 并行前约定

输入包含样例 ID、源码、虚拟文件名和方言。输出分别记录解析、严格检查、代码生成、加载、执行的状态，区分拒绝、未支持、超预算与运行错误。返回值记录数量、顺序、类型和值，保留中间和尾部 nil。另记副作用顺序和原始错误区间。

### A1 · 旧行为与差异测试

- [x] 使用当前构建实际装载的补丁后 LuaJ++，记录原 JAR 哈希、补丁和源码接管范围。见[运行时维护说明](../legacy/LuaJRuntime.md)。
- [x] 复用 [LuaDialectMatrixTest](../../legacy/app/src/test/java/com/nekolaska/editor/LuaDialectMatrixTest.kt) 与 LuaAstDialectTest 的源码数据，原有测试保持只编译。另建独立执行夹具，只运行手写白名单正例，每例独立环境。用户工程、模板和未保存缓冲不进入执行器。
- [x] 同一标准 Lua 输入分别走两个引擎。扩展输入分别走旧引擎原文、候选原文、候选展开后三条路径。记录实际结果，避免将候选直接拒绝扩展语法误判为 VM 故障。

### A2 · 前端与展开器

- [x] 先画出 [LuaAstParser](../../language/frontend/src/main/kotlin/com/nekolaska/editor/LuaAstParser.kt)、[LuaAstSnapshot](../../ide/editor/src/main/java/com/nekolaska/editor/LuaAstSnapshot.kt) 到 [LayoutSource.Token](../../ide/editor/src/main/java/com/nekolaska/layout/LayoutSource.kt) 的依赖。试用只读视图或抽出最小公共类型，保持布局字面量校验。先在同一 Kotlin 编译单元收拢 internal 类型，再验证纯 JVM 边界，避免每次输入复制整份 token。
- [x] 保留 [LuaAst](../../language/frontend/src/main/kotlin/com/nekolaska/editor/LuaAst.kt) 的左闭右开 token 区间，统一映射到原文 UTF-16。编辑修订、请求预算和缓存仍归 [LuaAnalysisSession](../../ide/editor/src/main/java/com/nekolaska/editor/LuaAnalysisSession.kt) 及调用方管理。覆盖 EOF、CRLF、中文和代理对。
- [x] 仅在严格解析完整、目标绑定到可写普通局部变量时，把 `x += expr` 展开为 `x = x + (expr)`。按节点生成，保存生成区间到原文的映射。括号保持右侧优先级。全局、索引、成员、恢复节点和未知扩展明确拒绝，不做正则替换。
- [x] 将中间源码交给候选编译器。检查运行错误能否映回用户行。若引擎只提供行号，只报告原文行，禁止伪造精确列。当前方案仅验证可行性，不能据此宣称完整兼容。

### A3 · 候选引擎与依赖审查

- [x] 锁定上游提交，记录许可证、来源、JDK、构建命令和测试条件。隔离构建 luajvm-core，先检查脚本和依赖。正式工程暂不配置新 Maven 仓库，不引入其 Android UI。
- [x] 复现上游核心测试，标明官方套件版本、运行参数、跳过项及失败原因。提供最小的编译、加载、执行、释放接口，与 A1 共用输出格式。A3 不修改编辑器文件。
- [x] 记录 Java 互操作公开入口、协程线程配置和 Android 兼容层依赖。若构建受阻，交付具体阻塞证据，A1、A2 继续用现有引擎验证标准展开结果。

## 最小样例

以下为首批预期，实测见上表。负例只检查解析和生成。运行错误通过单独授权的固定测试样例触发。

| 输入 | 检查点 |
| --- | --- |
| `local x = 4 local x = x + 1 return x` | 标准对照返回 5，初始化式读取外层绑定 |
| `return 1, nil, 3, nil` | 返回数量为 4 |
| `local x = 2 x += 3 * 4 return x` | 旧原文和展开结果都应为 14 |
| `local x = 1 do local x = 4 x += 2 end return x` | 外层仍为 1 |
| `local x = 1 x += (2` | 编辑器可恢复，编译入口拒绝 |
| `obj()[key()] += rhs()` | 当前拒绝。未来须验证接收者、键和右侧各求值一次及其顺序 |
| 首行含 emoji 注释，第二行 `local x = nil`，第三行 `x += 1` | 受控运行错误映射回第三行，保留生成代码位置供排查 |

## 收口

按[维护说明](../legacy/MAINTENANCE.md)串行运行受影响的 AST、绑定、方言、分析会话及新增对照测试。涉及布局分词时补跑布局测试。大文件和隔离构建放到 D:/NeLuaJ-Test，沿用 tools/with-test-temp.ps1。A 阶段不要求设备或 APK。

交付一张结果表，列出提交与环境、输入、旧原文、候选原文、展开后、位置映射、差异解释。只有标准样例可复现、局部展开一致、失败路径可靠且依赖可隔离，才建议进入 B。若只有展开失败，先区分前端问题与内核问题，避免直接转向重写 VM。
