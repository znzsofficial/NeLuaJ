# 在 ART 上比较 VM、叶函数、同步组与自动编译

追加参数 `pipeline [reverse]` 测同模块嵌套调用和局部变量类型传播。先跑两条语句的循环体，500 轮四层 inc，校验和 127250，避免整个循环被单赋值整数归约接管。再测 500 轮 `scale(inc(i))`，校验和 251500。显式 Class 与全 VM 使用相同源码。用同一份探针分别加载基线及候选 IDE，交替次序，避免把与 VM 的差异全部归因于本轮修改。

[AotComparison](AotComparison.java) 在独立 ART 进程中调用同一 IDE APK 的 PhoneBuild、ModuleBundle 和 Globals。只使用固定输入和仓库样例。测量时不要同时构建或操作界面。

1. 按 [Java 开发构建](../../../tools/java-probe/README.md)生成 IDE 和各模块 JAR。探针本身不依赖 ECJ。记录 APK 的 SHA-256。
2. 用 JDK 21 的 javac、`--release 17 -encoding UTF-8`，类路径包含本机 android.jar 及 phone-build、runtime-core、runtime-host、host-contract 的 build/libs 下对应模块 JAR。将 AotComparison 及内部类单独送入同一固定 D8，指定 `--min-api 34 --lib <android.jar> --output bench.zip`。
3. 在临时 Android 14 只读 AVD 的独立测试目录放入 bench.zip、native-ide-debug.apk 和 samples/lua-releases/phone/lookup_status.lua。令两个代码文件只读，在该目录用 adb shell 运行以下命令，每次使用新进程。

```sh
CLASSPATH="$PWD/bench.zip:$PWD/native-ide-debug.apk" app_process /system/bin com.nekolaska.probe.AotComparison "$PWD"
```

第二次独立进程可在命令末尾追加 `reverse`，反转每组的编译及批次顺序。旧脚本不加参数仍可运行。首次构建包含类初始化，各方案的单次构建时间不能直接外推为日常编辑延迟。

## 同源对照

`AotComparison <root> weight [reverse]` 将权重改成调用方传给 `function(n, weight: Float)` 的参数，循环内使用 `total+=score(i,weight)`。权重 1.25 与次数 500 在计时前准备。沿用下面四组方案和轮换顺序，校验浮点结果 156812.5。跨版本比较时使用同一份探针和相同的带标注源码，单独对照两个包的 `TYPED_CLASS`。桌面 `MixedNumericBenchmark` 通过 `NELUA_MIXED_BENCH=weight` 选择传参版，`1` 仍为字面量版。

`AotComparison <root> mixed [reverse]` 对照全 VM 和显式 Class 各自有无参数标注的四组输入。`score(points: Int, weight: Float)` 返回 `points * weight + 0.5`，无标注版本仅移除两处类型。每次调用对 1 到 500 逐个计分，权重 1.25，校验浮点结果 156812.5。每批 12 次调用，预热 12 批、计时 21 批，轮换顺序。`CLASS` 与 `TYPED_CLASS` 的 p50 相除衡量混合方法的收益；日志末尾的 `ratio` 仍是无标注 VM 对无标注 Class。独立进程正反序都要保留，构建与加载单列。

`vm-loop` 固定 main.lua 的同一份源码，每次调用对 1 到 500 的整数逐个加一再求和，预期 125750。各方案使用独立 Globals 和模块缓存。读取 `assets/modules.list` 区分 VM、带伴随类的 PARTIAL、整模块 CLASS，再检查实际返回的函数。DEX 大小仅供记录。

| 方案 | 入口及循环 |
| --- | --- |
| VM | 全部在 VM |
| LEAF | 单独提取 inc，返回的求和函数仍为 Lua 闭包 |
| GROUP | inc 和循环一起编译，返回的求和函数由当前 DEX 加载器提供 |
| AUTO | 产品默认决策，允许完全留在 VM |

四组计时后另做一次 SHADOW 编译，只打印分阶段报告和建议，要求用户代码 SHA-256 与 AUTO 相同。探针模式仅用于对照，无需更改工程配置。

保留三组 VM 和 AUTO 样本。`lookup` 使用原生页面的实际错误文案，`leaf` 从宿主调用单个加一函数，`class-loop` 将同一循环放在 logic.lua 并由入口 require。样本名沿用历史记录，实际选择以 modules 和 export 为准。

## 静态布局首次加载

将仓库 `samples/lua-releases/phone/res/layout/main.lua` 原样复制为设备测试目录的 `layout.lua`，运行 `AotComparison <root> layout [reverse]`。探针在 VM 和显式 Class 方案各编译一次，用 logic.lua 作为布局模块名。构建、装载模块包和 DEX 加载器的耗时单列。

每轮创建独立 Globals 并安装模块。直接调用 require('logic') 两次。首次要求返回布局表与真实模块路径，第二次要求只返回同一个表。两种方案的表按键和值递归比对。轮换顺序，预热 12 轮后计 21 轮。`first_p50_ns` 和 `first_p95_ns` 包含首次 require、模块绑定、执行与构表，`cached_p50_ns` 和 `cached_p95_ns` 是同一状态中的缓存命中。新状态创建、表比对和销毁在计时外。没有 Android View 实例化或首帧测量。

## 一维数值表

运行 `AotComparison <root> numeric [reverse]`。无需外部输入，基线和候选使用同一探针。每个状态在预热前独立填充 999 项、从 1 起始的稠密 Lua Table，热批只调用 Lua 函数。每批 12 次，分别对照全 VM 与显式 Class。reverse 同时反转场景、构建及调用轮换顺序。

| 场景 | 归约表达式 | 校验值 |
| --- | --- | --- |
| numeric-sum | 整数 a[i] = i，按 #a 求和 | 499500 |
| numeric-dot | 浮点 a[i] = i/16，b[i] = (1024-i)/32，按参数 n 累加 a[i]*b[i] | 348934.5703125 |
| numeric-squares | 同一浮点输入按 #a 累加 a[i]*a[i] | 1300130.859375 |

浮点样例使用二进制精确分数。结果逐批检查。ratio 为 VM 对 Class 的中位耗时比。计时不含填表、发射及加载，不能直接推断特定快路径的命中次数。

## Java 基础类型数组

追加 `arrays` 只运行数组样本，无需 lookup_status.lua。第二个独立进程追加 `arrays reverse`，同时反转类型顺序和执行计划顺序。基线和候选使用同一份探针，切换 CLASSPATH 中的 IDE APK。无需将候选新增的数组实现加入探针。

```sh
CLASSPATH="$PWD/bench.zip:$PWD/native-ide-debug.apk" app_process /system/bin com.nekolaska.probe.AotComparison "$PWD" arrays
```

两种样本都从入口 require 加载 logic.lua，分别对照 VM 和显式 Class。模块加载时通过 java.bind 取得 Integer.TYPE 或 Double.TYPE。每次调用用 `arrayType[255]` 新建 Java 数组，从下标 0 到 254 逐项写入，再单独循环读出并求和。array-int 写入 `i*2+1`，期望 65025。array-double 写入 `i+0.5`，期望 32512.5，可检出小数截断。每批 4 次，ratio 为 VM 中位数除以 CLASS 中位数。耗时包含数组分配、索引及算术，不能直接等同单次索引开销。

## ArrayList 调用

按上文单独编译探针，使用可信测试 IDE 和临时设备目录。追加 `arraylist` 只执行集合样本，无需复制 lookup_status.lua。第二进程可追加 `arraylist reverse`。

```sh
CLASSPATH="$PWD/bench.zip:$PWD/native-ide-debug.apk" app_process /system/bin com.nekolaska.probe.AotComparison "$PWD" arraylist
```

在四个独立状态安装相同 Java 桥，入口统一由 VM 调用 logic.lua。VM 与 CLASS 使用直接点调用。BOUND_VM 与 BOUND_CLASS 在循环前获取已绑定的 add、size、get，随后通过局部值调用。CLASS 两组显式选中 logic.lua，校验模块清单及导出函数加载器。四组共用同一 APK，绑定调用只对照当前桥的通用路径，不能等同历史版本或证明某条内部指令的命中次数。

每次新建 ArrayList，再执行 100 次 add(i)、size() 与 get(i-1)。检查 add 成功，并将后两项相加累积，预期 10100。每批 4 次，计时包含构造与绑定。此场景 ratio 是直接点调用 VM 的中位数除以直接点调用 CLASS 的中位数。分析绑定差异时在同一后端内对比两种调用方式。

## 指标

[InferenceComparison](InferenceComparison.java) 使用同一套构建方式，主类参数为测试目录和可选的 `reverse`。目录内的 classifier.lua 返回接收模型表的工厂，工厂返回预测函数，输入 784 项一维表，输出 10×1 表。model.bin 使用大端 int 隐藏层大小、int 样本数，随后按行存储 double 矩阵 B_I_H、W_I_H、B_H_O、W_H_O 和全部输入。基准只计热推理，另报构建与装载。对照全 VM 与显式编译 logic.lua 的 Class，逐项比较输出。模型、输入与私人项目源码留在本地测试目录。

同一探针可用 `InferenceComparison <root> [forward|reverse] auto`，改为全 VM 对照产品自动计划，不填写显式模块清单。查看 `INFERENCE AUTO` 的 module（VM、PARTIAL 或 CLASS）、predict（实际预测函数类名）和 hit（预测函数是否由本次 DEX 加载器提供）。hit=false 时仍校验并测量，不能将 VM 结果记为 Class 加速。逐项分数第二列标为 auto，原显式模式仍标为 class。

每批轮换起始方案，预热 12 批后记录 21 批。lookup 和 leaf 每批 500 次，循环样本每批 6 次。每批检查最后一次结果与预期及其他方案一致。输出批内单次平均耗时的中位数和第 95 百分位，单位 ns，包含从 Java 进入 Lua 的成本。ratio 为 VM 中位数除以 AUTO 中位数，大于 1 表示自动方案更快。

`build_us` 为 PhoneBuild 编译时间，`load_us` 包含 DEX 装载、模块安装及入口初始化，其中 `require_us` 单列入口初始化，不能重复相加。清单检查、创建 Globals 和结果断言均在计时外。结果不能代替手机上的交互延迟、内存和电量数据。
