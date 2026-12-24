# 手机端 D8 的来源与离线复核

**当前决定**采用下方固定的上游 r8lib 随 IDE 分发，保留 BSD-3-Clause 声明。按实际保留类补齐第三方通知，验证导出包不包含编译工具链。项目维护者已确认这条方向，早期 SDK 整包分发讨论仅作历史记录。CI 产物切换、依赖通知和正式发布仍需分别验收。

第十三批统一发行入口。完整 IDE 同时提供 Lua VM、自动 AOT 和 Java 编译。无 D8 构建只做内部回归。[Android CI](../../.github/workflows/android.yml) 分开检查两种构建的 Debug、未签名 Release 和三个模板。新版仅上传报告，候选摘要写入日志，分发复核前不上传 APK。

## 固定上游输入

手机编译器使用 [R8 项目发布归档](https://r8.googlesource.com/r8/+/084a89126ae0596c599143df57a654646af28313/README.md) 的 [r8lib.jar](https://storage.googleapis.com/r8-releases/raw/9.2.4-dev/r8lib.jar) 与[映射](https://storage.googleapis.com/r8-releases/raw/9.2.4-dev/r8lib.jar.map)。这是固定的开发版，混合 IDE 仍限内部验证。两文件预先下载到同一目录，映射仅供核对，不进入 APK。VM 版不需要这两个文件。

| 文件 | 字节 | SHA-256 |
| --- | ---: | --- |
| r8lib.jar | 20610090 | `ac178289e9a0c88db7d86b510597d06132433e10f969a5618956c53602eff107` |
| r8lib.jar.map | 52688693 | `8683ae36c13e398dddb3b1a74f20677ee8d53bb2911e4ec9841237279ec8a912` |
| [r8.spdx.json](https://storage.googleapis.com/r8-releases/raw/9.2.4-dev/r8.spdx.json) | 80633 | `8c8e7b3d8f656bd3837402ec063c7b192cba921f391f5e19c9eb0e7939524fad` |

同版 [SPDX 2.3 原件](../../gradle/phone-r8.spdx.json) 按 CC0-1.0 存在仓库，仅供离线审计。CI 无需额外下载，APK 也不嵌入该文件。`check_d8.py --upstream` 校验三项摘要及 JAR 元数据与 SPDX 的版本、源码提交。该清单由[上游归档脚本](https://r8.googlesource.com/r8/+/084a89126ae0596c599143df57a654646af28313/tools/archive.py)与 r8lib 同批产生，包括 5 条 R8 构建记录和 68 条依赖记录。多模块可能使用同库不同版本。全部 73 条的 `licenseConcluded` 均为 `NOASSERTION`，`licenseDeclared` 只作声明线索。

逐条解压比对：上游 8119 个文件仅 `META-INF/MANIFEST.MF` 与 SDK 版本不同，SDK 另有 28 个 `com.android.tools.r8wrappers` 类。上游 8106 个 class 都有映射目标；映射内另有 260 个移除标识。保留的名称包含 Guava、protobuf、Kotlin 元数据、fastutil 和 ASM。全文未匹配 trove、jaxb、txw2、javax.activation 或 jakarta.activation，仍须复核构建依赖、内联与实际授权。不要据名称缺失删除原许可文本。

## 历史 SDK 输入对照

以下记录来自 Windows 本地 Android SDK 的 [Build Tools 独立 D8](https://developer.android.com/tools/d8)。包名取自 `package.xml`，修订号取自 `source.properties`，R8 信息取自 JAR 内的 `r8-version.properties`。

| 项目 | 值 |
| --- | --- |
| SDK 包 | `build-tools;37.0.0` |
| 输入 | `build-tools/37.0.0/lib/d8.jar`，20,528,803 字节 |
| JAR SHA-256 | `a26ee56252adcff6752c379ae255a0ad538ebec60189e078ec6855487107637d` |
| R8 | `9.2.4-dev`，上游记录 [084a89126ae0596c599143df57a654646af28313](https://r8.googlesource.com/r8/+/084a89126ae0596c599143df57a654646af28313/) |
| JAR 根目录 LICENSE | 31,313 字节，SHA-256 `c931eaa66cdf229ccab4ab97972c44620bcf4b7341dd9fa3eeddef3b9fb26c48` |
| 本机 SDK Build Tools 的 NOTICE.txt | SHA-256 `277a3df18ce82df764e35a05d734b1ee92507780eb61b30d88dea63a1cbc0f02` |

[check_d8.py](../../tools/runtime-audit/check_d8.py) 仅用 Python 3.11+ 标准库，离线检查 SDK 包标识、修订号、通知条目、JAR 及其资源摘要。SDK 总通知涵盖宿主平台工具，只记录整份文件摘要。JAR 摘要固定为上表的本地基线，尚缺 Linux 运行结果和独立上游安装包校验记录。若同版本异平台摘要不同，保留原始安装包来源、SDK 元数据及差异，复核后再更新允许的摘要。

## 离线复核

预先准备 JDK 17 和 21、Android SDK Platform 37.2、Build Tools 37.0.0、Gradle Wrapper 发行包及项目依赖缓存。首次在空缓存执行需要取得这些输入。CI 安装 SDK、解析依赖时允许联网。下面的本地复核使用 Bash，在仓库根目录执行，`ANDROID_HOME` 指向同一 SDK。Windows 可用 `python -B tools/runtime-audit/check_d8.py --sdk "$env:ANDROID_HOME"` 单独核验。

```bash
set -eu
: "${R8_DIR:?set R8_DIR to the directory containing both upstream files}"
python3 -B tools/runtime-audit/check_d8.py --upstream "$R8_DIR"
bash ./gradlew --offline --no-daemon --no-parallel -PneluaNativeIde=true \
  "-PneluaPhoneD8=$R8_DIR/r8lib.jar" \
  :phone-build:test :class-compiler:builderJar :native-ide:assembleCandidate
templates=apps/runtime-template/build/outputs/apk
python3 -B tools/runtime-audit/check_native.py --candidate "$R8_DIR" \
  --ide apps/ide/build/outputs/apk/release/native-ide-release-unsigned.apk \
  --template "$templates/release/runtime-template-release-unsigned.apk" --template-outputs "$templates"
```

内部无 D8 回归使用另一份检出，省略 `neluaPhoneD8` 和 `:class-compiler:builderJar`，改用 `:native-ide:assembleRelease` 和 `--unified --backend vm`。此构建不能通过候选检查。phone-build 核对输入 JAR 摘要，CI 另用 Python 校验映射和资源，并检查 IDE 中没有 SDK 包装类。

## 通知与发布缺口

### Preview 候选复核

保留 JAR 的完整 LICENSE 和 [R8 依赖来源](../../compiler/java/src/main/resources/nelua-notices/R8-libraries.txt)。[上游主构建](https://r8.googlesource.com/r8/+/084a89126ae0596c599143df57a654646af28313/d8_r8/main/build.gradle.kts)合并主工程与[资源压缩器](https://r8.googlesource.com/r8/+/084a89126ae0596c599143df57a654646af28313/d8_r8/resourceshrinker/build.gradle.kts)依赖，重定位包名，排除部分单库 LICENSE 和 NOTICE 文件。构建的依赖表比 JAR 的汇总通知更宽。IDE 在「参考 → 第三方声明与许可」展示补充材料，内部 VM 版和 Runtime 模板不得携带这些编译器专属声明。

本轮在 `D:/NeLuaJ-Test/preview-1218/provenance` 对固定归档执行离线检查，8,106 个类均有映射目标。下表只统计映射目标确实存在于 JAR 的原类名。依赖版本来自 SPDX，不按名称推测具体进入 DEX 的版本。

| 映射来源 | 类数 | 材料与版本 |
| --- | ---: | --- |
| Protocol Buffers | 756 | [随包原文](../../compiler/java/src/main/resources/nelua-notices/Protobuf.txt)与 [4.33.5](https://github.com/protocolbuffers/protobuf/blob/v33.5/LICENSE)、[3.25.5](https://github.com/protocolbuffers/protobuf/blob/v25.5/LICENSE) 的 LICENSE 均逐字节一致，SHA-256 为 `6e5e117324afd944dcf67f36cf329843bc1a92229a8cd9bb573d7a83130fea7d` |
| Kotlin、kotlinx.coroutines | 463、58 | Kotlin 标准库 2.3.10 和 1.9.20、metadata 2.3.10，补充 [Kotlin 归属](https://github.com/JetBrains/kotlin/blob/v2.3.10/license/NOTICE.txt)及[协程 1.9.0](https://github.com/Kotlin/kotlinx.coroutines/blob/1.9.0/LICENSE.txt) |
| AndroidX Collection、Tracing、Perfetto 协议类 | 10、32、27 | SPDX 指向 AndroidX 构建 14756173 的 Collection JVM 1.6.0-SNAPSHOT、Tracing 与 Tracing Wire Desktop 2.0.0-SNAPSHOT，补充 [Tracing Wire](https://android.googlesource.com/platform/frameworks/support/+/androidx-main/tracing/tracing-wire/build.gradle) 与 [Perfetto](https://github.com/google/perfetto/blob/main/LICENSE) 来源。链接用于查阅，快照以 SPDX 中的坐标及校验值为准 |
| Wire、Okio | 41、14 | 补充 [Wire 5.4.0](https://github.com/square/wire/blob/5.4.0/LICENSE.txt) 与 [Okio 3.9.1](https://github.com/square/okio/blob/3.9.1/LICENSE.txt) 的固定版本链接，随包保留 [Apache 2.0 全文](../../ide/packager/src/main/assets/PackUi-Apache-2.0.txt) |
| Guava、Gson、ASM、fastutil | 324、156、94、422 | 原 JAR 通知。R8 的 ASM 9.9 与下方 IDE 独立使用的 ASM 分开核对 |
| com.android.aapt、com.android.ide、com.android.resources、com.android.utils | 179、23、4、1 | AAPT2 协议及资源处理相关，保留原 JAR 通知 |

使用 `python -B tools/runtime-audit/check_d8.py --upstream <固定归档目录> --apk <混合版APK>` 核对上游归档、映射、D8 资源和实际 DEX 名单。第十二批未签名 Release 保留 8106 个上游类名，R8 命名空间另有 6447 个 DEX 名称。上游映射显示 protobuf 756、Wire 41、Okio 14、Guava 相关 324、ASM 94、Gson 156、fastutil 422。这里统计的是固定前缀下的映射，不能用来排除被内联的代码、断言二进制相同或直接作出分发许可结论。

### SPDX 与上游通知的差异

2026-12-21 从 Maven Central 下载下表五个固定版本的二进制、源码和 POM。五个二进制 SHA-256 与上游 SPDX 的对应条目逐个相符。本地复核资料在 D:/NeLuaJ-Test/preview-1218/ship30-review，未把这些额外 JAR 作为工程依赖或写入 APK。

| 输入 | 原始制品中的证据 |
| --- | --- |
| [jaxb-runtime](https://repo.maven.apache.org/maven2/org/glassfish/jaxb/jaxb-runtime/2.3.2/) 与 [txw2](https://repo.maven.apache.org/maven2/org/glassfish/jaxb/txw2/2.3.2/) 2.3.2 | 两份 POM 文件头都标识 BSD-3-Clause，与 SPDX 一致。两个 JAR 内 META-INF/LICENSE.md 摘要均为 `c56e52168c596cb8ca8dca3a648886f19924461928eb8102f5eb31710aee9e31`，NOTICE.md 摘要均为 `757d97415f437b8e48ee96694425bbcf25330a2b355348272494fdf57950391a`。R8 自带的合并通知另列 CDDL/GPL |
| [javax.activation 1.2.0](https://repo.maven.apache.org/maven2/com/sun/activation/javax.activation/1.2.0/) 与 [jakarta.activation-api 1.2.1](https://repo.maven.apache.org/maven2/jakarta/activation/jakarta.activation-api/1.2.1/) | 前者有 META-INF/LICENSE.txt 及 CDDL/GPL 源码声明，后者有 LICENSE.md、NOTICE.md 和 BSD-3-Clause POM 文件头，须分别核对 |
| [Trove4J 1.0.20200330](https://repo.maven.apache.org/maven2/org/jetbrains/intellij/deps/trove4j/1.0.20200330/) | POM 列明 LGPL 2.1。该条是构建依赖记录 |

上述包名未出现在已核对的 D8 映射中，仍不能排除内联代码。保留 R8 自带原始 LICENSE，不擅自替换其中的许可分类。发布时按实际制品和源码复核。下方旧 APK 数字仅作历史对照。

[Android SDK 条款第 3.4、3.5 节](https://developer.android.com/studio/terms) 对 SDK 再分发有一般限制，开源组件的使用、复制和分发适用各自的开源许可。[该提交的 R8 许可证](https://r8.googlesource.com/r8/+/084a89126ae0596c599143df57a654646af28313/LICENSE) 允许按 BSD 三条款分发其覆盖的二进制代码，须在随附文档或材料中保留版权、条件和免责声明，未经书面许可不得借 Google 或贡献者名义背书。

当前 JAR 的 LICENSE 列出 57 条依赖记录，SDK 总通知中 `/lib/d8.jar` 下的清单与之有差异，例如 JAR 列出 Guava failureaccess，总通知对应列表列出 JOpt Simple。JAR 将 Trove4J 标为 LGPL 2.1，将 jaxb-runtime、txw2 和 javax.activation 标为 CDDL 1.1 与带 Classpath 例外的 GPL 2.0。清单无法证明每项都进入了最终 DEX，混淆后按包名搜索也无法排除。发行前应从构建依赖和对应映射追溯保留代码，按实际版本核实授权选择。对保留的组件，核验 [Apache 2.0 第 4 节](https://www.apache.org/licenses/LICENSE-2.0) 的许可副本、修改声明与适用的 NOTICE，以及 [LGPL 2.1 第 6 节](https://spdx.org/licenses/LGPL-2.1-only.html) 的源码和重新链接等条件是否适用。

### 固定 APK 的实际类定义

2026-12-19 检查既有历史混合包 `D:/NeLuaJ-Test/preview-1218/provenance/hybrid-final.apk`，SHA-256 `71735fa5a4f125a44d41b5e241ad76ef024743adfdaa3667a7f0f8677b6cc870`。输入 `r8lib.jar`、映射和随包 LICENSE 与上表一致。用 Android SDK 37.0.0 的 `apkanalyzer dex packages --defined-only` 列出 APK 中定义的类，再用 R8 映射把混淆名对应回原包名。脚本和输出在 `D:/NeLuaJ-Test/preview-1218/d8-audit/`（`packages.txt`、`class-summary.py`、`result.txt`）。

- APK 的 22 个 DEX 定义 31,814 个类，其中 `com.android.tools.r8` 包有 14,988 个。固定 JAR 的 8,106 个类都在其中，另有 6,882 个 R8 生成的类。
- 这 14,988 个类按映射中的原包统计，包含 protobuf 756 个、Guava 相关 324 个、Gson 相关 156 个、fastutil 相关 422 个、Kotlin 相关 463 个、ASM 相关 182 个和 aapt 相关 179 个；其余是 R8 或生成类。类定义中未命中 Trove4J、JAXB、TXW2、activation、GlassFish、istack 或 FastInfoset 相关名称。JAR 的 LICENSE 仍保留这些组件的许可记录，不能按未命中就删除。
- 范围：检查的是这一份早期合稿包的**已定义类**，不含方法、字符串和资源的完整追溯，也不区分正常编译所需与未被调用的代码。比如 R8 的 Kotlin 元数据相关实现仍随包，第三方名称不出现不等于无这些代码。未据此判定全部公开发行义务已履行；该包也不含后续工作台改动，不能当作当前构建的发行候选。

无需重复编译。生成可复核的证据：在同一 SDK 下执行 `apkanalyzer dex packages --defined-only <APK> > packages.txt`，再把 `r8lib.jar`、`r8lib.jar.map` 和 `packages.txt` 放在同目录，运行对比脚本。新版包和最终发行变体应重新取结果。若考虑自建精简 D8，需固定上游提交并在产物层复核，不能只删除许可条目；当前保留官方 JAR，优先完成覆盖率和许可证据。

混合 IDE 从实际输入 JAR 复制完整 LICENSE 到 `assets/D8-LICENSE.txt`。[APK 审计](../../tools/runtime-audit/check_native.py) 对此文件、`r8-version.properties`、`resources/new_api_database.ser` 分别校验摘要，并在普通 VM IDE 和三档 Runtime 模板中拒绝这些资源。旧混合包缺少完整 LICENSE 会失败。资源一致性检查无法证明转换后所有 DEX 的来源，仍需可信检出和构建记录。已在 IDE 的「参考 → 第三方声明与许可」接入 D8 入口，VM 版隐藏该条目。混合分发还缺独立许可审查、低内存成本和混合版实际阅读验证。

## 混合 IDE 独立编译依赖

除 R8 归档本身携带的库外，混合 IDE 还直接使用以下两项。普通 VM 构建、Runtime 模板和导出的应用均不带这两份 IDE 资源。

| 输入 | 随包文件 | 核对来源 |
| --- | --- | --- |
| org.ow2.asm:asm:9.11.1 | [nelua-notices/ASM.txt](../../compiler/java/src/main/resources/nelua-notices/ASM.txt) | 版本来自 gradle/libs.versions.toml。Maven [源码归档](https://repo.maven.apache.org/maven2/org/ow2/asm/asm/9.11.1/asm-9.11.1-sources.jar) 的 org/objectweb/asm/Opcodes.java 头部，保留版权、条件和免责声明 |
| org.eclipse.jdt:ecj:3.33.0 | [nelua-notices/ECJ.txt](../../compiler/java/src/main/resources/nelua-notices/ECJ.txt) | compiler/java/build.gradle.kts 固定的 ECJ JAR 中 about.html 正文、[对应源码归档](https://repo.maven.apache.org/maven2/org/eclipse/jdt/ecj/3.33.0/ecj-3.33.0-sources.jar)及 [SPDX EPL-2.0 文本](https://github.com/spdx/license-list-data/blob/main/text/EPL-2.0.txt) |

[第三方声明入口](../../apps/ide/src/main/java/com/nekolaska/ide/ThirdPartyNotice.kt)读取 APK 内原文。[单包审计](../../tools/runtime-audit/check_native.py)核对上述文件与仓库副本，并检查非混合产物隔离。更新版本时应重新比对对应归档。此处仅记录材料来源与检查范围，不能代替对实际候选的传递依赖和分发条件复核。

## 发行选择

公开候选还要逐项确认保留依赖及许可、完成 Linux 干净检出和内存验证。版本、JAR、映射和随包资源摘要集中在 [phone-r8.properties](../../gradle/phone-r8.properties)。CI 通过 `check_d8.py --url` 取得下载目录，Gradle 和审计脚本共用这份基线。更换版本时先复核来源、授权与实际输入。
