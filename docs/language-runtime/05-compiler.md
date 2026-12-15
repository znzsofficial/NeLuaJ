# 前端、IR 与执行后端

[总览](README.md) · [方言与类型](03-language.md) · [编译器实现说明](../../compiler/README.md)

## 前端拆分顺序

Standard 的旧布局读取器与语言模块共用 `language/src/lexer/kotlin` 下的两个词法源文件。完整语言模块、APPLICATION 前端、Java 签名规则和 NeLua 布局渲染器只接入 IDE 变体。检查 APK 边界时也要检查依赖 JAR 带入的类，单独排除应用源码无法阻止这些类进入 DEX。

1. 已抽出 [LuaToken](../../language/src/lexer/kotlin/com/nekolaska/language/LuaToken.kt) 只读视图。`LayoutSource.Token` 直接实现它，保留布局所需的行列和字面量校验。现有词元列表原样传给 `LuaAstParser → LuaAst → LuaAstBindings`，节点使用左闭右开的词元区间，词元起止位置按 UTF-16 计。编辑器侧 `LuaBufferTokens → LuaAnalysisSession → LuaAstSnapshot` 继续拥有修订、缓存、增量复用和容错入口。编译实验不读这些缓存。
2. [LuaLexer](../../language/src/lexer/kotlin/com/nekolaska/language/LuaLexer.kt) 已从布局读取器分离。布局和源码分别保留字面量及预算策略。下一步复用现有方言矩阵，把 LuaJ++ 的保留字、可省略关键字和组合运算符变成显式配置。用标准模式下的 `local continue = 1`、Lua 5.5 属性和旧工程的 `continue` 语句验证差异。当前解析器仍按旧方言工作，不能当成 Lua 5.5 合规检查器。
3. 局部扩展入口只接受完整树和明确绑定。[局部展开器](../../compiler/src/main/kotlin/com/nekolaska/editor/LuaLocalLowering.kt) 负责范围检查和映射，[LuaCompiler](../../compiler/src/main/java/com/nekolaska/compiler/LuaCompiler.java) 接受虚拟文件名、方言和正文，使用裸状态按文本模式编译并导出带行号的字节码。标准模式直接由目标编译器检查，不先按旧方言改写。保留原文与生成位置，行号不能推导出列号。名称相同不等于绑定相同，补全推断不得改变运行语义。
4. 用同一份绑定和控制流事实支持编辑器空值、拼写、不可达、参数及类型检查。编辑环境允许残缺，编译环境拒绝残缺。编辑器和编译器已共用 language 模块，后续避免复制 AST 或另建一套分析器。

## 编译器与多后端

长期目标是让同一份 NeLua 源码既能由 VM 解释执行，也能直接生成 JVM Class，再按需由 D8 转成 DEX。保留 LuaJ++ 的旧工程入口。选择方言、选择后端和选择调试信息是三个独立决定。运行失败不能触发换引擎重跑。

```text
标准 Lua → 仅校验文本输入 → 标准 Lua 目标编译器
NeLua 子集 → 完整 AST → 语义检查、绑定 → 结构化 IR
    ├─ 现有 Lua VM 后端 → 兼容源码与位置映射 → Lua 5.5 字节码 → 解释执行
    └─ 整数及动态值子集 JVM 后端 → Class 与调试信息 → JVM 或 D8 → DEX
```

**现阶段采用小范围结构化 IR。** [CompilerInput](../../compiler/src/main/kotlin/com/nekolaska/compiler/CompilerInput.kt) 明确区分未解析的标准文本和已绑定的局部程序。后端需要的每个局部变量都有本次编译单元内的声明偏移，重名变量分开处理。语句保留作用域、声明前的初始化顺序、存储、返回列表和 UTF-16 源区间。已加入局部具名函数、递归、闭包捕获、调用、比较、条件分支与 while 循环。`x += y` 在 IR 中是读取 x、加上右值并写回同一绑定。另存的展开位置仅供 [Lua VM 后端](../../compiler/src/main/java/com/nekolaska/compiler/LuaVmBackend.java) 保留原文注释与行号。

**类型只记录有依据的信息。** 字面量区分 nil、布尔、字符串和能放入 Long 的十进制整数。超范围数字、读取和运算保留动态类型，不从拼写推导 Java int，也不把编辑器 [LuaType](../../app/src/main/java/com/nekolaska/editor/LuaType.kt) 的候选直接视为编译约束。后续先加入浮点、可空性与 Lua/Java 对象身份，再考虑局部特化。字符串当前保留原始拼写，JVM 后端必须先统一 Lua 字节串的解码语义。

**应用方言**　[卡片模块](../../samples/lua-cards/README.md) 通过 APPLICATION 进入同一绑定 IR，新增宿主读取、模块依赖、具名表字段、成员读写、多目标赋值、匿名闭包、逻辑和拼接。编译期遍历嵌套函数中的静态 require，生成包内 VM 字节码。后端只对局部 += 等必要位置做兼容展开，实际调用、表操作与多赋值仍由 VM 编译器生成指令。动态下标、冒号方法及直接调用宿主 await 已有独立 IR 表达。隐式 self 按声明位置绑定，挂起点记录结果数量语境。具体见[编译器契约](../../compiler/README.md#应用模块编译)。

**扩展门槛**　[编译器说明](../../compiler/README.md) 记录局部调用的单值截取、末尾开放与丢弃。嵌套函数按声明身份逐层传递捕获单元。应用模块目前由 VM 后端执行，执行时由 Lua 保持参数顺序及尾 nil。后续为直接发射指令明确成员接收者、下标和右值各自求值次数。循环跳转、异常清理与可挂起调用需要显式退出语义。暂不引入 SSA 或优化器。

[JVM 后端](../../compiler/README.md) 用 ASM 直接生成独立 Class，保留源文件名和语句行号。整数路径对可证明为整数的程序生成 `run()J`。八个样例已经过 JVM 与 Android 对照，含局部函数自递归和循环分支。动态值路径已用独立 [Android 探针](06-validation.md#2026-12-15-手机端编译与独立安装)对照混合值和 Java 调用。Class 的 ABI、方言版本和产物识别仍需稳定。后续对照返回数量及顺序、副作用、异常位置、体积与 ART 启动成本。

## IDE 接入顺序

1. **共享前端。** IDE 的 [application-frontend](../../application-frontend/build.gradle.kts) 按白名单编入 Kotlin 的 APPLICATION 绑定、IR、活跃量和文本发射器。编译器源集仍独立测试相同文件。候选 VM、ASM、LightTask 和桌面 CLI 不进入 IDE。下一步统一整工程诊断位置与依赖报告，消除目前重复解析。
2. **扩展现有诊断。** 已接 Sora 的浮窗和问题列表，工程依赖检查使用当前缓冲及其他文件的版本快照。下一步按工程根、方言、前端版本、文件版本及缓冲修订缓存。编辑、改名、删除及依赖变化时失效，回投前再次校验。
3. **现代语法。** 原生空安全 IR 与基础类型检查已有对照。继续做多返回约束、跨模块结构传播、可空赋值的分支合并和编辑器格式化。
4. **运行与导出。** [联合验证](../../tests/runtime/pipeline/README.md) 已跑通同签名 Runner、手机 Builder 与独立安装。IDE 传递经过 APPLICATION 降级的模块与资源快照，Builder 编译字节码，独立 Runtime 与 Runner 复用 Android 宿主。电脑端仍可直接消费 Bundle。
