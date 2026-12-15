# NeLuaJ+ 候选 JVM 内核

本模块只面向 JDK 21 的隔离实验。保留 `org.luajvm` 包名，便于比较上游和独立维护。未引入上游 Android 宿主、构建插件、UI、测试资源及发布仓库。直接把此 JAR 放入 Android 不能替代字节码适配、线程 SPI、压缩与 ART 验证。标准库有 I/O 和调试能力，仅执行受信任的固定样例。

## 来源与许可

- [zhihulite/luajvm 的固定提交](https://github.com/zhihulite/luajvm/tree/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d/luajvm-core/src/main/java) 为 `5ab07663c5cec6866caf2f7fb2b5e101cd008a7d`。仅导入 `luajvm-core/src/main/java` 的 91 个 Java 文件，对应 Git 树 `75bb251d42351bb240aba7d49225fed1782325f9`。保留[上游 MIT 声明](src/main/resources/META-INF/LICENSE-luajvm.txt)。
- 上游标明基于 [Lua 5.5.1 源码](https://github.com/lua/lua/blob/7579fc9d/lua.h)。保留该版本 lua.h 末尾的 [Lua 许可](src/main/resources/META-INF/LICENSE-lua.txt)。两个声明均放在 JAR 资源目录。未来分发 Android 制品时另行核对合并和展示结果。

[BaseLib](src/main/java/org/luajvm/lib/BaseLib.java) 在本地抽出 installIterators、installError 和 tryLua。应用宿主选择性注册迭代器、tostring 和 error。tryLua 复用受保护调用的栈恢复路径，只捕获 LuaError，供 [LuaControl](../runtime-host/src/main/java/com/nekolaska/host/LuaControl.java) 执行编译器生成的异常处理代码。

## 受信任调用

[TrustedJava](src/main/java/org/luajvm/bind/TrustedJava.java) 是本地新增的显式入口。宿主按状态安装后可绑定公开类，使用完整参数类型选择构造器和方法，也可访问公开字段和创建接口代理。类解析沿用 JavaLib 的加载器顺序。反射入口须在 R8 中保留。此权限允许执行应用进程有权执行的操作，不能向不可信脚本开放。

```lua
local point = java.new("android.graphics.Point", "(int,int)", 3, 7)
java.call(point, "offset(int,int)", 5, 4)
local Color = java.bind("android.graphics.Color")
local color = java.call(Color, "parseColor(java.lang.String)", "#112233")
```

## 本地修改

2026-12-15 保留上游包结构。以下列出本地维护的差异。

| 文件 | 原因与改法 |
| --- | --- |
| [LuaVM](src/main/java/org/luajvm/vm/LuaVM.java)、[FlatIFor](src/main/java/org/luajvm/vm/FlatIFor.java)、[LuaThread](src/main/java/org/luajvm/core/LuaThread.java) | 可选取消检查由宿主绑定在任务协程上。整数循环优化会绕过取指循环，两条路径都要轮询。只有 VM 执行线程可以主动关闭自身，复用原有关闭和清理机制。 |
| [Globals](src/main/java/org/luajvm/core/Globals.java)、[LuaStates](src/main/java/org/luajvm/core/LuaStates.java) | 宿主准备入口、执行及退出时保存和恢复线程所属状态。多页并行时，接口代理按实际执行归属判断能否同步返回。 |
| [Coercion](src/main/java/org/luajvm/bind/Coercion.java) | 与编辑器共用 [JavaIntegral](src/main/java/com/nekolaska/rules/JavaIntegral.java) 的整数范围及匹配成本。拒绝超出 byte、short、char 和 int 范围的 Lua 整数，包括跳过重载评分的单方法转换。浮点数与 Number 包装对象仍走各自路径。 |
| [MemberSupport](src/main/java/org/luajvm/bind/MemberSupport.java) | 参数评分和转换共用 [JavaArity](src/main/java/com/nekolaska/rules/JavaArity.java) 检查固定与可变参数数量。IDE 只编入此规则目录。 |
| [PackageLib](src/main/java/org/luajvm/lib/PackageLib.java) | Windows 可执行路径展开移到 [JVM 源集](src/jvm/java/org/luajvm/lib/ExecutableDirectory.java)。[Android 实现](src/android/java/org/luajvm/lib/ExecutableDirectory.java) 保留原路径，避免引用 ProcessHandle。 |
| [LuaThread](src/main/java/org/luajvm/core/LuaThread.java) | 恢复协程时绑定执行状态。用 SPI 定义类的加载器查找唯一线程提供者，缺失或重复均失败。将虚拟线程调用移到 [JVM 专用实现](src/jvm/java/com/nekolaska/runtime/JvmCoroutineThreads.java)，Android 测试只打包平台线程实现，避免 R8 解析虚拟线程 API。 |
| [JavaMethod](src/main/java/org/luajvm/bind/JavaMethod.java) | Overload 用 Lua 参数的类缓存选中的方法，但同一类的整数可以跨越 int 范围。移除命中和写入，每次按实际值评分。 |
| [JavaConstructor](src/main/java/org/luajvm/bind/JavaConstructor.java) | 构造器有同样的缓存方式。使用相同的逐次选择策略。 |
| [JavaLib](src/main/java/org/luajvm/bind/JavaLib.java) | 新增按状态发布的加载器快照。导入、按名构造、绑定和包查找共享解析顺序，优先宿主类，只有找不到类才尝试下一项。包节点不再永久记忆同名类或失败查询。 |
| [JavaClass](src/main/java/org/luajvm/bind/JavaClass.java) | 指定加载器时先解析实际 Class，再按 Class 身份复用包装。默认加载器的专用缓存不复用于动态类。 |
| [Lexer](src/main/java/org/luajvm/compiler/Lexer.java) | SourceError 继承 LuaError，保留上游短消息并单独传递完整源标识、行号和详情。编译器在同一次请求内核对完整标识，未定位的异常不从任意字符串猜行号。 |

新增 [PageJavaContext](src/main/java/com/nekolaska/runtime/PageJavaContext.java) 为每个页面保存代理根，页面关闭时解除监听器对 Lua 的持有。跨线程 void 事件排队，同状态内的同步调用可返回值。对照见 [PageJavaContextTest](src/test/java/com/nekolaska/runtime/PageJavaContextTest.java)。

[ProjectLoadersTest](src/test/java/com/nekolaska/runtime/ProjectLoadersTest.java) 用两个隔离加载器加载同名类。调用 publishClassLoaders 后使用新快照，旧 classLoaders 字段只用于从未发布过快照的上游调用方。切换仅影响后续查找，已存入变量的类和实例保留身份。Globals 仍持有类包装，不能保证切换时立即卸载；宿主应随工程关闭并释放整个状态。未验证 Android 动态 DEX。

保留反射成员元数据缓存、原有参数评分和调用路径。代价是重载调用重新扫描候选列表，尚无设备性能数据。本次未改变缺少合适重载时的强制转换规则。回归见 [OverloadResolutionTest](src/test/java/com/nekolaska/runtime/OverloadResolutionTest.java)，覆盖方法、构造器双向传值及 StringBuilder 连续追加。历史 [A 阶段夹具](../docs/language-runtime/01-first-batch.md) 仍以未改动的上游提交复现失败。

## 同步步骤

1. 独立检出目标提交。用 `git rev-parse HEAD:luajvm-core/src/main/java` 确认来源，复核许可证、依赖、平台接口和类清单。
2. 用 `git diff --no-index --ignore-cr-at-eol <上游主源码目录> runtime-core/src/main/java` 对照当前差异。先审查上游自基线以来的变动，再逐项重放仍有必要的本地修改，避免全量覆盖工作区。
3. 在本体根目录通过 `./tools/with-test-temp.ps1 ./gradlew.bat --offline :runtime-core:test` 验证本地内核。若上游已修复重载，先在未打补丁的候选版本验证回归，再移除重复改动。同步更新来源、差异表及双引擎对照证据。
