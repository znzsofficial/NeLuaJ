# NeLua 工程与单文件编译器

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
$cli = './compiler/build/install/compiler/bin/compiler.bat'
$d = 'D:/NeLuaJ-Test/example'
./tools/with-test-temp.ps1 $cli jvm "$d/price.lua" "$d/out"
./tools/with-test-temp.ps1 $cli vm-local "$d/price.lua" "$d/out"
```

| 目标 | 输入 | 产物 |
| --- | --- | --- |
| vm | 标准 Lua，不支持示例中的 += | 源文件名加 .luac，供候选内核加载 |
| vm-local | LOCAL_PLUS 局部子集，经 IR 展开 | 与 vm 同名，比较两者时分目录 |
| jvm | LOCAL_PLUS 的有符号 64 位整数子集 | 按包名落盘的 Java 8 Class，入口为 `public static long run()`，示例期望 121 |

### 动态 Class 与轻量任务

单文件 `jvm-dynamic` 使用 APPLICATION 的动态子集，入口为 `public static Varargs run(Globals)`。由调用方在所属状态的执行锁内调用，链接 runtime-core。支持 Lua 字节字符串、浮点和整数混算、nil 与布尔、部分表构造和读取、分支、空安全与多返回。仅在调用方显式安装受信任 Java 上下文和桥后才可绑定类或调用 Java。见[动态测试](src/test/java/com/nekolaska/compiler/DynamicClassTest.java)。模块、动态闭包、表成员写入及 await 暂时拒绝。整数专用 jvm 目标保留自己的调用与捕获实现，不自动切换目标。

[LightTask](LIGHT_TASK.md) 另行验证无栈暂停和恢复，使用相同的 IR 和恢复状态。暂不与普通 VM 产物混用。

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

[共享 IR](src/main/kotlin/com/nekolaska/compiler/CompilerInput.kt) 以局部声明标识捕获单元。单独的调用语句丢弃结果，括号内的调用只取一个结果，参数、初始化及返回列表末尾的裸调用保留结果数量。VM 目标保留源程序的调用与控制流，仅展开局部加赋值。vm-local 不接受全局引用、成员调用、匿名函数、变参和循环跳转。需要标准 Lua 全量语法时显式使用 vm。

[Class 后端](src/main/java/com/nekolaska/compiler/JvmClassBackend.java) 直接消费绑定后的 IR。生成类无需 Lua 或 ASM 运行库。支持等长初始化、块内遮蔽、单变量写回、加减乘、取负与单值返回。整型具名局部函数可直接调用自身或已绑定的函数，可通过共享 long[] 单元读写上层整数局部量。嵌套与递归调用传递相同单元，仍拒绝函数逃逸。比较条件可驱动 if/elseif/else 和 while。整数运算按 64 位回绕。拒绝未初始化变量、越界字面量、除法、动态调用和多返回。Class 名取决于文件名和源码，行号表按语句生成。

[双后端设备验证](../tests/README.md#双后端与任务宿主) 用独立测试应用把固定样例交给 D8 或 R8。该流程与 IDE、Builder 的现有产物格式隔离。

## 应用模块编译

通用入口以含 main.lua 的目录为根。在安装上述 CLI 后执行下列命令。check 仅报告依赖、挂起点或诊断。project 需要与输入互不包含的全新目录，最后写入 modules.list。

```powershell
$src = 'samples/lua-cards/src/main/assets'
./tools/with-test-temp.ps1 $cli check $src
./tools/with-test-temp.ps1 $cli project $src 'D:/NeLuaJ-Test/cards-export'
```

目录遍历限制为 4096 项，不跟随链接。最多 128 个模块，单文件 128 KiB，源码和产物各有 2 MiB 总预算。内存调用 `ApplicationCompiler.compile(Map<String,String>)` 接收以 / 分隔的相对路径和源码快照，可覆盖未保存缓冲。`Result.ok()` 为真时才消费 artifacts。失败时保留诊断与可用报告，未定位的错误不附会到第一行。

在仓库根目录执行 `./tools/with-test-temp.ps1 ./gradlew.bat :compiler:compileCards`。任务从[卡片应用](../samples/lua-cards/README.md)的 assets 目录读取 Lua 文本，经 [ApplicationCompiler](src/main/java/com/nekolaska/compiler/ApplicationCompiler.java) 编译到 compiler/build/cards。输出保留相对目录，将 .lua 改为 .luac。编译器最后生成按模块名排序的 modules.list，每行一个逻辑源码路径，宿主无需手写模块名清单。项目检查全部成功后由 Sync 发布，删除上一次构建遗留的模块。

APPLICATION 的 VM 路径支持数值与通用 for、repeat、break、continue、顺序字段、计算键、长度及[复合赋值](../docs/language-runtime/03-language.md#现代语法试验)。复合目标在绑定 IR 中保留接收者和键，VM 发射时使用独立局部量。continue 只跳到所属循环的尾部，repeat 条件仍可见本次循环的局部量。应用宿主提供 pairs、ipairs、next，使用新版循环前需同步重建 host.jar、Runner 与 Runtime 模板。Class 和轻量任务后端对未支持节点显式拒绝。

APPLICATION 方言与 vm-local 共享语法树及绑定 IR，额外支持具名字段表、点号成员访问和方法定义、匿名闭包、多目标赋值、逻辑运算、拼接及宿主提供的 ui、await 和可选 java。只接受静态字面量 require。局部同名变量仍按词法作用域绑定。应用要有 main 模块，所有静态依赖须在包内唯一解析。[IR 元数据遍历](src/main/kotlin/com/nekolaska/compiler/ProgramMetadata.kt) 同时覆盖参数及嵌套闭包。模块循环由 VM 在真正加载时检测。

冒号调用只计算一次接收者，再查找方法并把同一接收者作为首个实参。冒号定义的隐式 self 以参数列表左括号的位置为声明标识，支持局部遮蔽和嵌套闭包捕获。动态下标可读写，多目标赋值先记录左侧接收者和键，再求右值。复合赋值仍只支持局部变量。

`await(operation, ...)` 直接调用最多带 16 个标量参数，末尾多返回展开后宿主再次检查。局部同名函数及表方法不计入。[挂起点分析](src/main/kotlin/com/nekolaska/compiler/SuspensionLiveness.kt) 对分支合并、循环回边及闭包捕获做保守分析。按模块内 UTF-16 声明位置区分普通局部量 locals 和需共享身份的 cells。results 标记单值、开放返回或丢弃，temporaryCount 给出已求值操作数的暂存槽数。frames 按函数列出最大容量和从状态 1 开始的恢复点。顶层函数标记为 -1，低于 -1 的编号仅区分合成绑定。每个点和每个保留项各计一项，单模块最多 131072 项，工程最多 524288 项。报告覆盖嵌套函数，不描述动态调用链。标量轻量任务使用其中的顶层帧。

构建不执行 Lua 代码。VM 后端仍将兼容文本交给内核生成调试字节码，宿主加载包内产物。工程输出目前只走 VM，单文件 jvm 目标独立检查整数子集。动态加载及任意全局写入未纳入应用方言。回归见 [ApplicationCompilerTest](src/test/java/com/nekolaska/compiler/ApplicationCompilerTest.java)。

## 现代方言与 Builder 交接

工程内带 `--!nelua` 首行标记的模块先经过[现代前端](../docs/language-runtime/03-language.md#现代语法试验)，再进入 APPLICATION。标注冲突可阻止整个快照发布。兼容展开的标记位置与局部加赋值的源码映射组合使用。文件名和位置均相对原始输入。

```powershell
./tools/with-test-temp.ps1 $cli bundle $src 'D:/NeLuaJ-Test/cards-bundle'
./tools/with-test-temp.ps1 $cli verify 'D:/NeLuaJ-Test/cards-bundle'
```

bundle 在原资源布局外增加 nelua.manifest。首三行依次为 nelua-bundle/1、application/1 与 luajvm-55-format0-le/1，后接按路径排序的 SHA-256、长度和路径。[BundleReader](src/main/java/com/nekolaska/artifact/BundleReader.java) 可单独按 Java 8 编译，校验清单、文件集、模块名、字节码头和预算后返回资源字节快照。同级 Builder 的 bundle-runtime 模块已在电脑端直接消费核验后的快照。见[联合构建](../tests/runtime/pipeline/README.md)。摘要无法证明来源，输入限私有可信目录。正式 Builder 与旧底包当前均不消费该格式。
