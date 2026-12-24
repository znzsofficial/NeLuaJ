# 工程、Builder 与 Runtime 分发

[开发总览](08-framework.md) · [现有手机打包流程](../../tests/runtime/pipeline/README.md) · [编译器与 IR](05-compiler.md)

本页负责工程识别、构建与分发（I）和可选手机编译后端（F）。

## 工程配置

[新模板](../../ide/content/src/main/assets/templates/nelua/files/nelua.json.tpl)只写一份工程配置。新版[工程列表](../../apps/ide/src/main/java/com/nekolaska/ide/ProjectWorkspace.kt)、工程检查、内置 [PhonePack](../../ide/packager/src/main/java/com/nekolaska/apk/PhonePack.kt) 和 [Android 宿主](../../runtime/host/src/android/java/com/nekolaska/ui/LuaProject.java)复用 [ProjectConfig](../../runtime/host/src/android/java/com/nekolaska/config/ProjectConfig.java)。独立 APK 无需携带 IDE 或编译器。

| 根目录输入 | IDE 行为 |
| --- | --- |
| 只有 `nelua.json` | 设置在原生表单中编辑应用名、包名和版本，工程菜单保留 JSON 源码入口。运行与打包经新快照入口，普通 Lua 模块也不会转交旧引擎 |
| 两份配置并存 | JSON 决定身份。详情只对比旧文件中能静态提取的应用名、包名和版本，列出差异，不合并、不改写。旧文件仍参与 Lua 模块检查 |
| 只有 `init.lua` | 旧版保留旧入口。原生 IDE 静态检查并预览迁移，确认后创建同级副本，保留原件 |
| JSON 损坏 | 详情显示诊断，仍可编辑源码。阻止运行和打包，禁止回退旧配置 |

### 工程容量与重复构建

[ApplicationModules](../../language/frontend/src/main/kotlin/com/nekolaska/language/ApplicationModules.kt) 的 128 个 Lua 模块与 [RunSnapshot](../../language/frontend/src/main/java/com/nekolaska/language/RunSnapshot.java) 的 128 份 Java 源文件分开计数；[ProjectClasses](../../core/host-contract/src/main/java/com/nekolaska/config/ProjectClasses.java) 的 256 个类描述符又是另一道检查。资源、JAR/AAR、总字节数及扫描预算分别核对。扩容先记录真实工程在哪一步被拒，再对齐输入、索引、编译、装载与导出，保留路径、解压、取消和内存保护。

[运行进程](../../runtime/runner/src/main/AndroidManifest.xml) `:nelua` 与[内置打包进程](../../ide/packager/src/main/AndroidManifest.xml) `:builder` 共用编译入口，内存缓存按进程隔离。先测[单文件重跑](21-runtime-optimization.md#b5-与-l6-单文件重跑)，再判断跨进程复用是否值得实施。

### 错误定位与重试

- APPLICATION 绑定和现代语法检查失败时，运行与打包共用首个可定位错误。定位使用原文 UTF-16 偏移，当前文件校验编辑快照，其他模块校验读取版本。没有可靠位置时只显示报告。运行期从消息解析出的路径仍限于快照内模块，精度为行。

- Sora 对文件名严格等于 `nelua.json` 的缓冲区使用共享配置校验。语法错误、重复键、字段类型和格式问题按 UTF-16 原文范围标出首错。缺少必填键时标出根对象。其他 JSON 只检查语法。实时分析不读磁盘。
- 从工程根配置发起运行或打包时，后台先检查当前文本。失败不触发切页保存。成功后仍须通过正常的保存冲突检查和运行信任确认。过期的回调不会继续启动。
- 图标、页面模块等引用在工程快照中检查。预检失败时定位目标固定为该工程的配置文件，附带文件版本和行号。编辑器或磁盘内容变化时拒绝过期跳转。修正后重新发起操作，重新取快照。不会改写字段、执行旧配置或自动重跑。

### 配置约定

- UTF-8，最多 64 KiB。允许起始 BOM，拒绝重复键、注释和尾逗号。语法错误提供行号，字段错误提供名称。可选 `schemaVersion` 当前只接受整数 1。未知字段不生效。
- 必填字符串 `appName` 和 `packageName`。名称去首尾空格后最长 100 个 UTF-16 单元。包名最多 126 个字符，至少两段，每段以英文字母开头，仅允许英文字母、数字和下划线，避开 IDE、Runner 和 Builder 包名。
- `versionName` 默认为字符串 `"1.0"`，最长 100 个 UTF-16 单元。`versionCode` 默认为整数 1，最大 2100000000。
- 可选 `icon` 为 `assets/` 内 PNG 相对路径。IDE 和 Builder 都检查快照中是否存在，Builder 另验格式及尺寸。可选 `pages` 和 `endpoints` 各最多 128 项，分别映射到工程模块和 HTTPS 地址。详见[可复制示例](../../tests/runtime/pipeline/README.md#手机上从新建到安装)。
- `trustedJava` 默认布尔值 false。工程声明不能代替内置运行时的用户确认。
- `runtime` 省略时为 `lite`，也可选 `androidx` 或 `material`。切换模板不改变授权。[RuntimeProfile](../../core/host-contract/src/main/java/com/nekolaska/layout/RuntimeProfile.java) 维护额外的类名候选、控件和包可用范围。运行时还需实际加载目标类，IDE 不会执行工程代码。

迁移仅在能确认旧配置无模块用途时将副本中的配置改为 `init.lua.txt`。否则保留原路径。原工程、旧权限和 Java 信任设置不会被自动改写。配置表单通过 UTF-16 范围编辑，未知字段保留。

### 文件与工程身份

IDE 试运行的键值存储按[工程私有身份](../../apps/ide/src/main/java/com/nekolaska/ide/ProjectIdentity.kt)与应用包名共同隔离。首次沿用原路径生成的标识，IDE 改名、归档和找回时保留该标识。复用腾出的旧目录名进入新空间，复制工程、迁移副本或换包名也分别隔离。标识通过运行请求传递，不写入工程或导出 APK。外部移动不迁移 IDE 私有状态。旧版按包名创建的试运行数据保留在原处，因无法确定归属，不自动合并。旧调用方未传标识时使用本次运行的独立空间。独立安装应用仍使用自己的私有存储。

- 小工程保留根入口和一份配置。页面、组件、模块、布局、资源、依赖和测试目录按需创建。迁移不强制搬动已有源码。
- 统一工程相对路径、读取、版本、列举和写入能力。先接本地文件、文档授权目录、只读资源和未保存缓冲。压缩包浏览按实际需要增加。
- 复用[现有文件变更与冲突恢复](../legacy/FILE_MUTATIONS.md)。编辑器缓存按工程、文件与内容版本隔离。构建使用一次快照，排除 IDE 历史、私钥、缓存和临时文件。切换工程或撤销授权时旧结果失效。

## 构建与分发

### 新版单包

主仓使用 JDK 21 和 SDK 37.2。按[工具链说明](19-d8-toolchain.md)准备 R8_DIR，无需同级仓库、预先生成工程 JAR 或下载 Runtime。

```sh
./gradlew -PneluaNativeIde=true "-PneluaPhoneD8=$R8_DIR/r8lib.jar" :pack-ui:testDebugUnitTest :native-ide:testDebugUnitTest :native-ide:assembleCandidate
python -B tools/runtime-audit/check_native.py --candidate "$R8_DIR" --template-outputs apps/runtime-template/build/outputs/apk \
  --ide apps/ide/build/outputs/apk/release/native-ide-release-unsigned.apk \
  --template apps/runtime-template/build/outputs/apk/release/runtime-template-release-unsigned.apk
```

- `:native-ide` 启动未导出的 `:builder` 进程。打包界面和签名流程由 `:pack-ui` 持有，与试运行共用 `:project-config`、编译器和快照协议。纯 VM 是工程的 Lua 编译策略，含 Java 或外部库的工程仍需 D8。
- `:runtime-template` 在同一构建图生成空 Release APK。打包时注入用户工程，IDE、Sora、打包工具和安装权限均不得进入导出应用。验证时加 `--application <导出的.apk>` 对照 DEX。
- 试运行与签名进程共享 UID。只运行可信工程。旧 Builder 的实验密钥不会迁移。发布密钥由用户保管，签名时选择外部 PKCS12，避免在工程中存放密钥。正式发行前需验证同 UID 下的密钥与授权边界。
- 同一模块的 release、androidx 和 material 三个构建类型分别生成 Lite、AppCompat + RecyclerView 和含 Material Components 的空模板。扩展模板可含 AGP 的 baseline.prof 和 baseline.profm，注入工程前移除整个模板 assets 目录。禁止残留模板专属 Provider、签名权限和额外权限。图标通过清单资源 ID 和资源表定位，导出后复核绑定和其他资源的内容摘要。本地 JAR/AAR、固定版本 Maven 显式导入及 Android 资源链接已有受限支持，见[依赖约束](../manual/phone-project.md#本地-jar-与-aar)和[原生资源](../manual/phone-project.md#android-原生资源)。不运行工程的 Gradle 插件。
- 对照扩展应用时增加 `--profile androidx` 或 `--profile material`，将命令中的模板参数换成 `apps/runtime-template/build/outputs/apk/<档位>/runtime-template-<档位>-unsigned.apk`，同时传入 `--application`。仅安装 IDE 的用户无需单独下载模板。
- Agent、MCP 仍由旧版承接。将来只接到 IDE 的显式授权入口，隔离工程读写、外部调用和签名权限，独立应用继续禁止这些依赖。

### 单包复现

[主仓 CI](../../.github/workflows/android.yml) 各自检出检查无 D8 回归构建和完整候选。新版只上传测试报告。候选使用[固定的上游 R8 归档与映射](19-d8-toolchain.md)，通过 [check_native.py](../../tools/runtime-audit/check_native.py) 核验编译器及三档 Runtime 资产，不能据此推断分发许可。

本机验证未提交工作区时，将 Git 已跟踪且仍存在的文件和未忽略的新文件复制到空目录，排除仓库元数据、local.properties、签名材料和构建缓存。指定 ANDROID_HOME 后使用 Gradle wrapper。记录源码摘要、JDK、依赖缓存和 SDK 条件。副本验证通过不代表远端已经包含这些新文件，发布前仍须从提交独立检出验证。

### 新版完成后的 JitPack 库发布

**后置目标，尚未发布。** 新版 IDE 完成后，让第三方项目能按需引入 Lua 运行时和 NeLua 编译器。当前 [settings.gradle.kts](../../settings.gradle.kts) 的 `jitpack.io` 是下载依赖的仓库配置。以下是建议的消费入口，名称、兼容范围和发布版本均未冻结。先保持同一源码仓库、同一提交构建，避免 IDE 和库各自维护一套内核。

| 拟提供的库 | 对应实现 | 发布前核对 |
| --- | --- | --- |
| `nelua-runtime-jvm` | [runtime-core](../../runtime/core/build.gradle.kts) 与共享 `host-contract` | 纯 JVM 加载和执行 Lua；需要模块、页面或任务调度时另核对 [runtime-host](../../runtime/host/build.gradle.kts) 及 `runtime-async`，不默认承诺 IDE 宿主能力 |
| `nelua-runtime-android` | [runtime-android](../../runtime/android/build.gradle.kts) 的改写后内核、Android 协程提供者与可移植宿主 | 保留 Android SPI 与兼容改写；不带 IDE、打包器、桌面 SPI 或工程私有资料。Android 界面适配源码另在应用侧，不能据此保证引入即有 `activity`、`screen` 等接口 |
| `nelua-language` | [language](../../language/frontend/build.gradle.kts) 与 [application-frontend](../../compiler/application/build.gradle.kts) | 分清公开分析 API 和内部绑定 IR，避免把编辑器 UI 或不稳定的内部表示变成长期接口 |
| `nelua-compiler-vm` | [phone-compiler](../../compiler/phone/build.gradle.kts) 的直接 VM 发射路径 | 核对 [PhoneDirect](../../compiler/phone/src/main/kotlin/com/nekolaska/compiler/PhoneDirect.kt) 的输入与诊断；提供可用的源码到字节码入口并验证目标运行时加载 |
| `nelua-compiler-jvm` | [class-compiler](../../compiler/jvm/build.gradle.kts) 主源码集与 [PhoneClassCompiler](../../compiler/jvm/src/main/java/com/nekolaska/compiler/PhoneClassCompiler.java) | 输出 JVM Class，核对前端、契约、ASM 和运行时符号；排除 `dex` 源码集、`builderJar`、本地 D8 和 ECJ 输入 |

**发布前的最小闭环**

1. **隔离构建。** 先以 `-PneluaNativeIde=false` 验证库任务。该开关关闭默认 IDE 入口，仍包含 `phone-build`、`resource-linker` 等工程，根脚本还声明 Android 插件。若干净环境仍依赖 SDK 或本地路径，单独提供库构建入口。保留现有 JDK 17、21 工具链，先验证 Android 消费端，再决定最低字节码目标。
2. **消除重复类。** `androidHost` 的 `nelua-host.jar` 已内嵌部分契约；`embeddedHost` 不内嵌契约。两种编译器目前通过 `compileOnly` 路径看到改写后的宿主，Class 编译器又单独依赖契约。优先评估一个不重复包含契约的 Android 发布件，配套一份独立契约依赖，复核调试器和构建工具是否被带入。现有 IDE 与独立模板的内部打包保持原状。JVM 和 Android 各自只装一个内核与一个匹配的 SPI 提供者。
3. **本地消费。** 为选定模块建立标准 Maven 发布元数据。检查 POM、模块元数据和最终 JAR 内容；不要仅上传自定义 JAR。先用独立 JVM、Android 示例从本地 Maven 仓库解析，分别验证只嵌运行时、编译并加载 VM 字节码、生成并运行 Class。检查字节码版本、传递依赖、重复类、SPI、必要的混淆规则、许可与 NOTICE。保留 Lua、luajvm 和相关平台声明，排除 `ref/`、测试夹具和未核准的再分发材料。
4. **远端复现。** 通过本地消费测试后再配置根 `jitpack.yml` 的 `install`，只发布需要的模块到构建环境的本地 Maven 仓库。按实际 GitHub 远端 `znzsofficial/NeLuaJ` 核对多模块坐标。示意格式 `com.github.znzsofficial.NeLuaJ:<模块名>:<版本>`，不使用本机目录名 `NeLuaJ+`。先用获授权的固定提交验证远端构建与两个空白消费者，再决定版本标签。不要使用聚合依赖同时引入两种运行时。Maven Central 另行评估，无当前发行承诺。

参考：[JitPack 构建和多模块规则](https://docs.jitpack.io/building/) · [Gradle Maven Publish](https://docs.gradle.org/current/userguide/publishing_maven.html) · [自定义发布产物](https://docs.gradle.org/current/userguide/publishing_customization.html)。

### 单包签名与升级核验

在有授权的本机交互终端运行 [签名脚本](../../tools/runtime-audit/sign-native-pair.ps1)。`-D8Directory` 指向固定归档及映射所在目录。只有历史双包使用 `-Builder`。输入为同轮构建的未签名完整 IDE 和三档模板。证书指纹取自独立确认的发布身份，口令仅在本机提示时输入。首次签名不传 `-OldIde`，覆盖升级传入可信的上次签名包。

```powershell
$templates = 'apps/runtime-template/build/outputs/apk'
$params = @{
    BuildTools = "$env:ANDROID_HOME/build-tools/37.0.0"
    D8Directory = $env:R8_DIR
    Ide = 'apps/ide/build/outputs/apk/release/native-ide-release-unsigned.apk'
    Template = "$templates/release/runtime-template-release-unsigned.apk"
    TemplateOutputs = $templates
    KeyStore = $keyStorePath
    CertificateSha256 = $approvedFingerprint
    OutputDirectory = $newOutputDirectory
}
./tools/runtime-audit/sign-native-pair.ps1 @params
```

脚本先核对未签名身份、运行时和依赖边界，再核对签名、版本递增和 APK 摘要。独立复查已签名包可使用 [check_release_pair.py](../../tools/runtime-audit/check_release_pair.py) 的 `--unified --ide`，同时指定 `--build-tools` 和 `--cert-sha256`，升级时另加 `--old-ide`。该检查不替代安装及数据恢复实测。

### 双包交接协议

以下为第十六批及以前的对照记录，专用于旧产物复验。当前单包走上述内部入口。

新版工具分别使用 `github.znzsofficial.neluaj.next` 和 `com.nekolaska.builder.next`。打包需要 `com.nekolaska.builder.next.PACK_NELUA` 签名权限。独立 Builder 使用私有缓存，不申请共享存储权限。原生 IDE 额外要求 Builder 声明 `com.nekolaska.nelua.NATIVE_INPUT`。模板与桌面样例使用不同的构建目录，Builder 拒绝混入工程 assets 的模板。详见[原生双包](../../tests/runtime/pipeline/README.md#原生双包历史)。

首个成功回包释放快照，保留当前编辑器的输出接收能力。打包、重签和导出分别回传 `nelua.stage` 的 `build`、`resign`、`export` 以及 `nelua.userSigned`、摘要和证书指纹。后续回包不再访问源码，旧任务不能修改新任务的输出。Builder 重建只按缓存文件名、摘要、应用身份和签名恢复产物，不保存密码或继续未决授权。

内置运行和手机打包通过 [RunSnapshot](../../language/frontend/src/main/java/com/nekolaska/language/RunSnapshot.java) 传递源码和资源。原生 IDE 使用 `nelua-2`，传入未展开的 APPLICATION 原文，包括当前编辑缓冲。旧 IDE 使用 `nelua-1`，传兼容展开文本。新接收端按提供者、路径和协议配对，拒绝混用或传入 VM 字节码。跨包交接先核签名，再核目标 Activity 的 `com.nekolaska.nelua.CONTRACT`，通过后才授予快照读取权限。接收端在打开文件前核对 Intent。内置运行同 UID，省略跨包检查。协议标记只做兼容判断，授权仍由签名权限和 URI 限制承担。

宿主 JAR 自带 [META-INF/nelua.runtime](../../runtime/core/src/main/resources/META-INF/nelua.runtime)，不占工程 assets。Runner 校验自身，Builder 在编译前校验自身和模板，签名后复查成品。缺失或不相等即拒绝。宿主标记仍为 `nelua-1`，表示现有 VM 产物格式。源码输入协议单独演进。旧版 IDE 二进制若要求清单严格匹配 `nelua-1`，需使用配套旧 Builder。

运行进程和 Builder 共用 [PhoneBundle.compileDirect](../../compiler/phone/src/main/java/com/nekolaska/language/PhoneBundle.java)，先核对全部模块名称与预算，再由 [PhoneDirect](../../compiler/phone/src/main/kotlin/com/nekolaska/compiler/PhoneDirect.kt) 绑定原文并生成字节码。失败不重试兼容编译。运行进程从内存读取 modules.list 和 .luac，Builder 将相同布局写入 APK。模板和独立应用不包含 NeLua 编译器。源码协议改动时同步重建 IDE、手机编译器 JAR 和 Builder。

可选 `permissions` 为不重复的完整权限名数组，范围由 ProjectConfig.OPTIONAL_PERMISSIONS 定义。原生工程设置在当前缓冲中编辑该字段。手机 Builder 在模板的 INTERNET 之外仅添加工程所选权限，并回读签名包校验权限集合。声明权限不会自动请求授权，页面调用见[页面请求](../manual/language.md#页面请求)。

| 阶段 | 下一步 | 完成条件 |
| --- | --- | --- |
| 输入与依赖 | 固定配置、模块、资源及依赖清单。先梳理本地 JAR、AAR 和零散 DEX 的来源、许可、摘要与冲突 | 非法路径、重复模块、缺失依赖在生成 APK 前定位 |
| 编译与缓存 | 按源码、配置、编译器版本、目标和依赖摘要失效。先测完整构建，再评估增量收益 | 同一输入产出相同模块选择，取消不会污染下一次构建 |
| 图标与资源 | 保留单 PNG，评估可选前景、背景、单色层和遮罩预览。IDE 品牌图标独立维护 | 模板默认图标、用户 PNG、自适应图标分别核对。用户应用不继承 IDE 品牌 |
| Runtime 模板 | 定义模板版本、最低协议、字节码兼容范围及摘要，默认随 Builder 内置。独立更新需另验可信来源 | 版本不兼容时停止并说明原因，导出 APK 不含 IDE、旧 VM 或编译器 |
| 导出 | 分开调试与用户发行签名，复用工作目录、对齐、签名和验证流程 | 失败不覆盖上次成功文件，验证应用身份、安装、升级及密钥恢复 |

完整 Maven 解析、远程模板更新和构建体积分析排在基础链路稳定之后。两仓继续各自维护 wrapper 和版本目录。

## 手机混合编译

[运行与打包决策](16-execution.md)规定首版共用编译计划和用户代码产物。带 D8 的 IDE 已为默认协程页接入[自动选择及显式覆盖](../manual/phone-project.md#指定-jvm-模块实验)。两次操作各自编译，仍需跨构建摘要对照。

单包构建使用主仓编译模块。仅在显式启用混合编译时加入 Class 后端、ASM 与本地 D8。历史独立 Builder 归档流程见[双包实验](../../tests/runtime/pipeline/README.md#原生双包历史)。

1. 比较手机快照与桌面绑定输入，保留原文件名、源码位置和编译选择理由。外部工程不能直接注入生成类或 DEX。
2. 独立测量 D8 依赖体积、峰值内存、构建耗时、取消响应和临时文件回收。用同一工程和设备记录 VM 对照。
3. 可选入口限实验构建。检查模块索引和 DEX 定义逐项对应，每个模块只发布一种实现。链接或运行失败直接报告，避免重复执行。

类重写可能复用字节码生成工具，但其回调语义由[Java 桥](10-host-interop.md#接口与类重写)定义。两者独立验证。
