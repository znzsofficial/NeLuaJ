# Legacy 77 从源码构建与验证

> 新版 NeLua IDE 使用内置打包器，见[新版单包复现](../language-runtime/09-project-build.md#单包复现)。下文只适用于旧版。

在手机中把用户 Lua 工程打成 APK，需独立的 [NeLuaJ-Builder](https://github.com/znzsofficial/NeLuaJ-Builder)，交接协议见 [BuilderHandoff.md](./BuilderHandoff.md)。

本体 Debug 和 Release 已默认使用 Sora，无需试验开关。需要与本体并存的测试包时，按[独立工作台命令](../../tools/runtime-audit/README.md#sora-工作台试验)构建。两包可能读写同一外部工程目录，测试请用副本。

独立 [Lua 卡片示例](../../samples/lua-cards/README.md) 仅在显式传入宿主 JAR 时加入构建，不改变 IDE 和 Standard 的运行时。

## 环境与配置来源

- Android、language 与 runtime-async 使用 **JDK 17**，compiler、runtime-core 和 runtime-host 另需 **JDK 21**。仓库通过 Gradle wrapper 固定 Gradle，不要求另装全局 Gradle。
- 使用 Android Studio 时，选择兼容仓库锁定 AGP/Kotlin 版本的 IDE；不要沿用旧 README 的 Ladybug 最低版本承诺。插件版本在 `gradle/libs.versions.toml`，wrapper 在 `gradle/wrapper/gradle-wrapper.properties`。
- 当前 `legacy/app/build.gradle.kts`：编译平台 `compileSdk = 37.2`（Kotlin DSL 写作 `release(37) { minorApiLevel = 2 }`）、`targetSdk = 33`、`minSdk = 26`。两仓都需要安装 `sdkmanager "platforms;android-37.2"`；37.0 不满足 Coil 3.7.0 的 AAR 要求。
- 使用 SDK Manager 安装项目要求的平台/工具；SDK 位置通过本机 Android 环境配置或 `local.properties` 的 `sdk.dir` 提供。不要提交本机 SDK 路径或凭据。
- 桌面 Lua 测试另需 **PowerShell 7 (`pwsh`)** 和 PATH 上可用的 `java` / `javac`。相关 JAR 随仓库提供，来源边界见 [二进制清单](../../legacy/app/libs/README.md)。

首次 Gradle 构建通常需要获取依赖。`--offline` 仅适用于 SDK 与所需依赖已缓存的环境，不能作为新环境默认命令。

## 最小构建

从仓库根目录执行：

```sh
git clone https://github.com/znzsofficial/NeLuaJ.git
cd NeLuaJ
```

Windows PowerShell：

```powershell
.\gradlew.bat :app:assembleDebug
```

Linux/macOS：

```sh
chmod +x gradlew
./gradlew :app:assembleDebug
```

输出在 `legacy/app/build/outputs/apk/debug/`。APK 名称带版本与构建时间，不要在安装脚本中写死某个时间戳。

## 生成本体和 Standard 的未签名发行包

使用仓库中的[构建覆盖脚本](../../tools/unsigned.gradle)，仅对这次调用关闭两种构建类型的调试标志和默认签名。常规 Release 仍配置了 Debug 证书，常规 Standard 继承 Debug。不要将普通构建或 CI 产物当作签名发行包。

```powershell
.\gradlew.bat -I tools/unsigned.gradle :app:assembleRelease :app:assembleStandard --no-configuration-cache
```

取 `legacy/app/build/outputs/apk/release/` 与 `legacy/app/build/outputs/apk/standard/` 下的 APK。用本机发布证书签名后，核对包名、版本码、是否可调试、上版证书指纹、对齐和[两种底包的依赖边界](../../tools/runtime-audit/README.md#正式-ide-启用-sora-后)。Builder 在独立仓库构建。签名材料和 APK 不纳入源码提交。

## Standard 试验底包

普通构建保持现有入口。若要验证 IDE 专用库的归属，按[依赖隔离配方](../../tools/runtime-audit/README.md#ide-依赖隔离)显式传入 `-PideIsolationProbe=true` 并构建 `:app:assembleIdeProbe`。独立的 `.ideprobe` 只用于对照，Standard 仍是可选底包。

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleStandard
python -B tools/runtime-audit/check_standard.py
```

`standard` 在同一 `:app` 内复用 Debug 构建设置和签名，输出 `legacy/app/build/outputs/apk/standard/NeLuaJ-Standard-*.APK`。独立安装后打开可选中并复制包名 `github.znzsofficial.neluaj.standard`。在新版 Builder 打包选项点「底包」，选择「Standard（试验）」，核对复核页的包名、版本及最低 SDK。旧版仍可手填上述包名。此设置跨工程保存。选择本体或清空自定义输入并确认即可恢复默认。旧工程未声明 `min_sdk` 时沿用 21，低于当前两个底包的 26，新版预检会提示换底包或调整工程配置，不自动改写。仅供试验，不能替代正式分发包。复测和门禁参数见[盘点工具](../../tools/runtime-audit/README.md)。

- 公共清单、主题、布局、宿主源码和运行时 JAR 接管链仍在 `main`。IDE Debug/Release 共用 `src/ide/` 的权限请求、Builder 可见性、保活服务和通知资源；`src/main/assets` 仍供现有桌面测试和 IDE 两种构建使用。
- Standard 使用 `src/standard/` 的两个启动脚本、标签与清单覆盖，剔除依赖合入的 INTERNET 请求；成品权限由 Builder 按工程配置写入。保留 `github.znzsofficial.neluaj.R`，不按安装包名改 Java 命名空间。仅对 Standard 的 Java/Kotlin 编译排除五个 IDE 包，不按类名裁剪反射 API。
- IDE 的 JVM 套件引用 AI、MCP 等实现，继续在 Debug 上运行。Standard 不重复注册该套件，CI 同时构建两种 APK 并在成品上核对隔离边界。更改构建类型名、源码目录或升级插件时复查编译任务过滤和 APK 门禁。

## 提交前的验证

两仓的 Gradle JVM 测试在 `NELUAJ_TEST_TEMP` 下为当次运行分配独立目录，未指定时使用模块构建目录下的 `test-scratch`。任务结束后由 `cleanTestScratch` 清除本次子目录，包括测试断言失败的情况。强制结束进程时可能来不及清理。

本机使用 PowerShell 7 时，可用 [临时目录脚本](../../tools/with-test-temp.ps1) 启动前台测试命令，例如 `pwsh -File tools/with-test-temp.ps1 .\gradlew.bat :app:testDebugUnitTest`。若存在 `D:/NeLuaJ-Test` 则默认使用其 `scratch`，其他机器回退到项目 `build/test-scratch`，也可显式设置 `NELUAJ_TEST_TEMP`。脚本仅在子进程运行期间设置 `TEMP`、`TMP` 和 `TMPDIR`。Windows 上若 Gradle 刚退出时仍占用 JNA 文件，清理本次临时目录最多重试 10 次，每次间隔 500 毫秒，耗尽后报告原命令退出码与清理错误。模拟器验收须把启动、操作和关闭模拟器放在同一个前台脚本内，等待模拟器退出后再清除临时磁盘。不要包裹启动后立刻返回的后台命令。

下面 PowerShell 命令在 Windows / Linux / macOS 的 PowerShell 7 中运行：

```powershell
pwsh -File tests/check_documentation_inventory.ps1
pwsh -File tests/check_build_maintenance.ps1
pwsh -File tests/run_tests.ps1
```

运行平台层单测和 Debug 构建：

```powershell
.\gradlew.bat :app:verifyRuntimeTakeover :app:testDebugUnitTest :app:assembleDebug
```

Linux/macOS 使用同样任务名，将 `.\gradlew.bat` 换为 `./gradlew`。

`verifyRuntimeTakeover` 核对源码接管名单和过滤后 JAR 内容，已接入正常构建；不证明 ABI 或行为完全兼容。Lua/JVM 单测和构建通过，不证明真实设备上的布局、权限、网络、ART/dex 或生命周期正确。详细机制见 [测试说明](../../tests/README.md)，首页设备场景见 [HOME_VALIDATION.md](./HOME_VALIDATION.md)。

## Release、签名与版本号

```powershell
.\gradlew.bat :app:assembleRelease
```

Gradle 的输出在 `legacy/app/build/outputs/apk/release/`，沿用 **debug 签名配置**。本机分发签名另出到 `legacy/app/build/outputs/apk/release-signed/`：用上一版分发密钥签名后，核对证书 SHA-256、包名、版本码和版本名。同一版本码可以重打，交接时记录完整文件名和 APK 的 SHA-256；[本地 APK 记录](./AGENT_REFACTORING_MASTER.md#本地-apk)区分分发包和本地验收包。时间戳版本名也不构成可复现构建保证。

`legacy/app/build.gradle.kts` 的 `localeFilters` 保留默认资源、中英文及其指定地区变体和日文 `ja`，过滤依赖库附带的其他语言。系统语言为日语时，本体从 `legacy/app/src/main/res/values-ja/strings.xml` 和 `legacy/app/src/main/assets/res/string/ja.lua` 读取日文界面文案；帮助目录也显示日文，有英文版的文章默认打开英文版。Release 保持关闭 R8 裁剪与混淆，用户脚本可继续按原类名、方法名和资源名调用已有接口。

比较 APK 体积时使用相同构建类型，分别核对 `resources.arsc`、`classes*.dex` 和 `assets`。同一个 `versionCode` 可能对应多次本地构建，验收时记录 APK 文件名或完整 `versionName`。本轮体积对照和验收包见[开发接续](./AGENT_REFACTORING_MASTER.md#本地-apk)。

正常配置、测试、Debug/Release 构建不改写 `legacy/app/version.properties`。需要增加版本号时单独执行：

```powershell
.\gradlew.bat :app:bumpVersionCode
```

检查版本文件变更后，在**新一次 Gradle 调用**中构建。不与 assemble 等任务放在同一命令；Android 在配置阶段读取版本号。

## CI 与常见误区

[工作流](../../.github/workflows/android.yml) 的 language 作业配置 JDK 17 和 21，执行三个独立模块的测试并上传 language-test-reports。build 作业保留 Android 原有 JDK 17 环境。模块测试不会把实验运行时加入 APK。

[Android CI](../../.github/workflows/android.yml) 在 main 的 push / pull request 上运行文档清单、runner 失败传播回归、全部发现的 Lua 套件、JAR 接管检查、JVM 单测及 Debug/Release 构建，并保存测试报告与 Release APK。工作流定义不代表某次远端运行已通过；状态以 Actions 结果为准，分支保护需在仓库设置中另行配置。

- 依赖或 SDK 缺失时，不要用关闭测试/校验的方式“修复”构建。
- 遗留 LuaJ++ 字节码的本地 JVM 测试使用 `-noverify`；这是已知兼容措施，不是线上安全保证。
- 当前工具链有废弃选项警告，不在业务修复或文档整理时顺手升级 AGP/Kotlin；迁移单独评估。
- 使用单套共享构建目录时串行运行 Gradle，避免多代理互相覆盖中间产物。
