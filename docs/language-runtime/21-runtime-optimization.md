# 底层优化路线与外部方案复核

[运行与打包契约](16-execution.md) · [AOT 专项设计](20-aot-performance.md) · [验证记录](06-validation.md#验证索引)

## 当前决策

下一轮优先改善手机 VM 发射质量、重复构建和测量可信度。暂停扩大自动 Class 选编范围。保留已有 VM、自动部分 AOT、显式清单和工程 Java 混编。此决策调整开发顺序，未修改默认行为、工程格式和发行变体。

优化分别回答三个问题。改一行代码要等多久？安装后页面和后台计算是否更快？为此多用了多少内存、包体和维护成本？不再用 DEX 覆盖比例衡量产品进度。首版仍需验证两条执行路径可用，新增性能实验不作为全部发行前置条件。

## 外部评审中的判断

评审材料为本机 `D:/NeLuaJ-Test/NeLua-optimization-proposal.md`，工作区基线 `96725f1` 加未提交模块。下列结论以本仓源码、既有记录和本次探针为准，不依赖外部报告才能执行。

| 提议 | 取舍与依据 |
| --- | --- |
| W5 测量隔离 | 提前到第一批。相同摘要的 LEAF 与 AUTO 在同轮出现 320 和 505 μs，足以质疑精度。仅凭日志不能确认原因是 ART 预热、内存压力或调度。aot4 的两进程都按原顺序执行，aot5 才反转。保留异常批次并标记，不能只挑低噪声结果。 |
| W1 发射器 | 采用。先在现有绑定 IR 之后处理寄存器和常量，不重写前端。字节码选择与解释器接管分开测。普通数值循环、含调用的循环与泛型循环不能合并归因。 |
| W2 增量构建 | 采用分层缓存。先做纯 VM 单模块，再评估 Java 和混合 DEX。缺少可信签名、版本或依赖信息就重新编译。取消直接停止。 |
| Lua 默认全 VM | 作为候选对照。当前证据不足以一刀切。既有自动策略也能产生零 Lua Class。保留工程显式选择，运行与导出共用同一策略。 |
| W3 小整数与 Java 调用 | 拆成独立实验。LuaInteger.valueOf 的确构造新对象，不能据此推算 ART 实际分配量。JavaObject 已有方法缓存，JavaMethod 已优化部分无参调用。先量化剩余成本。 |
| W4 关闭 LuaGC 跟踪 | 不采用。弱表、终结、对象复活和宿主引用涉及全图可达性。后注册元表时只登记该表无法证明此前的引用关系都可恢复。先定位保留对象和 GC 暂停。 |
| W6 推广 OwnerEvent | 延后。主线程事件的受控挂起不等同于可替换所有协程、阻塞 Java 和 Worker。先测并发线程峰值、取消延迟和生命周期。ModuleBundle 已按需绑定模块，需分别量化读取、校验、解析与执行。 |
| W7 拆除 D8 和选编代码 | 不采用。零次调用 D8 和不内置 D8 是两个决策。可信 Java 源码仍依赖 ECJ 和 D8。上游 JAR 大小不等于 APK 净增量，也不能全部计在 Lua AOT 名下。ShadowPlanner 和强制组目前只由诊断入口启用。 |
| 整体改 SSA、JNI 换核、JIT | 暂缓。优先使用 CompilerInput.Locals 和现有运行库。只有重复出现且可量化的跨块数据流问题，才启动局部中间表示实验。 |

## 一次独立核实

用已有构建 JAR、JDK 21 和 PhoneDirect.compile 编译固定样本，读取生成的主函数 Prototype。三段数值循环都以 s=0、i=1..500 开始，分别在独立桌面 JVM 中执行一次，开启 `-Dluajvm.iforstats=true`。这是指令和路径证据，不能当作手机加速比。

| 循环体 | FORPREP 与 FORLOOP 之间的指令 | 结果 | FlatIFor |
| --- | --- | ---: | --- |
| s=s+1 | MOVE LOADK ADD MMBIN MOVE | 500 | 拒绝 |
| s=s+i | MOVE MOVE ADD MMBIN MOVE | 125250 | 接管 |
| s=s+inc(i)，inc 返回 x+1 | MOVE MOVE MOVE CALL ADD MMBIN MOVE | 125750 | 拒绝 |

同一探针还看到字段更新使用 LOADK、GETTABLE、SETTABLE，条件分支包含 LT、JMP、LFALSESKIP、LOADTRUE、TEST、JMP。样本的 ipairs 循环体只有 MOVE、ADD、MMBIN 等，CALL 发生在 TFORPREP 之前；尚未测其实际接管率。本机复核文件在 `D:/NeLuaJ-Test/NeLuaBytecodeReview.java`、`NeLuaBytecodeReview.log`、`NeLuaBytecodeReview.stats.log`。

[VmCode](../../compiler/phone/src/main/kotlin/com/nekolaska/compiler/VmCode.kt) 和 [VmEmitter](../../compiler/phone/src/main/kotlin/com/nekolaska/compiler/VmEmitter.kt) 有减少通用指令的空间。[FlatIFor](../../runtime/core/src/main/java/org/luajvm/vm/FlatIFor.java) 已支持 MOVE、LOADI、ADDI、部分 K 操作，不接受任意 LOADK 或 CALL。优化常量可能改善第一行，不能据此消除第三行的调用。第三行才接近原先的跨端样本。

## 第一批，三线并行

### 已接入的范围

- [独立 VM 探针](../../tests/runtime/art/VM.md) 按进程隔离场景与 APK，同源比较数值、函数调用、字段和实际字符串查询。独立重编序列验证 25 个模块的编辑、撤销、资源变化和依赖删除。重复测量的噪声一并保留。
- VM 对可编码整数发射 LOADI，局部寄存器加小整数及部分减法使用 ADDI 和相邻 MMBINI。仅在无需执行其他表达式的操作数上复用槽位。对上值、并行赋值、可能改变局部的调用继续保守求值。FlatTFor 的数组和哈希扫描补齐取消轮询。
- [VmChunkCache](../../compiler/phone/src/main/java/com/nekolaska/language/VmChunkCache.java) 只在全 VM 的 APPLICATION 编译调用中复用模块。按路径和源字节摘要匹配，进程重启即清空，最多 64 项，估算保留量 1 MiB。命中时重验静态依赖，跳过绑定和发射。每次仍重建模块图、校验输入与产物限额、装配资产并计算用户代码摘要。仅完整 VM 批次通过校验后写入缓存。输出字节与缓存隔离。
- 缓存不跨进程，IDE 运行和导出进程不会相互命中。第一批仅覆盖全 VM，混合构建复用范围见第三批。不要把实验热命中时间当作重启后点击运行的延迟。

本批没有启用只读闭包值捕获。对 LuaJC 的借鉴限于区分局部寄存器与共享上值、在没有中间写入时复用局部值。后续若要消除捕获单元，需先证明所有闭包及外层代码都不会重绑定，并验证同一捕获对象的身份和寿命。

### A　测量与正确性基线

把固定样本转成仓库回归。记录源码、产物摘要、指令序列、最大槽位、接管与退出原因。语义测试用明确预期值、旧 VM 和新发射结果交叉核对。保留同源四方案，增加优化后 VM 基线，保留旧 APK 或固定产物供对照，无需新增用户开关。

计数和计时分别运行。单进程只跑一个场景和计划，跨进程随机或平衡顺序。同时保留进程内配对来区分进程启动噪声。每档设备先做相同产物 A/A，初始相对漂移超过 5% 标记该批不足以决策，报告所有批次、样本数和环境。真实交互按单次事件取 p95，不能用批均值替代。优先复用现有表单、列表、字符串和 Worker 任务。

### B　VM 发射与循环安全

1. 先固定寄存器别名与求值时序测试。对 `x = x + f()`，若 f 会改写 x，必须保留左值读取时的旧值。多赋值、捕获局部、可变返回和清理边界继续沿用保守路径。
2. 在 VM 发射层加入最小操作数描述，只覆盖已就位局部、可编码整数、常量和临时槽。首轮对比 LOADI、ADDI 与合适的 K 形式，保留紧邻的元方法回退指令、原操作数顺序和行号。超出立即数或常量索引范围走通用发射。暂不同时扩展 FlatIFor 的 LOADK 白名单，以便归因。
3. 再做短字段、整型索引和仅用于跳转的比较。值上下文仍需正确的布尔值。SELF、RETURN0/1、目标槽直写要逐个证明寄存器布局、可变参数、关闭和挂起语义成立。
4. 优先检查预算与取消。[LuaThread](../../runtime/core/src/main/java/org/luajvm/core/LuaThread.java) 的 pollCancellation 同时承担页面指令探针。[FlatIFor](../../runtime/core/src/main/java/org/luajvm/vm/FlatIFor.java) 在每轮轮询，[FlatTFor](../../runtime/core/src/main/java/org/luajvm/vm/FlatTFor.java) 的内部扫描没有同样的显式轮询。先验证长表、稀疏表、部分执行后退出、外层变量回写与页面销毁。无法证明安全时在入口拒绝接管，不能在已有副作用后从头重跑。

### C　手机增量构建

先在 [PhoneBuild](../../compiler/android/src/main/java/com/nekolaska/compiler/PhoneBuild.java) 与 [PhoneBundle](../../compiler/phone/src/main/java/com/nekolaska/language/PhoneBundle.java) 分段记录快照、建图、绑定、VM 发射、ECJ、D8、装载、首次 require 与可交互时间。比较首次、未改、改资源、改单个 Lua、改 Java 和删除或改名依赖。只改资源仍要重验配置与资产。不要先假定 VM 发射占主导。

- 首个缓存限全 VM。保留工程级路径、重复名、依赖、总预算与取消检查。键含编译器与运行时格式版本、方言及影响生成的选项、规范路径、源字节摘要。条目附静态依赖清单和解析结果，命中也按当前图重验。只缓存发射结果时不能声称跳过绑定。实际绕过绑定前证明所有公共诊断仍执行。
- 先做有界、不可变、进程内缓存并测运行进程寿命。若进程重建使命中率不足，再做私有磁盘缓存、原子发布、并发读写和校验。工程输入不允许注入预编译产物。损坏条目按未命中处理，取消不重试。不可复用 Globals、加载器、闭包或已授权状态。
- Java 平台声明可试验进程内只读字节索引，不共享有状态 ECJ 会话。Java 源码集合未变仅意味着有机会复用 Java Class。当前 MixedPack 合并 Java 与 Lua Class 后统一 D8，混合 DEX 必须核对完整 Class 集、工具链、参数与 ABI。每次重新检查 trustedJava 和类清单。UserCodeDigest 是输出核对值，不充当输入缓存键。
- 同一输入命中与冷构建须有相同代码摘要、清单、错误定位和运行结果。验证依赖删除、草稿回滚、跨工程同名、进程中断、工具升级、损坏及淘汰。不因命中改变选编策略。

**第一批出口**　提交对照数据和失败反例。数值快路径要证明命中变化、结果相等且取消可达。缓存要证明实际跳过的阶段和净节省。单项不成立时单独撤回，不把切换默认策略混进同一实验。

## 第二批的优化边界

- [VmTables](../../compiler/phone/src/main/kotlin/com/nekolaska/compiler/VmTables.kt) 对 VM 可编码的短字段使用 GETFIELD、SETFIELD。键必须满足短串条件，常量索引不超过 255。动态键、长字段和超范围索引走通用路径。平行赋值先固定接收者，不能因省略键寄存器而重新求值。
- [VmEmitter](../../compiler/phone/src/main/kotlin/com/nekolaska/compiler/VmEmitter.kt) 在条件语境直接生成比较和跳转，保留左右求值顺序。比较结果作为返回值或赋值时仍生成布尔值。repeat 的局部变量清理边界单独处理。
- [JavaMethod](../../runtime/core/src/main/java/org/luajvm/bind/JavaMethod.java) 只为绑定实例的单一固定签名、0～3 参调用使用栈入口。先保留参数再转换，回调重入后向当前栈写回结果。重载仍按值评分，反射所需参数数组仍存在，不能用跨调用共享的可变数组代替。
- [LuaInteger](../../runtime/core/src/main/java/org/luajvm/core/LuaInteger.java) 的 int、long 工厂复用 -128 到 255 的不可变值。这个范围只用于控制常驻开销，未证明是最优区间。必须按数值比较，禁止依赖装箱后的引用身份。此项不改变 LuaGC 跟踪策略。

回退排查先用同一运行时轮换两个版本发射的字节码，再比较两套 APK。字节码相同的配对可估计噪声。不同 APK 同时包含发射器、运行时、DEX 布局和初始化差异，不能将其差额直接归因于某一项。Java 调用与装箱需要各自的分配计数或单变量构建才能确认效果。

## 第三批的复用与释放边界

| 路径 | 可以复用 | 仍要执行 |
| --- | --- | --- |
| 全 VM、显式清单之外的完整 VM 模块 | 原始模块的字节码和导入名，跳过绑定与发射 | 当前工程图校验、依赖检查、限额与取消检查 |
| 自动策略最终保留的完整 VM 模块 | 与原始源码匹配的字节码，仅跳过发射 | 绑定、选编、依赖闭包和预算计算 |
| 伴随类改写过的 VM 入口、Class 和 Java 产物 | 不进入完整 VM 模块缓存 | 按计划重建，避免混用改写前后的字节码 |

只统计本次实际命中的模块。进程退出、容量淘汰或工程内容变化均可能使下一次重新编译。签名与运行授权不能从缓存继承。

- 表的 0～255 整数常量索引用 GETI / SETI。短字符串常量索引与具名字段共享适合的字段指令。按实际 Lua 字符串字节去重，避免将不同的非 UTF-8 数据合并。负数、浮点、超限及动态索引保留通用求值和元方法语义。
- Java 对象首次访问方法时才创建绑定，只有一个绑定时不分配完整并发映射。少参数重载调用避免重复组装接收者。仍按每次传入的值选择签名，不能把同一 Lua 类型等同于同一 Java 转换结果。
- 页面取消已排队的回复时提前断开结果引用。排队消息被消费前仍占用槽位，避免用取消绕过队列容量。用[状态与取消探针](../../tests/runtime/art/PRESSURE.md)分别观察状态注册计数、弱引用、堆趋势和取消后的清理，不能将其视作 Activity 泄漏检测或整机内存测量。

## 第四批的编译缓存与捕获分析

1. [JavaPlatformTypes](../../compiler/java/src/main/java/com/nekolaska/compiler/JavaPlatformTypes.java) 在完整解压并校验平台声明后才发布只读索引。每次 Java 编译拥有自己的取消检查、类型读取器和字节副本。用户源码、诊断和解析状态不进入索引。
2. [DexImageCache](../../compiler/jvm/src/main/java/com/nekolaska/compiler/DexImageCache.java) 在当前编译器类加载器内按排序后的完整 Class 描述符、字节、minApi 和脱糖参数复用 DEX，最多 4 份、合计 1 MiB。工具链随进程固定。命中仍执行授权、Java 编译、Lua 选编与限额检查；仅省 D8。输入变化时重建完整 DEX，不做逐类拼接。探针强制路径旁路缓存，普通 AUTO 的构建计时需标明是否命中。
3. VM 在读取表时允许借用已绑定的局部寄存器。计算键可能重入时先保存接收者，写入地址继续单独保存。[ProgramMetadata](../../compiler/application/src/main/kotlin/com/nekolaska/compiler/ProgramMetadata.kt) 通过 isRebound 和 isReadOnlyCapture 区分重绑定与对象内部变化。保守排除递归自捕获、循环变量和参数默认写入。只证明同一次绑定的值稳定，不证明对象不可变或能跨迭代共享。首轮保持闭包单元和挂起恢复语义不变。

## 后续决策点

1. **运行时分配。** 用实测分配和保留量决定是否缓存小整数，比较不同范围的冷启动及常驻成本。同步核对 NumericFor.advance 的装箱、Class 字段名常量复用和 ProgramMetadata.liveAcross 的按需计算。后者已有桌面消费者，惰性实现不能让大型语法树因闭包额外常驻。
2. **Java 调用。** 分开量化方法查找、重载评分、参数切片、类型转换、反射与回调。只给高频、单义、固定参数调用做栈入口。保留点号、冒号、首参恰为接收者、空值、可变参数、异常行号与重入语义。消除 Varargs 不等于消除反射数组。
3. **重新评估默认策略。** 对照优化后全 VM、现行自动、按证据选择完整同步组。纯 Lua 的零 D8 作为正式候选。混编工程两侧都带相同 Java 输入，分开计算开发与独立安装成本。若全 VM 在代表性场景胜出，优先让自动模式合法返回空选集；若完整组有持续净收益，再扩展组选择。显式清单不静默改变。使用 [AOT 评审门槛](20-aot-performance.md#上线顺序与验收)，噪声超标或真机证据不足则维持现状。
4. **最后考虑结构性替换。** 只有经过上述改进仍有可重复的实际瓶颈，才研究跨模块联合发射、局部类型化 IR、GC 或调度重构。每项单独定义正确性约束与停止条件。
