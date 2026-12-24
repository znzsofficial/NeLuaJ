# NeLua 如何运行和打包

2026-12-16 架构决策 · [当前实现与限制](#当前差距) · [函数级选编](#函数级-aot-与直接调用) · [Java 源码](#java-源码接入边界) · [当前可用功能](../manual/phone-project.md) · [后端实现](05-compiler.md) · [首版条件](07-preview.md)

**运行和打包共用编译器。** 自动模式先选择同步模块，再从保留 VM 入口的模块中选取合格函数生成 JVM Class，随后转成 Android DEX。其余 Lua 代码由 VM 执行。两条路径共用 NeLua Runtime，保留纯 VM 和协程页显式模块选编。

例如表单页面负责点击、等待网络和显示错误，可以留在 VM。它通过 `require` 调用的校验模块可以编进 DEX。改完校验规则，手机上点运行就应试到新规则。同一份工程打包安装后，断开 IDE 仍能执行相同逻辑。用户不需要拆文件来满足编译器，即使一个模块都不适合 AOT，合法工程也能全走 VM。

## 为什么这样选

| 选择 | 决定与代价 |
| --- | --- |
| 只用 VM | 保留为语义基准和完整性保障。只交付这条路径无法验证手机上的 JVM 编译目标 |
| 直接生成 Class | 主线。复用绑定 IR、ASM 和 D8，避免引入 Java 源码生成、二次源码编译和额外位置映射。代价是要维护动态语义、生成类接口和设备工具链 |
| 所有代码强制生成 Class | 暂缓。不能因为遇到挂起或复杂闭包就让整个合法工程无法运行 |
| 先转成可读 Java | 暂不做。导出便于人维护的 Java 工程属于另一项产品需求 |

这里的 AOT 指业务代码在执行前已生成 Class 和 DEX。最终如何执行 DEX 由 Android 系统决定。生成包装器后把整个函数交回 VM、不含业务逻辑的代理类、VM 自身位于 DEX，都不计入直接编译。允许生成的方法调用共享运行库处理动态运算、索引和函数调用。性能收益以实测为准。

**借鉴 LuaJC 的问题解法。** 已完成[调用、捕获与控制流的源码对照](17-luajc.md)。继续以自研绑定 IR 为输入，复用现有值模型。测量调用分配成本后再决定是否专门处理小参数调用和只读捕获。

## 当前差距

[RunPage](../../runtime/runner-shared/src/main/java/com/nekolaska/runner/RunPage.java) 与 [PhonePack](../../ide/packager/src/main/java/com/nekolaska/apk/PhonePack.kt) 各自调用 [PhoneBuild](../../compiler/android/src/main/java/com/nekolaska/compiler/PhoneBuild.java)，通过应用私有文件锁互斥执行混合编译。构建可复用缓存，运行和打包仍各自校验输入。[完整 IDE](../../apps/ide/build.gradle.kts) 要求 D8。无 D8 的内部构建将自动模式降为 Lua 全 VM，不能编译工程 Java 或本地类库。

| `jvmModules` | [默认协程页](../../core/host-contract/src/main/java/com/nekolaska/config/ModuleSelection.java) | 原生页 |
| --- | --- | --- |
| 省略 | `AUTO` | `OWNER_AUTO`，只选有界同步代码 |
| `[]` | Lua 全 VM | Lua 全 VM |
| 非空清单 | `EXPLICIT`，仅指定整模块 | 配置报错 |

[C1 返回与菜单](15-android-pages.md#c1-返回与宿主转发)保持同步；[L4 原生控件](10-host-interop.md#l4-与-c1-接续边界)沿用动态 Java 桥，成员缓存命中后仍逐次选择重载。[L5 组合、超时和取消](04-async.md#整组超时与主动取消)使用原生页 VM 事件栈。`GroupDeadline` 负责计时和取消请求票据，`Task.launch(group, callback)` 由页面推进。JVM 异步状态机尚未实现。

- [AutoClassPolicy](../../compiler/jvm/src/main/java/com/nekolaska/compiler/AutoClassPolicy.java) 从已绑定 IR 正向识别同步模块。按路径排序并使用模块数与源码预算，未选模块直接发射 VM 字节码，选中的 IR 留到全部依赖检查完毕后发射 Class。两边都不重新解析，失败不改选。入口模块始终保留 VM。普通页面接受发射器支持的循环、闭包、表、多返回、分支、数值 for、varargs 和一元 `#`；标准同步库与静态 `require` 可编译。PhoneBundle 在发射前从叶子确认依赖，循环或依赖 VM 的调用方自动保留 VM，显式清单不完整则报错。实际调用仍经当前 Globals 的 `require`，保留首次加载的路径返回值和缓存语义。同步泛型 for、`defer` 和同步 `try` 共用清理链；异步和页面接口仍留给 VM。原生页支持有界静态表及具名校验函数表，禁止加载依赖。原生页面另有限制：最多 64 个语句及表达式节点，参数、单次声明与值列表各至多 4 项，字符串拼写至多 64 个 UTF-8 字节，参数只允许与标量字面量判等或判不等。该限制控制单次调用，不能保证帧耗时。
- [PhoneClassCompiler](../../compiler/jvm/src/main/java/com/nekolaska/compiler/PhoneClassCompiler.java) 已能直接消费绑定结果。手机以动态 Class 为起点，独立整数样例的 `run()J` 不作为应用模块接口。
- [ModuleBundle](../../runtime/host/src/main/java/com/nekolaska/modules/ModuleBundle.java) 优先校验并调用 `public static Varargs run(Globals, Varargs)`。只有缺少该签名时才查找旧入口，应用代码抛错不会改走另一签名。独立 APK 使用应用加载器。编译试运行的模块、Java 桥与自定义 View 共用本机会话加载器，Java 信任和类名限制仍生效。

## 同步泛型循环

动态 Class 按 `FlowGraph` 处理 `for … in`。每个包含此类循环的函数持有一条 [GenericFor](../../runtime/core/src/main/java/org/luajvm/vm/GenericFor.java) 状态链。循环头按原顺序求值一次，最后一个表达式可展开。迭代器接收状态与控制值，首结果为 nil 才停止；每轮重新绑定可捕获的循环变量。第四值在第一次调用前检查；耗尽、break、return 和异常按需逆序关闭，continue 保留当前循环。`ipairs` 的迭代函数在各自环境内复用，避免多个 Globals 争用同一函数。

只处理同步调用。原生同步页面继续执行有界选编策略。类型推断只在可确认 `ipairs` 来源和同构列表稳定时提供索引、元素类型；发射器始终调用实际迭代器，不能根据提示假定全局函数未被替换。

## 同步 defer

`DynamicClassEmitter` 依据 `FlowGraph` 的作用域和跳转目标计算离开时需要执行的清理数量。每次执行 `defer` 将闭包压入当前调用的 `GenericFor` 链。离开块、break 和 continue 只清理退出的作用域；泛型循环第四值由循环结束位置关闭。return 先求出全部结果，再逆序清理。清理失败时继续执行更早的清理，后抛出的错误替换原错误，已执行的动作不会再次执行。

自动选编要求清理闭包及整个模块都支持同步执行。原生主线程上的清理及需要挂起的路径继续使用 VM。差分见 [DynamicClassDeferTest](../../compiler/vm/src/test/java/com/nekolaska/compiler/DynamicClassDeferTest.java)。

## 同步 try

[ProtectedFlow](../../compiler/jvm/src/main/java/com/nekolaska/compiler/ProtectedFlow.java) 将同步保护区接入 `FlowGraph`。嵌套异常表从内向外登记，跳出保护区的 return、break 与 continue 在处理器范围外继续，避免 finally 失败时被同一个 catch 再次捕获。finally 先于受保护块注册，块内的 `defer` 和迭代器第四值先关闭。catch 获得原 Lua 错误对象，协程关闭信号和 Java 故障穿透 Lua catch。

`GenericFor.Protected` 保存受保护调用现场及清理链边界。`LuaThread` 在执行清理时暂存待返回的元组和错误对象，供 Lua 回收器标记。编译器与运行时模板需要配套更新。异步、挂起、未支持的宿主调用及原生主线程保护区仍在 VM。差分、取消信号与错误行号见 [DynamicClassTryTest](../../compiler/vm/src/test/java/com/nekolaska/compiler/DynamicClassTryTest.java)。

## 函数级 AOT 与直接调用

后续选择策略、构建摊销与真机门槛见 [AOT 性能设计](20-aot-performance.md)。[绑定类型事实](05-compiler.md#结构化类型与绑定-ir)由 `Locals.withBody` 在分区检查与输出间共享。`FLOAT` 表示浮点常量；`DYNAMIC` 无法证明浮点。原始数值调用和循环仍以实际标签为准，稳定推断、LuaDoc 和 `Number` 不增加特化入口。

自动规划仍优先选择整个同步模块。未选中时，[FunctionPartition](../../compiler/phone/src/main/kotlin/com/nekolaska/compiler/FunctionPartition.kt) 在顶层识别无捕获、非异步、无可变参数的单返回局部函数，包含单变量绑定的匿名函数。每模块最多 16 个，计入现有 Class 数量和源码预算。原生主线程仍要通过有界策略，不能仅凭类型标注放行可能调用元方法的算术。

索引里 `path.lua\t+Chunk_…_Dynamic` 同时需要 VM 入口和伴随 Class。后者只创建函数表，原声明位置从当前状态临时表取值，后续重赋值、局部捕获和调用仍使用原变量。加载器在成功和异常时恢复槽位，不增加可 require 的模块。其他模块不能把带编译函数的 VM 入口视为全同步依赖。全 VM 不拆分，显式清单仍选整模块。

[LeafShape](../../compiler/application/src/main/kotlin/com/nekolaska/compiler/LeafShape.kt) 和 [PrimitiveLeaf](../../compiler/jvm/src/main/java/com/nekolaska/compiler/PrimitiveLeaf.java) 共享匹配结果。1 至 4 参数的短加减乘除表达式允许最多三个局部计算，生成全 long 和全 double 输入方法；浮点常量及除法可使整数输入产生浮点结果。逻辑取反另有 boolean 方法。全局驻留的短字符串字面量按生成类复用，长字符串继续归属运行状态。

显式非空整数与浮点参数混用时，额外生成一个按声明顺序排列的混合方法，例如 `score(points: Int, weight: Float)` 使用 `(JD)D` 计算加权分数。`CompilerInput.Locals.numericHints` 按形参及局部量的声明偏移记录 `Int`、`Integer`、`integer`、`Float`、`float`，函数分区保留同一份提示。缺少精确形参标注、`Number`、可空参数或只有 LuaDoc 时不增加方法。每个子表达式分别记录依赖的参数位置及是否强制浮点；整数子树先按 long 回绕，再在需要时提升。未参与结果的浮点参数不会改变整数返回标签。

Class 内已知调用先保存实际被调用值，按原顺序求值参数，再核实函数类、编号、所属状态和实参类型，命中才执行 INVOKESTATIC。最多四层末参数调用链在原有同质路径之外只增加一条混合路径，各层按上一层的实际结果表示连接。失配、重绑定和未知返回保留原始调用协议，避免重复求值。见[混合数值实测](06-validation.md#l3-混合数值特化)。

VM 调用特化函数时复用 LuaCall 的 callOnStack 入口。只在同一状态、参数数量和类型完全匹配时直接读取栈参数并写入一个结果。失配保持原栈，交给通用调用处理元方法、变参和多返回值。钩子、帧恢复与结果调整仍由 VM 负责。每个生成类最多登记 128 个栈直调分支，其余沿用通用调用。

### 数值循环累加

[NumericReduction](../../compiler/jvm/src/main/java/com/nekolaska/compiler/NumericReduction.java) 统一检查整数和浮点累加。数值 `for` 使用整数索引，循环体最多有三个单值局部声明和一次私有局部量更新。只允许已证明的数值运算和签名完全匹配的纯函数调用。每个循环只生成一种累加器表示；初始字面量和精确参数标注帮助选择候选，进入时仍检查实际类型。累加器、索引或中间变量被闭包捕获，或被调用的函数有可变捕获绑定时，保留普通循环。

例如 `local total=0.0; for i=1,n do total+=score(i,1.25) end`，当 `score` 是可特化的整数、浮点混合函数时，生成方法的 `double` 结果可直接进入 `DADD`。整数乘积先回绕再转换，保持源表达式的逐项舍入，循环结束后才装箱。`local total=0` 的整数初值若会转为浮点，仍走普通路径。

循环头只计算一次。`NumericFor.canReduce` 核对整数控制状态、当前 Globals、执行线程和钩子；指令探针开启时禁用这项优化。函数身份、所属状态和初值在首次迭代前检查，失配沿用已准备的循环状态。命中后每轮仍调用 `advance()` 检查取消，不重跑已执行的迭代。编译器和运行时模板需要同步更新。见[验收与实测](06-validation.md#l3-浮点循环累加)。

### 循环外数值输入

`total+=score(i,weight)` 可复用循环外的权重。来源包括精确标注的数值形参和局部量、数值字面量初始化的局部量、它们的简单只读别名及只读捕获。分析按绑定符号区分同名变量。每次进入非空循环，在循环头求值后读取并核对每个外部绑定，命中时只拆箱一次；局部中间结果仍按每轮原顺序计算。不同调用和不同闭包实例不共享实际数值。

有重赋值的绑定、可变捕获、未能确认数值表示的参数和每轮动态读取的字段保留普通路径。若先写 `local weight: Float = read()`，初始化仍在声明处执行，后续检查使用局部值；实际收到整数、表或 nil 时可回退。见[差分与设备验证](06-validation.md#l3-循环外数值输入)。

## 一份输入，两种交付

下图保留设计目标和验收约束。实际选编见[当前差距](#当前差距)，[MixedPack](../../compiler/jvm/src/dex/java/com/nekolaska/compiler/MixedPack.java) 汇总 Lua 与 Java 产物。图中的 Java 输入独立编译，不经过 Lua 绑定 IR。

```text
工程快照（含草稿、配置、模块、依赖、资源）
  → 严格前端与依赖检查 → 绑定 IR → 确定每个模块的后端
      ├─ VM 发射器 → Lua 字节码
      ├─ 动态 Class 发射器 → 模块或函数 Class ─┐
      └─ 可信 Java 源码 → ECJ → Java Class ───┴→ D8 → 用户 DEX
  → 校验后的模块索引、代码、位置映射和构建报告
      ├─ 运行 → 本次会话的执行进程 → 应用页面
      └─ 打包 → 所选 Runtime 模板 + 代码 + 配置与资源 → 签名 APK
```

1. **冻结输入。** 同一轮操作只读一次工程版本，草稿覆盖相应磁盘文件。检查冲突和配置，保留虚拟路径、全文摘要与修订号。编译期间发生编辑时标明产物所属版本。禁止混用新配置、旧代码和过期诊断。
2. **共享计划。** 复用 [PhoneBundle](../../compiler/phone/src/main/java/com/nekolaska/language/PhoneBundle.java) 的模块解析、依赖检查和绑定结果。后端公开只读能力检查，与发射器共用限制规则。遍历模块内所有函数、捕获、控制流和调用边界。按稳定路径顺序输出每个模块的选择与首个阻塞位置。分析不执行工程代码。
3. **生成一次。** 将用户代码构建从 APK 写包中分离。校验索引、生成类清单、目标配置、接口版本和摘要。一个模块可同时有 VM 入口和伴随 Class。只有 Lua 无选编且没有 Java 或本地类库输入时才无需用户 DEX。成功才发布完整结果，取消或失败清理临时产物。
4. **内置运行。** 无须签名、安装用户 APK。只有执行进程可加载本次内部构建的用户代码。每次运行独立加载，父级复用 Runtime 类身份，禁止同名旧类抢先命中。停止时释放页面、回调、任务和加载器引用。进程共享的编译限额不能仅依靠进程内锁。
5. **独立安装。** 包装同一份用户代码，合入应用名、包名、版本、图标、资源与所选模板。最终 APK 自带 VM 和必需运行库，不携带 IDE、编译器、D8、签名密钥或开发服务。Lite、AndroidX、Material 只决定可用依赖。内置运行缺少对应依赖时明确报错。编译不能提升工程的 Java 访问权限。

## 选择与失败规则

| 情况 | 行为 |
| --- | --- |
| 源码、依赖或配置不合法 | 在公共检查阶段报错，保留原始文件与位置 |
| 合法，但 Class 尚不能证明等价 | 计划阶段选 VM 并记录原因。初期保守处理挂起、可能跨边界挂起的调用、未覆盖的表操作和闭包 |
| 协程页显式指定非空 `jvmModules` | 维持指定清单，其余模块用 VM。指定项不支持或缺工具链时明确失败，新工程无需填写 |
| 已选 Class 后发射、D8、校验、链接或加载失败 | 构建或启动失败，显示出错阶段。工具缺失、超预算、取消和编译缺陷分别报告，不伪装成语义不支持 |
| 代码开始执行后抛错 | 按语言异常和页面生命周期处理，保留跨后端调用栈。禁止自动改用 VM 重跑，避免重复写入或发请求 |

运行和打包不增加模式选择、编译注释或另一套函数声明。测试可强制使用 VM 对照。输出面板默认只显示结果，可展开查模块、原因、原文件与方法、耗时及缓存命中。

## 运行时契约

Java 绑定方法按调用语法区分接收者。点号和取出后直接调用保留全部显式实参。冒号才标记隐式接收者，普通 Lua 表仍收到 self。直接 VM 以 SELF 区分这条路径，短常量键和寄存器键由 k 位选择。Class 发射调用同一 methodTarget。曾用 MOVE 与 GETTABLE 组合表示冒号的预览产物没有标记，需从源文件重新编译；不要跨运行时版本复用旧 Class 或字节码。

- **模块与状态。** 共享同一页面的 Globals、模块缓存和 Java 桥。依照 VM 的加载顺序、返回值和缓存规则处理 `require`，不提前执行模块体。独立 Worker 保留自己的状态。生成类禁止用静态字段保存页面对象或 Lua 可变状态。
- **调用。** 保留实参数量、尾部 nil、零返回与单个 nil 的区别、多值展开和冒号调用的 self。APPLICATION 模块顶层 `...` 接收加载器传入的模块名和路径。普通嵌套函数不能隐式读取它，变参函数拥有独立参数。旧宿主只传 Globals，使用顶层变参的模块需要新版宿主。
- **值与副作用。** 共享 Table、Java 对象身份与可变捕获槽。对照数值边界、字节串、元方法、求值顺序、异常清理和闭包逃逸。类型标注或 Sora 候选不能授权改变数值宽度或省略动态行为。
- **线程。** 两个后端遵守同一[页面执行模型](15-android-pages.md)。生成 Class 不会自动切换到主线程，也不会赋予同步回调挂起能力。无法证明能正确恢复和取消的调用链留在 VM。
- **版本与定位。** 模块索引记录编译格式和 Runtime 接口版本，加载前拒绝不匹配的结果。完整工程相对路径与原始行号贯穿 IR、生成方法和 DEX 映射。仅有行号时不虚构列号。发布裁剪后仍需验证反射入口和错误定位。
- **缓存与信任。** 先保证无缓存时正确。缓存键覆盖输入内容、路径、依赖、方言、后端计划、编译器、D8、目标配置与 Runtime 接口版本。无法证明有效就重建。只复用受控构建产物，拒绝工程夹带的生成类、DEX 或伪造索引。摘要只用于一致性校验。

## Java 源码接入边界

以下描述当前 IDE。暂停大规模手写声明，[平台对照与生成方案](25-java-platform.md)按需求继续，不阻塞 [Lua 主线](../DEVELOPMENT_ROADMAP.md#nelua-语言与-jvm-后端)。实验输入不改变手机端可用类型。

当前开发构建已接入 [ProjectJavaCompiler](../../compiler/java/src/main/java/com/nekolaska/compiler/ProjectJavaCompiler.java) 和 [PhoneDex](../../compiler/jvm/src/dex/java/com/nekolaska/compiler/PhoneDex.java)。Java 源码、合规和目标级别均为 1.8，工程 Java 支持常用 Lambda、方法引用和默认接口方法。Java 文件最多 128 份、单份 128 KiB、合计 1 MiB；Lua 选编预算另计。见[容量复核](23-product-review.md#project-limits)和[A8 实测](06-validation.md#阶段-a8-materiallive)。

[B3.1 翻卡对照](06-validation.md#b31-原生翻卡)保存了改动前的失败输入。B3.2 按以下边界处理 Java 8 回调：

1. ECJ 使用最小 `MethodHandles`、`Lookup` 声明与包内可见的 `LambdaMetafactory` 编译符号。ECJ 临时 bootstrap 列表可能为空，真实 JAR 也可能携带调用点。自 [B3.3](06-validation.md#b33-八题版与真实依赖) 起，[JavaBootstrap](../../compiler/jvm/src/dex/java/com/nekolaska/compiler/JavaBootstrap.java) 在 MixedPack 冻结工程 Class 后用 ASM 检查内部名称及动态调用，覆盖源码、预编译依赖和生成资源类。只把 LambdaMetafactory 的两种静态引导调用记为 Lambda 来源。无需加载工程类。
2. 仅当存在这些调用时，固定 D8 开启脱糖、详细合成类名与 intermediate 模式，以取得 `SyntheticInfoConsumer` 的来源回调。所有输入仍一次生成单个 DEX。原始描述符必须齐全，新增集合须与回调完全相同，每个 `$$ExternalSyntheticLambda数字` 的前缀、实际来源和输入 Class 归属必须吻合。纯 JAR 工程也按相同规则处理。更换 D8 版本时需重验该模式和名称规则。
3. 缓存同时保存 DEX 与不可变辅助类集合，复用时重验来源。`MixedPack` 返回工程类和已核验的辅助类，排除 Lua 选编类。`PhoneBuild` 按最终集合写入 `nelua.classes`，合计最多 256 类。`PageClasses` 逐类检查加载器冲突，Lua 导入及自定义控件只使用原有合法类名。禁止源码或依赖冒充辅助类。

平台类型补齐了 `Resources.openRawResource`、输入流、Reader、自动关闭、Enum、`Collections.rotate`、ImageView 和颜色 Drawable 等最小签名。编译器保留 ECJ 首错与行列；对无法解析的导入和间接引用，按包名提供平台声明、底包、生成 R 或工程依赖的核对建议。提示不能证明某个系统版本已实现该方法。AAR 最低 SDK 和清单权限由工程快照另行核对。

| 现有职责 | 当前源码或测试入口 |
| --- | --- |
| 静态提示、声明与实参 | [JavaCatalog](../../ide/editor/src/main/java/com/nekolaska/editor/JavaCatalog.kt)、[JavaSourceDeclarations](../../ide/editor/src/main/java/com/nekolaska/editor/JavaSourceDeclarations.kt)、[JavaArguments](../../ide/editor/src/main/java/com/nekolaska/editor/JavaArguments.kt) |
| 工程输入和定位 | [NeLuaProject](../../ide/editor/src/main/java/com/nekolaska/editor/NeLuaProject.kt)、[RunSnapshot](../../language/frontend/src/main/java/com/nekolaska/language/RunSnapshot.java)、[RunDiagnostic](../../language/frontend/src/main/java/com/nekolaska/language/RunDiagnostic.java) |
| 编译与声明 | [JavaPlatformTypes](../../compiler/java/src/main/java/com/nekolaska/compiler/JavaPlatformTypes.java)、[ProjectJavaCompilerTest](../../compiler/java/src/test/java/com/nekolaska/compiler/ProjectJavaCompilerTest.java)、[平台声明核对](../../tools/java-platform/README.md#声明核对) |
| 产物、清单和宿主 | [PhoneBuild](../../compiler/android/src/main/java/com/nekolaska/compiler/PhoneBuild.java)、[ProjectClasses](../../core/host-contract/src/main/java/com/nekolaska/config/ProjectClasses.java)、[ProjectLibraries](../../core/host-contract/src/main/java/com/nekolaska/config/ProjectLibraries.java)、[RunPage](../../runtime/runner-shared/src/main/java/com/nekolaska/runner/RunPage.java)、[ProjectJavaDexTest](../../compiler/android/src/test/java/com/nekolaska/compiler/ProjectJavaDexTest.java) |

当前容量需分层核对：本地 JAR/AAR 最多 16 份，单份 4 MiB、合计 8 MiB；依赖 Class 单份 256 KiB、合计 1 MiB；工程 Java 编译输出另限 1 MiB，Java 类与依赖合计上限 256。以上与 Java 源码、Lua 模块、调试快照及自动选编预算分别计量。`compiler/android/src/noJava` 下有同名占位实现；对照混合构建时先确认实际启用的编译器和输入。

早期依据：[ECJ 内存编译探针](../../tools/java-probe/README.md)。旧 Builder 的 smali 和 DexMaker 无法编译 Java 源码。桌面 javac 依赖 JDK 工具模块，ECJ core 可通过自定义类型查询接口从只读平台桩和内存源码解析类型。内部接口需隔离并锁版本。首期限定 Java 8、关闭注解处理，不接受任意编译参数、预编译 Class 或外部处理器。平台桩、ECJ 资源、许可和 ART 内存单独核实，不把本机 SDK 直接当成发行输入。

1. RunSnapshot 和 NeLuaProject 一起接收 `java/` 下的源码，沿用版本校验及未保存草稿。按工程相对路径回传 UTF-16 位置、行列和诊断。要求可信工程，包名与路径一致。
2. PhoneBuild 先冻结输入。Java 编译与 Lua 模块选择独立，`jvmModules: []` 只关闭 Lua AOT。MixedPack 汇总两方 Class，拒绝重复、平台、宿主与生成类命名冲突，统一执行 D8、限额、取消和描述符核对。未支持脱糖的语法应定位拒绝。
3. 试运行使用本次会话加载器，独立应用使用自身加载器。Java 桥和控件按编译器生成的 `assets/nelua.classes` 逐类放行。IDE 按路径提示主类，通过受限的源码读取提供公开字段、方法、构造和参数提示，不加载工程类。ECJ、平台桩和 D8 只留在 IDE。

混合 IDE 默认接入 ECJ 3.33.0，离线可指定 `-PneluaEcj=<校验过的 JAR>`。JDK 21 将 [基础声明](../../tools/java-platform/README.md) 编译为 `nelua-platform.zip`，随 IDE 资源提供给内存编译器。设备无需另装 SDK。仅支持声明中列出的类型和成员，缺失项按 Java 源位置报错。禁止从用户工程补充平台类。纯 VM IDE 不带编译器。公开发行仍需复核 ECJ 资源与第三方通知、低版本设备和内存。

## 首版验收

沿用表单或卡片工程，同一份夹具完成下列检查。执行顺序见[主路线图](../DEVELOPMENT_ROADMAP.md#当前工作顺序)，结果写入[验证记录](06-validation.md)。

1. 无编译注释和显式模块清单。在手机上修改未保存的校验或计分逻辑，自动选择至少一个含业务分支或数据处理的模块，页面仍走 VM。另测全部留在 VM 的合法工程。
2. 查看实际生成方法中的业务指令，并用测试探针确认内置运行和独立 APK 均进入该方法。核对同一输入的模块计划和用户代码摘要，独立安装后强停 IDE 再启动。仅发现 DEX 文件不足以通过。
3. 对照强制 VM 的结果、调用次数、对象身份与异常。反复修改同名模块，确认旧类不泄漏。覆盖异步错误定位、取消和一次有副作用的失败，确认不重跑。
4. 记录首次构建、仅改页面、修改编译模块的耗时、峰值内存、取消延迟、启动时间与包体增量。检查低内存设备、离线工具链可用性、分发许可和导出包依赖边界。未满足时保留内部实验状态。

内联 Java、隐式跨语言捕获和完整静态编译暂缓。[类重写](10-host-interop.md#接口与类重写)可共享生成工具，单独验证继承、线程和返回值。
