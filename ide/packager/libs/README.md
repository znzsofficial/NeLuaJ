# 内置打包器的依赖

2026-12-18。新版 [pack-ui](../build.gradle.kts) 只读取本地 ARSCLib。旧 apksig.jar 留在原工作区，已忽略，不参与构建和交付。独立 Builder 保持原状。

| 当前输入 | 本机 SHA-256 |
| --- | --- |
| ARSCLib-1.4.0.jar | `828d7f64ce61c9e67d2f627c3e47c5ec36a9539862f906c0c3af9cd835e04f82` |
| com.android.tools.build:apksig:9.5.3 | `7ae2e5980c77d853e3513074ee7c822bbdcdcde1668889d17faa7fe8bc8aa821` |
| org.bouncycastle:bcpkix-jdk18on:1.80.2 | `d43bacacb557e7e9dd6e03f03ca56213214a646cee584e2c657b0e0b0db4a3f5` |
| org.bouncycastle:bcprov-jdk18on:1.80.2 | `b33227f07dce264daf1aac2e798ef109a4901f31abedac53635746dd93679d3b` |
| org.bouncycastle:bcutil-jdk18on:1.80.2 | `bc78d32d7ffb141ee27e4fb77df04259d842c899e7e8eaf912f990d7253bd3b4` |

[Google Maven apksig](https://dl.google.com/dl/android/maven2/com/android/tools/build/apksig/9.5.3/apksig-9.5.3.pom) 负责签名和验签。[Bouncy Castle](https://repo.maven.apache.org/maven2/org/bouncycastle/bcpkix-jdk18on/1.80.2/) 构造证书，平台 JCA 生成密钥。新实验身份使用 PKCS12，沿用原私有文件名与事务日志。旧实验 JKS 仅读取，缺失或损坏不会静默更换身份。实验和用户签名保留 XCERT / NELUA 标识。

旧 JKS 读取使用[修改后的 OpenJDK 文件](../src/main/java/com/nekolaska/apk/LegacyKeyProtector.java)，来自 [jdk8u442-b06](https://github.com/openjdk/jdk8u/blob/jdk8u442-b06/jdk/src/share/classes/sun/security/provider/KeyProtector.java)，保留 GPLv2 与 Classpath 例外。分发时一并提供该文件的对应修改源码和构建说明，核对[许可](../src/main/resources/META-INF/NeLua-OpenJDK-KeyProtector-LICENSE.txt)、[声明](../src/main/assets/PackUi-NOTICE.txt)和 [Apache-2.0](../src/main/assets/PackUi-Apache-2.0.txt)。审计拒绝旧签名扩展和 Spongy Castle，独立应用不能携带打包器签名库。

## ARSCLib

- ARSCLib 与 Builder 提交 `ee48c03` 的同名文件 Git 对象一致。2026-12-17 取 [REAndroid V1.4.0 发布件](https://github.com/REAndroid/ARSCLib/releases/download/V1.4.0/ARSCLib-1.4.0.jar)，SHA-256 为 `0cc95b160ba4c731a5cadb455f32b79f4e64b4160bc5ec3e5183ea3676b385ce`。两包各有 1536 个唯一条目。逐名比较解压后 SHA-256，只有 `arsclib.properties` 不同，官方 `lib.version=1.4.0`，本地 `1.3.9`。保留该差异，未改包。[对应源码](https://github.com/REAndroid/ARSCLib/tree/V1.4.0)使用 [Apache-2.0](https://github.com/REAndroid/ARSCLib/blob/V1.4.0/LICENSE)。

2026-12-18：`tools/runtime-audit/test_native.py` 在 CI 两个新版作业构建前核对ARSCLib JAR 的精确文件名和 SHA-256。`check_native.py --unified` 在检查产物时复核输入，并将 APK 中的 14 份框架资源容器与固定的 ARSCLib JAR 逐个按字节比较。已有检查另核对容器只有清单和资源表、随包许可正文与仓库一致。变更依赖时先复核上游和差异，再同步这张表、校验基线和随包声明。文件匹配只说明与本地基线相同。

## V1.4.0 逐项来源核对

本次直接下载 [GitHub 发布 JAR](https://github.com/REAndroid/ARSCLib/releases/download/V1.4.0/ARSCLib-1.4.0.jar) 和 [同标签源码归档](https://codeload.github.com/REAndroid/ARSCLib/zip/refs/tags/V1.4.0)。源码归档的 Git 提交为 `8807c5f63a00028d57adbf6de86137afcee3d595`。重做上面的全条目比较后，仍只有版本属性不同。以下记录使用该提交的固定链接。

### 随包声明

- ARSCLib 的 [LICENSE](https://github.com/REAndroid/ARSCLib/blob/8807c5f63a00028d57adbf6de86137afcee3d595/LICENSE) 为 Apache License 2.0。与[随包正文](../src/main/assets/PackUi-Apache-2.0.txt)逐行核对，差异为标题缩进和附录版权示例。上游填写的版权行已加入 [PackUi-NOTICE.txt](../src/main/assets/PackUi-NOTICE.txt)。
- JAR 中 `com.reandroid` 以外的六个类包括 Android 的 [AttributeSet](https://github.com/REAndroid/ARSCLib/blob/8807c5f63a00028d57adbf6de86137afcee3d595/src/main/java/android/util/AttributeSet.java) 和 [XmlResourceParser](https://github.com/REAndroid/ARSCLib/blob/8807c5f63a00028d57adbf6de86137afcee3d595/src/main/java/android/content/res/XmlResourceParser.java)。两份源码的文件头均署名 The Android Open Source Project，年份 2006，Apache License 2.0。
- 余下四个类均在 [org.xmlpull.v1 源码目录](https://github.com/REAndroid/ARSCLib/tree/8807c5f63a00028d57adbf6de86137afcee3d595/src/main/java/org/xmlpull/v1)。XmlPullParser、XmlPullParserException、XmlPullParserFactory 三份文件头指向 XMLPull 许可，XmlSerializer 没有单独文件头。[XMLPull 官方声明](https://www.xmlpull.org/v1/download/unpacked/LICENSE.txt)标注 API 为 public domain、无担保，初始作者为 Stefan Haustein 和 Aleksander Slominski，测试另有许可。本次取得的原始许可文件 SHA-256 为 `4eeafa29d1d9a0cdbdad0f5178cd553527329b57b5808ffe912cb9c698343612`。本地 JAR 未含 XMLPull 测试。以上记录针对该 API 与 ARSCLib 中实际输入，未认定四份文件来自某个特定 Maven 版本。

### 框架资源容器

逐个比较本地 JAR 与官方 JAR 中的 `frameworks/android/` 条目，以及固定提交中 `src/main/resources/frameworks/android/` 的同名文件。下表按完整容器字节计算 SHA-256，三处逐字节一致，共 2,552,706 字节。每份只含 `AndroidManifest.xml` 和 `resources.arsc`，其中资源表可见 ARSCLib 仓库地址与 `NAME:android` 标记。

| 固定提交中的容器 | 字节 | SHA-256 |
| --- | ---: | --- |
| [android-23.apk](https://github.com/REAndroid/ARSCLib/blob/8807c5f63a00028d57adbf6de86137afcee3d595/src/main/resources/frameworks/android/android-23.apk) | 132735 | `58143531250dcf3960d57dd5f31e51b80b7b196eae65c46dd6dbb7beb3da7378` |
| [android-24.apk](https://github.com/REAndroid/ARSCLib/blob/8807c5f63a00028d57adbf6de86137afcee3d595/src/main/resources/frameworks/android/android-24.apk) | 141273 | `093291e07337ba4acab0ce95c1db75ada180f5f09fa431f3901df8932b907260` |
| [android-25.apk](https://github.com/REAndroid/ARSCLib/blob/8807c5f63a00028d57adbf6de86137afcee3d595/src/main/resources/frameworks/android/android-25.apk) | 143184 | `391026b097b730039b230dd9e456c88c9bd1154dd1ad2e591aa6a7478a44a7f9` |
| [android-26.apk](https://github.com/REAndroid/ARSCLib/blob/8807c5f63a00028d57adbf6de86137afcee3d595/src/main/resources/frameworks/android/android-26.apk) | 150430 | `41474a4f8752a7f49f95557094ad82d3c65a375256b6aa9a25cc423158efa2b8` |
| [android-27.apk](https://github.com/REAndroid/ARSCLib/blob/8807c5f63a00028d57adbf6de86137afcee3d595/src/main/resources/frameworks/android/android-27.apk) | 153078 | `d7049128d08b6bb1e1acd8432ad1a39d3bac2e9c0705a05cf547f94a82ff0497` |
| [android-28.apk](https://github.com/REAndroid/ARSCLib/blob/8807c5f63a00028d57adbf6de86137afcee3d595/src/main/resources/frameworks/android/android-28.apk) | 159728 | `f472901eb3b8a6207e5306ea117b378663234efe1140ddd8a16cad4c9dfc42b0` |
| [android-29.apk](https://github.com/REAndroid/ARSCLib/blob/8807c5f63a00028d57adbf6de86137afcee3d595/src/main/resources/frameworks/android/android-29.apk) | 174763 | `ba9fe1c7a2a8ff9a7399ff9ffd623f555100f1cc2ba54389a4062ff5953be4f1` |
| [android-30.apk](https://github.com/REAndroid/ARSCLib/blob/8807c5f63a00028d57adbf6de86137afcee3d595/src/main/resources/frameworks/android/android-30.apk) | 179149 | `2e4a78e00305f37e343aedab9c9f7b6f51a7ab3e1df509730d165e48986240bd` |
| [android-31.apk](https://github.com/REAndroid/ARSCLib/blob/8807c5f63a00028d57adbf6de86137afcee3d595/src/main/resources/frameworks/android/android-31.apk) | 188812 | `53795de89e0128675bd362b0f5fc88826e37dd8cf827a060c15becfba0360bd5` |
| [android-32.apk](https://github.com/REAndroid/ARSCLib/blob/8807c5f63a00028d57adbf6de86137afcee3d595/src/main/resources/frameworks/android/android-32.apk) | 192052 | `8026e504d0f67817ca876d5e2e6e7a356d79fe1c54d8dede7c6dc887cf249c20` |
| [android-33.apk](https://github.com/REAndroid/ARSCLib/blob/8807c5f63a00028d57adbf6de86137afcee3d595/src/main/resources/frameworks/android/android-33.apk) | 236952 | `cc629a90d55f2fba8681deada0b87c7322cb269251d7bc7385e9e01441294a5a` |
| [android-34.apk](https://github.com/REAndroid/ARSCLib/blob/8807c5f63a00028d57adbf6de86137afcee3d595/src/main/resources/frameworks/android/android-34.apk) | 237832 | `0611da495a4e7853ae0ba71907c59b8e1025c9dc4d64670333a6c249c2341889` |
| [android-35.apk](https://github.com/REAndroid/ARSCLib/blob/8807c5f63a00028d57adbf6de86137afcee3d595/src/main/resources/frameworks/android/android-35.apk) | 222555 | `1daf2fe6ba4149e03b7ab4107a64ee85021dd28d3a81f139c76e78eed36323a3` |
| [android-36.apk](https://github.com/REAndroid/ARSCLib/blob/8807c5f63a00028d57adbf6de86137afcee3d595/src/main/resources/frameworks/android/android-36.apk) | 240163 | `a10351f5cbb9f0e45cad95fbeda37178b8d1ff8a3cec223a3d188301d0d743ee` |

上游的 [InternalFrameworks](https://github.com/REAndroid/ARSCLib/blob/8807c5f63a00028d57adbf6de86137afcee3d595/src/main/java/com/reandroid/apk/framework/InternalFrameworks.java) 负责读取容器，另有 [FrameworkOptimizer](https://github.com/REAndroid/ARSCLib/blob/8807c5f63a00028d57adbf6de86137afcee3d595/src/main/java/com/reandroid/apk/FrameworkOptimizer.java)。本次核对能追溯到 REAndroid 固定提交。尚未核实每个容器生成前的平台构建号、原始输入及转换命令，也未取得按容器单列的许可说明。发行复核保留这一项，不据哈希一致推断平台素材的独立授权。
