# NeLua 工程与单文件编译器

[application-frontend](../../compiler/application/src/main/kotlin/com/nekolaska/compiler/CompilerInput.kt) 负责绑定、共享 IR 与挂起点分析。[phone-compiler](../../compiler/phone/src/main/kotlin/com/nekolaska/compiler/PhoneDirect.kt) 持有直接 VM 发射器，桌面和 Android 通过 DirectBytecode 使用同一实现。桌面模块保留 CLI、文本 VM、动态 Class、轻量任务与工程工具。当前手机构建见[新版单包](../../docs/language-runtime/09-project-build.md#新版单包)，旧产物对照见[原生双包历史](../../tests/runtime/pipeline/README.md#原生双包历史)。

使用 JDK 21。单文件模式读取指定的 UTF-8 文件（最大 128 KiB），输出路径已存在时拒绝覆盖。不会加载生成物或自动切换后端。示例在新的测试目录保存以下 price.lua。

```lua
local base = 100
local count = 3
base += count * 7
return base
```

在仓库根目录运行以下命令。

```powershell
./tools/with-test-temp.ps1 ./gradlew.bat :compiler:installDist
$cli = './compiler/vm/build/install/compiler/bin/compiler.bat'
$d = 'D:/NeLuaJ-Test/example'
./tools/with-test-temp.ps1 $cli jvm "$d/price.lua" "$d/out"
./tools/with-test-temp.ps1 $cli vm-local "$d/price.lua" "$d/out"
./tools/with-test-temp.ps1 $cli vm-direct "$d/price.lua" "$d/direct"
```

| 目标 | 输入 | 产物 |
| --- | --- | --- |
| vm | 标准 Lua，不支持示例中的 += | 源文件名加 .luac，供候选内核加载 |
| vm-local | LOCAL_PLUS 局部子集，经 IR 展开 | 与 vm 同名，比较两者时分目录 |
| vm-direct | APPLICATION 子集，直接生成 Prototype | 带行号的 .luac，仅用于实验和后端对照 |
| jvm | LOCAL_PLUS 的有符号 64 位整数子集 | 按包名落盘的 Java 8 Class，入口为 `public static long run()`，示例期望 121 |

### 直接生成 VM 字节码

[DirectVmBackend](src/main/kotlin/com/nekolaska/compiler/DirectVmBackend.kt) 从已绑定的 IR 分配寄存器，按词法作用域回收。先求值全部右侧表达式，再从右向左提交局部赋值。[VmCode](../../compiler/phone/src/main/kotlin/com/nekolaska/compiler/VmCode.kt) 管理常量池、跳转回填、行号增量和绝对行号。字符串和浮点数按单个词元复用内核解码，产物直接由 LuaChunk.dump 序列化。无需展开程序再交给文本编译器。

直接 VM 与动态 Class 的共享分析不生成兼容文本。显式兼容编译在目标阶段检查展开容量，原稿超限仍在前端拒绝。见[分析与兼容展开](../../docs/language-runtime/05-compiler.md#分析与兼容展开)。

支持标量、局部变量、赋值、多值返回、算术、比较、短路、if、when、while、repeat 和数值 for。

- [VmTables](../../compiler/phone/src/main/kotlin/com/nekolaska/compiler/VmTables.kt) 处理混合表构造、字段与下标读写、嵌套解构。多目标赋值先保存各写入地址，再求右值，最后反向写入。
- [VmBindings](../../compiler/phone/src/main/kotlin/com/nekolaska/compiler/VmBindings.kt) 处理局部函数、递归和跨层捕获，退出作用域或跳出循环时关闭捕获单元。
- [VmCalls](../../compiler/phone/src/main/kotlin/com/nekolaska/compiler/VmCalls.kt) 处理普通调用、方法、可变参数和尾部多值展开。静态 require、await 请求、async 和前缀 await 依赖宿主提供与文本 VM 相同的环境。编译时不加载模块或启动任务。

- 泛型 `for` 处理迭代器的第四个关闭值。[VmCleanup](../../compiler/phone/src/main/kotlin/com/nekolaska/compiler/VmCleanup.kt) 通过宿主 LuaControl 协议和 VM 关闭槽执行 `defer`、`try/catch/finally`。空安全调用可作为多值尾项，接收者为 nil 时只返回一个 nil。字符串插值按顺序对每个表达式取单值并调用环境中的 `tostring`。

### 动态 Class 与轻量任务

两者从 [FlowGraph](../../compiler/application/src/main/kotlin/com/nekolaska/compiler/FlowGraph.kt) 读取 if、while、repeat、数值 for 和循环跳转。动态 Class 生成的数值循环需要配套 runtime-core 中的 NumericFor，轻量任务只接受整数循环。动态 Class 通过配套的 `GenericFor` 执行同步泛型迭代及第四值关闭协议；需要挂起时使用 VM。

单文件 `jvm-dynamic` 使用 APPLICATION 的动态子集，保留零实参入口 `public static Varargs run(Globals)`。模块加载器优先调用 `public static Varargs run(Globals, Varargs)`，让顶层 `...` 收到 `require` 传入的模块名和源码路径。仅旧类缺少此重载时使用单参数入口。见[模块对照测试](src/test/java/com/nekolaska/compiler/HybridModulesTest.java)。

两个入口都由调用方在所属状态的执行锁内调用，链接 runtime-core。支持 Lua 字节字符串、浮点和整数混算、nil 与布尔、部分表构造和读取、分支、空安全与多返回。仅在调用方显式安装受信任 Java 上下文和桥后才可绑定类或调用 Java。见[动态测试](src/test/java/com/nekolaska/compiler/DynamicClassTest.java)。

支持嵌套解构、表字段和下标写入、混合多目标赋值、复合赋值、整除和位运算。多目标赋值先求值地址和右值，再从右向左提交。函数可读取 `...`，顺序表尾的 `...` 或裸调用按位置展开，保留 nil 占用的索引。支持静态 `require`，工程选编还须检查依赖闭包。计算键与顺序项混合构造、异步函数和 await 仍由 VM 执行；显式指定不支持的模块会报错。整数专用 jvm 目标保留自己的调用与捕获实现，不自动切换目标。

动态 Class 支持[同步清理和保护区](../../docs/language-runtime/16-execution.md#同步-defer)，原生主线程仍按有界策略选择。短纯函数及数值循环可按[运行时类型守卫](../../docs/language-runtime/16-execution.md#数值循环累加)使用原始数值。已有差分入口：[泛型循环](src/test/java/com/nekolaska/compiler/DynamicClassIteratorTest.java)、[defer](src/test/java/com/nekolaska/compiler/DynamicClassDeferTest.java)、[try](src/test/java/com/nekolaska/compiler/DynamicClassTryTest.java)、[循环外数值输入](src/test/java/com/nekolaska/compiler/LoopInvariantReductionTest.java)。

被捕获的局部量按声明身份分配共享单元。兄弟闭包和跨层闭包访问同一个单元，循环体中的新声明每轮独立分配。闭包通过 gcRefs 暴露持有的单元。

动态 Class 支持冒号方法调用和空安全点调用。前者先求值一次接收者并读取方法，再计算参数并传入隐式 self。后者在接收者为 nil 时跳过参数求值并返回一个 nil。取负和位非在直接计算失败时查询对应的一元元方法。 普通调用、方法和空安全调用统一通过配套 runtime-core 的 LuaCall.invokeCompiled，支持 __call 链并检查状态归属。见[调用对照](src/test/java/com/nekolaska/compiler/DynamicClassCallTest.java)。

二元算术的快速路径未命中时，生成代码继续查询左右操作数的元方法。若都不支持，抛出 Lua 错误。每个生成方法按实际执行位置记录 Lua 源码行，异常离开时只给缺少位置的 LuaError 补充 Java 诊断，保留原有 Lua 错误对象。见[行号测试](src/test/java/com/nekolaska/compiler/DynamicClassLocationTest.java)。新 Class 需配套含 LuaArith.applyCompiled 和 LuaError.withSourceIfMissing 的宿主。

[LightTask](LIGHT_TASK.md) 使用相同 IR，支持局部函数内挂起和共享捕获。页面可通过独立适配器调度预注册程序，VM 与轻量任务之间只交换标量。

### VM 局部函数与控制流

`vm-local` 也接受具名局部函数、闭包、递归、比较、if/elseif/else、while。下面的计数器演示同一捕获变量在多次调用间的变化。返回值依次为 2、4、nil。

```lua
local n = 0
local function nextValue(step)
    if step > 0 then n += step end
    return n, nil
end
return nextValue(2), nextValue(2)
```

[共享 IR](../../compiler/application/src/main/kotlin/com/nekolaska/compiler/CompilerInput.kt) 以局部声明标识捕获单元。单独的调用语句丢弃结果，括号内的调用只取一个结果，参数、初始化及返回列表末尾的裸调用保留结果数量。VM 目标保留源程序的调用与控制流，仅展开局部加赋值。vm-local 不接受全局引用、成员调用、匿名函数、变参和循环跳转。需要标准 Lua 全量语法时显式使用 vm。

[Class 后端](src/main/java/com/nekolaska/compiler/JvmClassBackend.java) 直接消费绑定后的 IR。生成类无需 Lua 或 ASM 运行库。支持等长初始化、块内遮蔽、单变量写回、加减乘、取负与单值返回。整型具名局部函数可直接调用自身或已绑定的函数，可通过共享 long[] 单元读写上层整数局部量。嵌套与递归调用传递相同单元，仍拒绝函数逃逸。比较条件可驱动 if/elseif/else 和 while。整数运算按 64 位回绕。拒绝未初始化变量、越界字面量、除法、动态调用和多返回。Class 名取决于文件名和源码，行号表按语句生成。

[双后端设备验证](../../tests/README.md#双后端与任务宿主) 用独立测试应用把固定样例交给 D8 或 R8。该流程与 IDE、Builder 的现有产物格式隔离。

## 应用模块编译

通用入口以含 main.lua 的目录为根。在安装上述 CLI 后执行下列命令。check 仅报告依赖、挂起点或诊断。project 需要与输入互不包含的全新目录，最后写入 modules.list。

`check`、`project` 和 `bundle` 末尾均可追加 `--direct`。例如 `./tools/with-test-temp.ps1 $cli bundle $src 'D:/NeLuaJ-Test/direct-bundle' --direct`。Java 调用可给 `ApplicationCompiler.compile/check/project` 或 `ApplicationBundle.export` 传入 `ApplicationCompiler.Target.DIRECT`。该选择对整个工程生效，不支持的节点会使工程失败。两个目标共享模块检查、挂起点报告与 Bundle 格式。省略选项时沿用 SOURCE。

```powershell
$src = 'samples/lua-cards/src/main/assets'
./tools/with-test-temp.ps1 $cli check $src
./tools/with-test-temp.ps1 $cli project $src 'D:/NeLuaJ-Test/cards-export'
```

目录遍历限制为 4096 项，不跟随链接。最多 128 个模块，单文件 128 KiB，源码和产物各有 2 MiB 总预算。内存调用 `ApplicationCompiler.compile(Map<String,String>)` 接收以 / 分隔的相对路径和源码快照，可覆盖未保存缓冲。`Result.ok()` 为真时才消费 artifacts。失败时保留诊断与可用报告，未定位的错误不附会到第一行。

在仓库根目录执行 `./tools/with-test-temp.ps1 ./gradlew.bat :compiler:compileCards`。任务从[卡片应用](../../samples/lua-cards/README.md)的 assets 目录读取 Lua 文本，经 [ApplicationCompiler](src/main/java/com/nekolaska/compiler/ApplicationCompiler.java) 编译到 compiler/vm/build/cards。输出保留相对目录，将 .lua 改为 .luac。编译器最后生成按模块名排序的 modules.list，每行一个逻辑源码路径，宿主无需手写模块名清单。项目检查全部成功后由 Sync 发布，删除上一次构建遗留的模块。

使用 `./tools/with-test-temp.ps1 ./gradlew.bat -PneluaDirectCards=true :runtime-host:test` 可让宿主回归使用直接编译的卡片模块。此开关只影响卡片构建，原生手机 IDE 的内置运行和配套 Builder 已通过 [PhoneDirect](../../compiler/phone/src/main/kotlin/com/nekolaska/compiler/PhoneDirect.kt) 使用相同发射器。旧 IDE 保留兼容路径。

APPLICATION 的 VM 路径支持数值与通用 for、repeat、break、continue、顺序字段、计算键、长度及[复合赋值](../../docs/language-runtime/03-language.md#现代语法试验)。复合目标在绑定 IR 中保留接收者和键，VM 发射时使用独立局部量。continue 只跳到所属循环的尾部，repeat 条件仍可见本次循环的局部量。应用宿主提供 pairs、ipairs、next，使用新版循环前需同步重建 host.jar、Runner 与 Runtime 模板。Class 和轻量任务后端对未支持节点显式拒绝。

APPLICATION 方言与 vm-local 共享语法树及绑定 IR，额外支持具名字段表、点号成员访问和方法定义、匿名闭包、多目标赋值、逻辑运算、拼接及宿主提供的 ui、await 和可选 java。只接受静态字面量 require。局部同名变量仍按词法作用域绑定。应用要有 main 模块，所有静态依赖须在包内唯一解析。[IR 元数据遍历](../../compiler/application/src/main/kotlin/com/nekolaska/compiler/ProgramMetadata.kt) 同时覆盖参数及嵌套闭包。模块循环由 VM 在真正加载时检测。

冒号调用只计算一次接收者，再查找方法并把同一接收者作为首个实参。冒号定义的隐式 self 以参数列表左括号的位置为声明标识，支持局部遮蔽和嵌套闭包捕获。动态下标可读写，多目标赋值先记录左侧接收者和键，再求右值。复合赋值仍只支持局部变量。

`await(operation, ...)` 直接调用最多带 16 个标量参数，末尾多返回展开后宿主再次检查。局部同名函数及表方法不计入。[挂起点分析](../../compiler/application/src/main/kotlin/com/nekolaska/compiler/SuspensionLiveness.kt) 对分支合并、循环回边及闭包捕获做保守分析。按模块内 UTF-16 声明位置区分普通局部量 locals 和需共享身份的 cells。results 标记单值、开放返回或丢弃，temporaryCount 给出已求值操作数的暂存槽数。frames 按函数列出最大容量和从状态 1 开始的恢复点。顶层函数标记为 -1，低于 -1 的编号仅区分合成绑定。每个点和每个保留项各计一项，单模块最多 131072 项，工程最多 524288 项。报告覆盖嵌套函数，不描述动态调用链。标量轻量任务使用其中的顶层帧。

构建不执行 Lua 代码。SOURCE 将兼容文本交给内核生成调试字节码，DIRECT 从绑定后的 IR 生成同格式字节码，宿主加载包内产物。此处的桌面工程输出目前只走 VM，单文件 jvm 目标独立检查整数子集。动态加载及任意全局写入未纳入应用方言。回归见 [ApplicationCompilerTest](src/test/java/com/nekolaska/compiler/ApplicationCompilerTest.java)。 手机端指定模块导出与自动选择的规划见[运行与打包决策](../../docs/language-runtime/16-execution.md)。

## 现代方言与 Builder 交接

工程内带 `--!nelua` 首行标记的模块先经过[现代前端](../../docs/language-runtime/03-language.md#现代语法试验)，再进入 APPLICATION。标注冲突可阻止整个快照发布。兼容展开的标记位置与局部加赋值的源码映射组合使用。文件名和位置均相对原始输入。

```powershell
./tools/with-test-temp.ps1 $cli bundle $src 'D:/NeLuaJ-Test/cards-bundle'
./tools/with-test-temp.ps1 $cli verify 'D:/NeLuaJ-Test/cards-bundle'
```

bundle 在原资源布局外增加 nelua.manifest。首三行依次为 nelua-bundle/1、application/1 与 luajvm-55-format0-le/1，后接按路径排序的 SHA-256、长度和路径。[BundleReader](src/main/java/com/nekolaska/artifact/BundleReader.java) 可单独按 Java 8 编译，校验清单、文件集、模块名、字节码头和预算后返回资源字节快照。同级 Builder 的 bundle-runtime 模块已在电脑端直接消费核验后的快照。见[联合构建](../../tests/runtime/pipeline/README.md)。摘要无法证明来源，输入限私有可信目录。正式 Builder 与旧底包当前均不消费该格式。
