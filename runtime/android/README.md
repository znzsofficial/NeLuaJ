# Android 宿主类库

从仓库根目录构建，输出 `runtime/android/build/libs/nelua-host.jar`。该 JAR 包含已适配 Android 的 VM、任务调度器和跨平台宿主代码。消费方编入 [Android 页面和渲染器](../../runtime/host/src/android/java)，再由 AGP 生成 DEX。

```powershell
pwsh -File tools/with-test-temp.ps1 ./gradlew.bat :runtime-android:jar
```

该任务使用 JDK 21 工具链。普通的 `:app` 构建无需先运行它。构建输入均来自仓库源码和固定的 Gradle 依赖，无需检出上游或传入 `-PneluaHostJar`。依赖已缓存时可以加 `--offline`。

## 消费方式

用 `project(path = ":runtime-android", configuration = "androidHost")` 选择单个 JAR，按文件依赖交给 Android 模块。这样 Gradle 会先构建归档，消费方可继续使用自己的 Android 编译目标。[嵌入运行入口](../../runtime/runner/build.gradle.kts) 在打包前排除已由 IDE 从源码编入的布局和 Java 匹配规则，保留服务配置及许可。

## 与 JVM 版本的边界

1. 从 [runtime-core 主源码](../../runtime/core/src/main/java) 和 [Android 源集](../../runtime/core/src/android/java) 编译原始类，跳过 `org/luajvm/tools`。这里不使用桌面 JAR、`src/jvm` 的可执行目录实现或虚拟线程提供者。
2. 构建工具调用 [PrepareCore](../../tests/runtime/art/PrepareCore.java)，与 [ART 脚本](../../tests/runtime/art/build.ps1) 的 `-HostBundle` 路径共用兼容调用表。用原始类解析继承关系并重新计算栈帧。每次实际重写前清空专用输出目录。ASM 9.9 和 asm-commons 9.9 只进入重写器的类路径。
3. 以改写后的类为编译依赖，编译平台线程实现、Java API 适配层、[runtime-async](../../runtime/async/src/main/java) 和 [runtime-host](../../runtime/host/src/main/java)。归档保留 `META-INF/nelua.runtime` 与唯一的 Android 协程 SPI。Android 目前仍使用平台线程。
4. `jar` 对条目排序并固定时间戳，检查必要的类、许可与服务文件，拒绝打入桌面线程实现、命令行工具、重写器或 ASM。与脚本生成的归档比对时按条目内容检查，归档元数据与压缩结果可能不同。

比较整包 SHA-256 时应使用相同 JDK、Gradle 和源码字节。资源原样入包，新的 Git 检出按仓库的 [.gitattributes](../../.gitattributes) 使用 LF。旧工作区若仍有 CRLF 的许可或 SPI 文件，即使每个 class 相同，归档哈希也会变化。原脚本的清单还含有构建 JDK 写入的 `Created-By` 字段。

## 固定来源与许可

以下五个文件直接取自 [zhihulite/luajvm 的固定提交](https://github.com/zhihulite/luajvm/tree/5ab07663c5cec6866caf2f7fb2b5e101cd008a7d) `5ab07663c5cec6866caf2f7fb2b5e101cd008a7d`，保留原始内容。上游采用 [MIT 许可](../../runtime/core/src/main/resources/META-INF/LICENSE-luajvm.txt)。

| 本模块文件 | 上游相对路径 |
| --- | --- |
| [CoreRewriter.java](src/rewriter/java/org/luajvm/rewriter/CoreRewriter.java) | `buildSrc/src/main/java/org/luajvm/rewriter/CoreRewriter.java` |
| [Rewrite.java](src/rewriter/java/org/luajvm/rewriter/Rewrite.java) | `buildSrc/src/main/java/org/luajvm/rewriter/Rewrite.java` |
| [JavaApiCompat.java](src/main/java/org/luajvm/android/compat/JavaApiCompat.java) | `luajvm-core-android/src/main/java/org/luajvm/android/compat/JavaApiCompat.java` |
| [AndroidCoroutineThreads.java](src/main/java/org/luajvm/android/runtime/AndroidCoroutineThreads.java) | `luajvm-android/src/main/java/org/luajvm/android/runtime/AndroidCoroutineThreads.java` |
| [CoroutineThreads SPI](src/main/resources/META-INF/services/org.luajvm.spi.CoroutineThreads) | `luajvm-android/src/main/resources/META-INF/services/org.luajvm.spi.CoroutineThreads` |

JAR 同时包含 `META-INF/LICENSE-luajvm.txt`、[Lua 5.5.1 许可](../../runtime/core/src/main/resources/META-INF/LICENSE-lua.txt) 和根目录 `LICENSE`。根目录许可与上游 `LICENSE` 内容一致，由同一份 MIT 声明生成。内核的本地修改与平台差异见 [runtime-core](../../runtime/core/README.md)。
