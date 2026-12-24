# 手机 Java 编译的最小类型桩

当前保留本目录作为 IDE 默认平台和对照基线，暂停按新用例大规模扩写。后续见 [Java 平台实验](../../docs/language-runtime/25-java-platform.md) 和 [P1–P5](../../docs/DEVELOPMENT_ROADMAP.md#java-编译平台-p1p5)。

从主仓根目录运行 JDK 21。输出只放在构建目录或本机测试盘。

```powershell
./tools/with-test-temp.ps1 java --source 21 tools/java-platform/BuildPlatform.java D:/NeLuaJ-Test/java-probe/platform-test.jar
```

`api/` 下是手工编写的 Java 8 签名子集。生成器将声明拷贝到独立临时目录，用空引导路径、空依赖路径和禁用注解处理的 javac 编译，仅保存按名称排序的桩 Class。生成和分发都无需把本机 android.jar 装入 IDE。生成器在发布输出前验证 Android 控件正例及不可访问本机 java.io.File 的反例。另可用[内存草稿探针](../java-probe/README.md)替换平台参数复核 ECJ。

目前覆盖常用标量、字符串、集合及工具类，Android 侧含 Context、Activity、Intent、布局、基础控件及部分事件。完整范围以 api 目录的声明为准。未声明的类型与重载不可用。新增声明时核对继承关系、可见性、参数、返回值和目标 API 级别，补充正反例。

该 JAR 只供 IDE 的 ECJ 名称解析使用。绝不能加载其中的类、将其传入 D8 作为程序输入或放入导出的用户 APK。缩小类型范围也不能提供执行隔离，工程 Java 源码仍需用户信任。

## 声明核对

`java/lang/invoke` 只为 Java 8 回调提供最小编译符号。`MethodHandles` 与内部 `Lookup` 按 SDK 核对。`LambdaMetafactory` 在本机 SDK 37.2 中没有公开声明，单独核对它为包内类型、无字段、仅私有构造器，并用 ECJ 反例验证普通工程无法引用。不要把该符号列为 Android 可调用 API。调用点降级与辅助类归属见[编译契约](../../docs/language-runtime/16-execution.md#java-源码接入边界)。

混合构建 CI 通过 `-PneluaCheckAndroid=<android.jar>` 运行 PlatformLinkageTest。Windows 下可设置环境变量 `ORG_GRADLE_PROJECT_neluaCheckAndroid` 后运行 `:java-compiler:test`。测试在 SDK 中沿继承树核对公开与受保护成员的擦除描述符、静态属性和字段常量。未指定时仅跳过这项测试。SDK 只供测试使用，不能由此推断低版本可用性、泛型推导或所有重载都正确。
