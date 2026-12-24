# ECJ 内存编译探针

工程集成已由 [java-compiler](../../compiler/java/src/main/java/com/nekolaska/compiler/ProjectJavaCompiler.java) 实现。以下探针只用于隔离环境和排查依赖，工程验证优先使用 [PhoneBuild 联测](../../compiler/android/src/test/java/com/nekolaska/compiler/ProjectJavaDexTest.java)。

## 复现工程构建

先按[交接说明](../../docs/HANDOFF.md)配置本机混合构建、锁定的 r8lib 和 JDK 21。联网构建默认解析 ECJ 3.33.0。下面以已缓存依赖和本地校验的 ECJ 为例。

```powershell
$env:ORG_GRADLE_PROJECT_neluaNativeIde = 'true'
$env:ORG_GRADLE_PROJECT_neluaHybridIde = 'true'
$env:ORG_GRADLE_PROJECT_neluaPhoneD8 = 'D:/NeLuaJ-Test/preview-1218/d8-audit/r8link/r8lib.jar'
$env:ORG_GRADLE_PROJECT_neluaEcj = 'D:/NeLuaJ-Test/java-probe/ecj.jar'
./tools/with-test-temp.ps1 ./gradlew.bat --offline --no-daemon --no-parallel :java-compiler:test :phone-build:test :native-ide:assembleDebug
```

混合 IDE 使用 [基础类型声明](../java-platform/api)，构建时生成独立编译资源，设备无需安装 SDK。下方独立探针用完整 SDK 作开发对照，不代表手机支持全部 API。

## 独立探针

在仓库根目录使用 JDK 21 和 PowerShell 7。准备可信的本机 Android SDK 平台 JAR 和 [ECJ 3.33.0](https://repo.maven.apache.org/maven2/org/eclipse/jdt/ecj/3.33.0/ecj-3.33.0.jar)。下例把 ECJ 放在测试盘的 ecj.jar，不写入仓库。

```powershell
$p = 'D:/NeLuaJ-Test/java-probe'
$platform = 'D:/Programs/AndroidSDK/platforms/android-37.2/android.jar'
$out = "$p/out-$([guid]::NewGuid())"
if ((Get-FileHash "$p/ecj.jar").Hash -ne 'F7686C4960CF70C2EBC5C500A73A8CFC04541B730C18F1C5C21329889B137F45') { throw 'ECJ checksum mismatch' }
./tools/with-test-temp.ps1 javac -cp "$p/ecj.jar" -d $p tools/java-probe/JavaProbe.java
if ($LASTEXITCODE) { throw 'javac failed' }
./tools/with-test-temp.ps1 java --limit-modules java.base -Xmx64m -cp "$p;$p/ecj.jar" JavaProbe $platform $out
if ($LASTEXITCODE) { throw 'probe failed' }
```

桌面 javac 只编译探针。探针用 ECJ 内部接口，以 Java 8 语法和目标版本处理内存草稿，平台类型只读指定 ZIP，禁用注解处理。预期两条错误分别位于 `java/demo/Greeting.java` 第 4 行第 29 和 35 列（从 1 起算的 UTF-16 位置）。之后重新编译修改的草稿并检查字节变化。看到 PASS 后只取 `$out/demo/Greeting.class` 作为 D8 用户代码输入。

## Android 14 隔离验证

仅限本地只读测试 AVD。使用上面相同的源码和 ECJ 哈希。单独在空目录用 `javac --release 17` 编译探针，把生成的 JavaProbe 及内部类与 ECJ JAR 送入仓库锁定的 D8，参数为 `--min-api 34 --lib <android.jar> --output compile.zip`。把 ECJ JAR 中 org/eclipse 下的资源按原路径加入 compile.zip。缺少 parser*.rsc 或 readableNames.props 都会导致 Parser 初始化失败。还需保留诊断用 properties 文件。

设备临时目录放只读 compile.zip 和本地测试用 android.jar。用独立进程执行下列命令，检查退出码和 logcat，再从输出目录取回 Class 做 D8 转换。不要用个人设备或接受用户提供的编译器 ZIP。

```sh
CLASSPATH="$PWD/compile.zip" app_process /system/bin JavaProbe "$PWD/android.jar" "$PWD/out"
```

这里只验证单文件内存编译，没有执行用户代码。探针使用的本机 SDK 仅供开发验证。正式接入还需验证平台桩、编译器资源与授权、低版本 API、多源冲突和内存。编译器和平台桩不得随应用导出。
