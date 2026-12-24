# 编辑器和运行时的随包声明与源码

本文覆盖新版 IDE、三个空模板及由它们导出的应用。编译工具的来源另见[离线工具链](19-d8-toolchain.md)。表中是仓库计划交付的材料，正式产物仍须逐一核对。

| 产物 | 在 ZIP 中核对 |
| --- | --- |
| IDE 和所有 Runtime | `META-INF/NeLua-Platform-NOTICE.txt`、`META-INF/NeLua-Apache-2.0.txt`、`META-INF/LICENSE-lua.txt`、`META-INF/LICENSE-luajvm.txt` |
| IDE | `assets/Sora-NOTICE.txt`、`assets/Sora-LICENSE.txt`，以及 IDE 自身的打包和编译工具声明 |
| AndroidX、Material 扩展模板与 IDE | 保留各库原有的 `META-INF/androidx/.../LICENSE.txt` 和版本标记。Material 额外核对 Material Components |
| 独立应用 | 核对所选模板的声明仍在，工程自带依赖的许可证与通知另行清点。Lite 模板不预置扩展支持库，三个模板均不含 Sora |

[平台声明](../../runtime/core/src/main/resources/META-INF/NeLua-Platform-NOTICE.txt)随 Android 宿主进入各模板。这里使用 `META-INF`，打包会重建模板的 `assets`。Apache 2.0 文本与 [PackUi 的副本](../../ide/packager/src/main/assets/PackUi-Apache-2.0.txt)相同。内核基线和本地修改见 [runtime-core](../../runtime/core/README.md)。核对直接依赖可查 [IDE 构建配置](../../apps/ide/build.gradle.kts)、[模板配置](../../apps/runtime-template/build.gradle.kts)和[版本表](../../gradle/libs.versions.toml)。升级后还要按实际解析的依赖图复核传递依赖及其附加声明。

## Sora 对应源码与替换

本次使用 [Sora 0.24.7](https://github.com/Rosemoe/sora-editor/tree/0.24.7) 的原版核心 AAR，适配代码在 [ide-sora 的 SourcePane](../../ide/sora/src/main/java/com/nekolaska/ideprobe/SourcePane.java)。[上游说明](https://github.com/Rosemoe/sora-editor/blob/0.24.7/README.md)指定 LGPL 2.1 或更新版本，IDE 携带[许可原文](../../ide/sora/src/main/assets/Sora-LICENSE.txt)和[来源声明](../../ide/sora/src/main/assets/Sora-NOTICE.txt)。源码包的 `io/github/rosemoe/sora/text/AndroidEmoji.java` 另保留 AOSP 的 Apache 2.0 声明。

| 输入 | SHA-256 |
| --- | --- |
| [editor-0.24.7.aar](https://repo.maven.apache.org/maven2/io/github/rosemoe/editor/0.24.7/editor-0.24.7.aar) | `cdfdacdb3ac8605b190768d93f504935400c9aa37b773dc6f6c840311faf2b4c` |
| [editor-0.24.7-sources.jar](https://repo.maven.apache.org/maven2/io/github/rosemoe/editor/0.24.7/editor-0.24.7-sources.jar) | `bed28a8d9bb171fb0f2bdea97e4ab2308628d01a56f8e65f4a0f014619d280a1` |
| [上游 LICENSE](https://github.com/Rosemoe/sora-editor/blob/0.24.7/LICENSE) | `7ffe1954587c77dfba1cf8eb9b2ea743671fa6e63f9e7a2f258119d42e14eefe` |

1. 在同一下载位置提供与发行包对应的 NeLuaJ+ 提交和完整源码归档、Gradle Wrapper、依赖版本及构建参数、上表的 Sora 源码包和[同版构建工程](https://github.com/Rosemoe/sora-editor/archive/refs/tags/0.24.7.zip)。记录修改和各归档摘要。归档排除私钥、口令、用户工程和本机路径。
2. 在同版 Sora 工程中修改兼容实现，用其 Wrapper 构建 `:editor:assembleRelease`。取 `editor/build/outputs/aar/` 的 Release AAR，复制为 NeLuaJ+ 的 `apps/ide/libs/editor-local.aar`。
3. 在本地副本的 `apps/ide/build.gradle.kts` 中将 `implementation("io.github.rosemoe:editor:0.24.7")` 换为下列声明。直接使用本地 AAR 时需显式保留[原始依赖](https://repo.maven.apache.org/maven2/io/github/rosemoe/editor/0.24.7/editor-0.24.7.pom)，Kotlin 标准库由 IDE 的 Kotlin 插件提供。

   ```kotlin
   implementation(files("libs/editor-local.aar"))
   implementation(libs.androidx.annotation)
   implementation("androidx.collection:collection:1.6.0")
   ```

4. 准备 JDK 17 和 21、Android SDK Platform 37.2 与 Build Tools 37.0.0。可先用 `./gradlew -PneluaNativeIde=true :native-ide:assembleDebug` 验证编辑器替换。完整 IDE 按[单包构建](09-project-build.md#新版单包)生成未签名 APK。修改版使用自己的密钥签名，建议在独立设备或模拟器安装，避免覆盖原安装的数据。替换库时同步更新声明、版本及修改说明。

## 本地替换验证

2026-12-21 在独立副本 ship30-relink 给原版 AAR 内的 classes.jar 加入测试类 `io.github.rosemoe.sora.RebuildProbe`，按上面的本地依赖方式离线构建完整 Debug。替换包的 DEX 中存在该类及 CodeEditor，原候选中仅有 CodeEditor。未把替换包或测试类放入交付目录。已核验源码 JAR 的摘要，另备份同版上游工程 ZIP，摘要 `1b79f75507dbb87533d7d12a53d87f5de774eaba749396f34cc77070fbb86e6f`。本次验证了替换后 IDE 可重新链接，未从头编译上游工程。

发布前核查[LGPL 2.1 第 6 节](https://www.gnu.org/licenses/old-licenses/lgpl-2.1.en.html#section6)与实际交付方式，包括用户自行修改、为调试这些修改进行逆向工程和替换库后重建应用的条件。还需在发布位置提供对应源码并复核正式包。
