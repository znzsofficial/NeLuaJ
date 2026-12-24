# 前端、IR 与执行后端

[总览](README.md) · [方言与类型](03-language.md) · [编译器实现说明](../../compiler/vm/README.md)

## 分析与兼容展开

**2026-12-23 第一批完成。** [容量反例与测量](06-validation.md#前端分析与兼容输出) · [回归入口](../HANDOFF.md#本次压缩后的源码入口)。原稿和生成文本分别按 UTF-8 字节计量；位置使用 UTF-16 偏移。

- [ModernLua.analyze](../../language/frontend/src/main/kotlin/com/nekolaska/language/ModernLua.kt) 解析原稿，检查导入、重复形参、默认值依赖、变参和清理跳转。`ModernCleanup.Analysis` 提前检查作用域，保留兼容输出所需的函数体索引。原始大小、词元、嵌套与各后端预算继续生效。
- [NeLuaSource.checked](../../language/frontend/src/main/kotlin/com/nekolaska/language/NeLuaSource.kt) 按需做类型检查。`ModernTypes.Declarations` 将原稿词元与等长 `editorText` 交给 [LuaTypeHints](../../language/frontend/src/main/kotlin/com/nekolaska/language/LuaTypeHints.kt)。仅在投影词元间隙读注释，按 AST 声明关联；默认值、插值和类型声明内被屏蔽的注释不外泄。旧编辑入口仍校验词元拼写，残句使用独立样本。
- `Preparation.prepare` 与 `LuaLocalLowering.check` 只需原稿分析和绑定。直接 VM 与动态 Class 均不请求展开。`Result.expand()` 首次调用才由 [ModernCompatibility](../../language/frontend/src/main/kotlin/com/nekolaska/language/ModernCompatibility.kt) 组织替换、生成文本和位置映射；无需改写时直接复用等长投影。默认值和插值在编辑投影中隐藏，兼容生成保留可执行表达式。
- `NeLuaSource.preview` 请求现代语法展开；[LuaLocalLowering.render](../../compiler/application/src/main/kotlin/com/nekolaska/editor/LuaLocalLowering.kt) 还先改写复合赋值、循环跳转，分析中间文本并组合映射。合成片段无可信列号时返回空。展开超过 128 KiB 时 `Expansion.code` 为空，预览报告容量错误，兼容编译返回 `TARGET/LIMIT`，不改变原稿诊断。旧 `Result.text` 只适合已知展开成功的调用。

## JVM 调用计划与发射

2026-12-24，[第三批验证记录](06-validation.md#jvm-调用计划与发射)。[DynamicClassEmitter](../../compiler/jvm/src/main/java/com/nekolaska/compiler/DynamicClassEmitter.java) 仍组织函数、表达式与语句的指令序列，维护当前方法的临时槽、行号及异常处理。直接 VM 的寄存器和关闭指令保持独立。

- [ClassCapabilities](../../compiler/jvm/src/main/java/com/nekolaska/compiler/ClassCapabilities.java) 为选编策略与发射器共用的容量、宿主和运算规则提供入口。`LuaDescriptors` 集中调用所需的运行时描述符。
- [JavaCallPlan](../../compiler/jvm/src/main/java/com/nekolaska/compiler/JavaCallPlan.java) 按调用节点选择普通 Lua、集合适配或已知签名守卫。[CallEmitter](../../compiler/jvm/src/main/java/com/nekolaska/compiler/CallEmitter.java) 发射点调用、冒号与安全调用。先读取成员，再求值实参，最后由运行库核验真实方法；安全调用遇 nil 跳过实参。模块短字符串池不保存接收者。
- [NumericPlans](../../compiler/jvm/src/main/java/com/nekolaska/compiler/NumericPlans.java) 按原有发射次序记录叶函数、只读别名和数值候选，维护每模块 32 个直接调用与 12 个循环优化名额。[DirectCallPlan](../../compiler/jvm/src/main/java/com/nekolaska/compiler/DirectCallPlan.java) 判断固定参数、开放尾项、最多四层末参数调用链及变体顺序。选中后先扣预算再发射实参，守卫失配保留原始元组。
- [LexicalSlots](../../compiler/jvm/src/main/java/com/nekolaska/compiler/LexicalSlots.java) 按函数管理声明和捕获槽；[CleanupFlow](../../compiler/jvm/src/main/java/com/nekolaska/compiler/CleanupFlow.java) 在 `ProtectedFlow` 展开后计算守卫需求、跳转两端的 defer 深度和清理数。迭代器第四值仍由 `ForEnd` 关闭。

### 尚未统一的部分

[VmEmitter](../../compiler/phone/src/main/kotlin/com/nekolaska/compiler/VmEmitter.kt) 从绑定语句、[ProgramMetadata](../../compiler/application/src/main/kotlin/com/nekolaska/compiler/ProgramMetadata.kt) 和 [VmCleanup](../../compiler/phone/src/main/kotlin/com/nekolaska/compiler/VmCleanup.kt) 生成寄存器指令。JVM 侧另用 `FlowGraph` 和 `CleanupFlow`。可共享捕获、退出边和求值顺序的约束，两侧的物理槽位、跳转、异常表和关闭指令仍须按各自后端验证。

后续只在变更相关指令时拆分计划与发射。每次先固定调用次数、尾部多值、闭包捕获、清理和异常行号反例。纯结构搬移复用[八组产物对照](06-validation.md#jvm-调用计划与发射)，功能变化以 VM/JVM 执行与调试位置为准。保留现有模块边界；统一 Pass 管线和全量 SSA 均未实现。参见[原规划对照](24-post-a8-plan.md#原始架构十项目标对照)。

## 前端拆分顺序

Standard 的旧布局读取器与语言模块共用 `language/frontend/src/lexer/kotlin` 下的两个词法源文件。完整语言模块、APPLICATION 前端、Java 签名规则和 NeLua 布局渲染器只接入 IDE 变体。检查 APK 边界时也要检查依赖 JAR 带入的类，单独排除应用源码无法阻止这些类进入 DEX。

1. 已抽出 [LuaToken](../../language/frontend/src/lexer/kotlin/com/nekolaska/language/LuaToken.kt) 只读视图。`LayoutSource.Token` 直接实现它，保留布局所需的行列和字面量校验。现有词元列表原样传给 `LuaAstParser → LuaAst → LuaAstBindings`，节点使用左闭右开的词元区间，词元起止位置按 UTF-16 计。编辑器侧 `LuaBufferTokens → LuaAnalysisSession → LuaAstSnapshot` 继续拥有修订、缓存、增量复用和容错入口。编译实验不读这些缓存。
2. [LuaLexer](../../language/frontend/src/lexer/kotlin/com/nekolaska/language/LuaLexer.kt) 已从布局读取器分离。布局和源码分别保留字面量及预算策略。维护方言差异时，用标准模式下的 `local continue = 1`、Lua 5.5 属性和旧工程的 `continue` 语句验证保留字和语法差异。NeLua 使用现代解析入口，标准模式由目标编译器检查。
3. 局部扩展入口只接受完整树和明确绑定。[局部展开器](../../compiler/application/src/main/kotlin/com/nekolaska/editor/LuaLocalLowering.kt) 负责范围检查和映射，[LuaCompiler](../../compiler/vm/src/main/java/com/nekolaska/compiler/LuaCompiler.java) 接受虚拟文件名、方言和正文，使用裸状态按文本模式编译并导出带行号的字节码。标准模式直接由目标编译器检查，不先按旧方言改写。保留原文与生成位置，行号不能推导出列号。名称相同不等于绑定相同，补全推断不得改变运行语义。
4. 用同一份绑定和控制流事实支持编辑器空值、拼写、不可达、参数及类型检查。编辑环境允许残缺，编译环境拒绝残缺。编辑器和编译器已共用 language 模块，后续避免复制 AST 或另建一套分析器。

## 编译器与多后端

[执行决策](16-execution.md)确定新版手机工程按模块自动选择 VM 或 JVM Class，试运行和打包共用计划。自动路径还可提取符合条件的函数或同步调用组。协程页与原生主线程采用不同的选编边界。Legacy 由封存版承接。

```text
标准 Lua → 仅校验文本输入 → 标准 Lua 目标编译器
NeLua 子集 → 完整 AST → 语义检查、绑定 → 结构化 IR
    ├─ VM 兼容对照 → 展开源码与位置映射 → Lua 5.5 字节码 → 解释执行
    ├─ 手机 VM 主路径 → 寄存器与指令 → Prototype → LuaChunk.dump → 解释执行
    └─ 同步动态 Class 后端 → JVM 字节码与调试信息 → 桌面 JVM 或 D8 → DEX
```

**现阶段采用小范围结构化 IR。** [CompilerInput](../../compiler/application/src/main/kotlin/com/nekolaska/compiler/CompilerInput.kt) 明确区分未解析的标准文本和已绑定的局部程序。后端需要的每个局部变量都有本次编译单元内的声明偏移，重名变量分开处理。语句保留作用域、声明前的初始化顺序、存储、返回列表和 UTF-16 源区间。已加入局部具名函数、递归、闭包捕获、调用、比较、条件分支与 while 循环。`x += y` 在 IR 中是读取 x、加上右值并写回同一绑定。另存的展开位置仅供 [Lua VM 后端](../../compiler/vm/src/main/java/com/nekolaska/compiler/LuaVmBackend.java) 保留原文注释与行号。

### 结构化类型与绑定 IR

**2026-12-23 第二批。** [验证记录](06-validation.md#结构化类型与绑定-ir) · [执行契约](16-execution.md#函数级-aot-与直接调用)。

1. [LuaAstParser](../../language/frontend/src/main/kotlin/com/nekolaska/editor/LuaAstParser.kt) 在原稿标注语法内直接构造 [SemanticType](../../language/frontend/src/main/kotlin/com/nekolaska/language/SemanticType.kt)。`Nullable` 可包裹列表、字典、回调或名称，`Tuple` 只表示精确返回。类型表达式按声明偏移记录 UTF-16 范围，函数返回用形参右括号定位。原始拼写、规范名与源码范围分开保存，深度限制沿用原语法。
2. `ModernTypes`、`ModuleResults.Sequence` 和 `ModuleContracts` 传递类型节点及固定槽，开放尾部另存。`ModuleShapes` 按模块及导出名比较可变容器中可解析的结构引用，遇到私有或未知身份保持保守。形状只保留命名引用，不展开递归定义。编辑器区分具名结构、容器及回调，Lua 表不会由此变成 Java 数组。
3. [BoundTypeFacts](../../compiler/application/src/main/kotlin/com/nekolaska/compiler/BoundTypeFacts.kt) 按声明符号区分显式契约和已有稳定推断，保存返回契约、本地声明偏移及导入身份。`typeOf(value)` 按实际 IR 节点查询读取、常量等事实；同一源码范围的合成节点可有不同类型。未知表达式保持 `Unknown`。未触发类型检查的脚本不额外跑编辑器推断。分区复用事实，不保留 AST、编辑器模型或被移除的函数体。
4. `numericHints` 从显式非空 `integer`、`float` 声明产生，仍须核实运行值。`ValueKind.FLOAT` 独立于 `DYNAMIC`，`LeafShape` 和 `NumericReduction` 只接受已知数值常量；直接 VM 和动态 Class 仍按运行时词法规则解码。主线程策略、LightTask 限制和自动选编范围不变。

尚存的字符串接口包括展示、LuaDoc、部分表字段摘要和基础运算。`SemanticType.of` 为旧接口提供转换，复合拼写复用原有标注语法。未增加新类型语法、完整跨模块回调检查或通用静态证明。

**应用方言**　[卡片模块](../../samples/lua-cards/README.md) 通过 APPLICATION 进入同一绑定 IR。编译期遍历嵌套函数中的静态 `require`，纯类型导入不会增加运行时依赖。宿主读取、表操作、多目标赋值、匿名闭包、动态下标、冒号方法及 `await` 均有对应 IR。隐式 self 按声明位置绑定，挂起点记录结果数量语境。具体见[编译器契约](../../compiler/vm/README.md#应用模块编译)。

**扩展门槛**　[编译器说明](../../compiler/vm/README.md) 记录局部调用的单值截取、末尾开放与丢弃。嵌套函数按声明身份逐层传递捕获单元。以 VM 的参数顺序、尾 nil 以及成员接收者、下标和右值的求值次数为对照。循环跳转、异常清理与可挂起调用需要显式退出语义。保留已有优化分析，暂不引入全量 SSA。

[JVM 后端](../../compiler/vm/README.md) 用 ASM 直接生成独立 Class，保留源文件名和语句行号。整数路径对可证明为整数的程序生成 `run()J`。八个样例已经过 JVM 与 Android 对照，含局部函数自递归和循环分支。动态值路径已用独立 [Android 探针](06-1215.md#2026-12-15-手机端编译与独立安装)对照混合值和 Java 调用。Class 的 ABI、方言版本和产物识别仍需稳定。后续对照返回数量及顺序、副作用、异常位置、体积与 ART 启动成本。

## 后端实现现状

动态 Class 后端已实现表字段和下标写入、混合多目标赋值、复合赋值、可变参数和顺序表尾项多值展开。while 和 repeat 支持嵌套的 break、continue，repeat 条件可读取本轮局部变量。同步闭包支持共享捕获、递归和跨层引用。动态 Class 支持[同步泛型循环](16-execution.md#同步泛型循环)、[defer](16-execution.md#同步-defer) 和 [try](16-execution.md#同步-try)。挂起及未支持路径保留 VM。LightTask 仍是独立原型。手机新版使用单 IDE 和内置打包器，省略 `jvmModules` 时自动选择；协程页也可[指定 JVM 模块](../manual/phone-project.md#指定-jvm-模块实验)。

[直接字节码后端](../../compiler/vm/README.md#直接生成-vm-字节码)已接入工程检查、输出和 Bundle 导出。桌面 `--direct` 显式选择整个工程的后端，复用 APPLICATION 绑定、模块依赖和产物版本。已支持泛型循环、插值、空安全多返回以及带清理的控制流。手机端按[新版单包](09-project-build.md#新版单包)工作，旧 [IDE 与 Builder 双包交接](09-project-build.md#双包交接协议)只作历史对照。

[直接发射器](../../compiler/phone/src/main/kotlin/com/nekolaska/compiler/VmEmitter.kt) 与桌面编译器共用 [绑定输入](../../compiler/application/src/main/kotlin/com/nekolaska/compiler/CompilerInput.kt)。单个开放结果的普通或冒号调用可复用尾调用帧。保护回调、迭代器关闭槽及 defer 仍保留返回清理。动态 Class 已支持嵌套解构、循环局部槽回收、数值 for 和同步泛型 for。[BackendParity](../../compiler/vm/src/test/java/com/nekolaska/compiler/BackendParity.java) 在独立 VM 状态下比较基础结果元组，副作用及异常位置仍需专门样例。

[FlowGraph](../../compiler/application/src/main/kotlin/com/nekolaska/compiler/FlowGraph.kt) 按函数将绑定语句降为有序控制流指令。分支直接引用操作下标，末尾下标表示隐式返回。动态 Class 将目标翻译为 JVM 标签，并结合词法作用域计算临时槽和离开时的清理数量；[ProtectedFlow](../../compiler/jvm/src/main/java/com/nekolaska/compiler/ProtectedFlow.java) 负责保护区。LightTask 将目标映射到可恢复的步骤编号。直接 VM 仍使用自己的寄存器和关闭指令。数值 for 的转换与浮点推进由 [NumericFor](../../runtime/core/src/main/java/org/luajvm/vm/NumericFor.java) 复用 VM 逻辑。

## 后端覆盖顺序

[正式路线图](../DEVELOPMENT_ROADMAP.md#当前工作顺序)负责排期，[运行时契约](16-execution.md#运行时契约)负责语义。下表保留早期分批的核对维度，用于回归审查；已有发射器支持的节点先做差异对照，避免重复实现。

| 顺序 | 先查什么 | 通过依据 |
| --- | --- | --- |
| 1 · 模块边界 | 比较 VM 加载器与生成类入口的参数、返回值、缓存和异常。区分模块顶层变参与嵌套函数变参 | 同一模块由 VM 和生成类调用时结果数量、尾 nil、初始化次数一致。入口无法传递的参数有明确拒绝原因 |
| 2 · 调用与闭包 | 对照 LuaJC 研究调用约定、共享捕获槽与控制流。覆盖闭包逃逸、递归、跨层写入和 Java 回调 | 与 VM 对照对象身份、调用顺序和副作用。每项差异都对应最小复现与适用边界 |
| 3 · 业务模块 | 从表单校验和已有工程提取分支、字符串、表读写与数值边界。对嵌套函数和间接调用保守判定 | 能力检查与实际发射一致。未知挂起能力有明确阻塞位置，合法模块仍可走 VM。发射失败作为缺陷报告 |
| 4 · 扩大覆盖 | 汇总真实工程受阻原因，再决定通用 for、混合表构造、异常清理和可恢复调用的次序 | 先补语义对照再扩大自动选择。只有模块粒度确实限制业务覆盖时才拆函数，性能优化需有同机基线 |

## IDE 接入顺序

1. **共享前端。** [application-frontend](../../compiler/application/build.gradle.kts) 提供 APPLICATION 绑定和 IR。手机端可直接发射 VM 字节码或 Class；桌面 CLI 单独维护。绑定错误与现代语法问题通过工程快照返回原文位置和原因。
2. **编辑与依赖。** [SourceSnapshot](../../ide/editor/src/main/java/com/nekolaska/editor/SourceSnapshot.kt) 关联真实缓冲和恢复样本；[ProjectAnalysis](../../ide/editor/src/main/java/com/nekolaska/editor/ProjectAnalysis.kt) 按工程与精确文本缓存单文件事实，工程检查按本轮依赖和草稿重新链接。旧词法消费者仍在使用，须验证残句和名称遮蔽后逐项迁移。
3. **现代语法。** [函数签名与返回元组](03-language.md#函数签名与返回元组)、[跨文件类型](03-language.md#跨文件类型)已有前端、编辑器和后端对照。后续按原生页面实际调用路径推进互操作。
4. **运行与导出。** [早期联合验证](../../tests/runtime/pipeline/README.md)记录双包路径。当前单包 IDE 内置打包器，试运行和导出共用工程快照协议、PhoneBuild 及选择策略，待补跨构建产物对照。电脑端仍可直接消费 Bundle。
