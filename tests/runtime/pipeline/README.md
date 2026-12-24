# IDE 与独立 Runtime 的同源验证

**接续验证。** [当前产物](../../../docs/language-runtime/06-validation.md#当前开发检查点)与旧设备证据分开记录。B5 首先测[单文件重跑](../../../docs/language-runtime/21-runtime-optimization.md#b5-与-l6-单文件重跑)。新 IDE 从「更多操作」搜索命令，长按标题查看已打开文件，问题和输出按需展开；复用旧坐标脚本前先确认控件。

**C2/C3 待补。** 同一份可公开的多页样例先跑一档，记录输入摘要、实际选编、包名、IDE 与应用 APK 摘要、设备 ABI 和系统。对照原生列表、详情、菜单与返回、外部选择取消、断网重试、组合超时、退出与重建。获授权交付独立 APK 后停止 IDE 再验证。为用户另备 ARM64 操作步骤、预期结果与脱敏记录表。低内存重建、覆盖升级和实验密钥恢复分开记录；没有真机结果的格子保持待验。

[project](project/main.lua) 是一份不需要外部服务的三文件工程。保持目录结构，用同一份文件测试两条链路。仅对自有、可信的工程使用 Runner 和实验包。

[已有设备证据](../../../docs/language-runtime/06-validation.md#b5-前的压缩点核对)按构建、档位和操作分别记录。下方是当前样例的复现步骤。ProbeL4 和 ProbeL5 在不同批次增加过控件和断言，旧截图、坐标与当前代码不一定对应。

## 受控绘制 View 原型

[ProbeDraw](ProbeDraw/main.lua) 使用 [Lite 可信原生页](ProbeDraw/nelua.json)。开发实验仅识别 `main.lua` 的首行 `--@preview-view demo.MeterView extends android.view.View onDraw(android.graphics.Canvas)`。入口仍走 VM，生成类需要 Hybrid IDE 的 D8。该注释只供原型验证，不能据此推断任意 Java 继承或手动 `super` 已支持。

1. IDE 构建后，设置 JDK 21 的 `JAVA_HOME`，从仓库根目录通过 `tools/with-test-temp.ps1` 执行 `pwsh -NoProfile -File tests/runtime/art/draw/control.ps1 -AndroidJar <SDK 的 android.jar> -Output <全新目录>`。将其中的 `DrawControl` 与 `ProbeDraw` 分别放进隔离测试设备。对照工程用[手写 Java 子类](../art/draw/control/demo/MeterView.java)的单类 JAR；SDK 和宿主类不进 JAR。
2. 点击运行并确认信任，初始蓝色、READY；点击绘图区后橙色、DONE。`ProbeDraw` 日志应先创建再同步绘制。离开重开后核实 View 身份更新、旧回调失效。DRAW ERROR 应定位到 Lua 中的显式 `error`，检查不会造成宿主闪退。
3. 关闭可信 Java 或改为协程页、替换父类或方法签名、与源码或本地依赖重名时应阻止生成。画布限当前同步调用使用，不保存，不异步转交。比较内置与导出编译的 VM 入口、工程类清单、DEX 和用户代码摘要；独立安装另验。

## 原生异步函数组合

[ProbeL5](ProbeL5/main.lua) 使用[可信原生页、纯 VM](ProbeL5/nelua.json)。

1. 点击 LOAD 后立即点击 PING，较快任务先显示 `Done B`，同时看到 `Loading` 和 `Clicks 1`。约五秒后显示 `Done BA` 与 `Results AB`。前者是实际完成顺序，后者是组合返回顺序。代码同时核对尾 nil 和原 View 身份。
2. 点击 FAIL，短任务抛错，等待中的兄弟任务清理后显示 `Sibling closed`，父任务显示 `Caught`，按钮变为 `Cleaned`。再次点击 PING 仍能更新计数。
3. 重新点击 LOAD，等待期间按系统返回，回到编辑器。关页时先清理子任务再清理父任务的顺序另有 JVM 反例。

整组超时与取消：新启动后点 TIMEOUT，约 1.2 秒后同时看到 `Sibling closed` 和 `Timeout`。点 START，显示 `Done B` 后、A 完成前点 CANCEL，应显示 `Cancelled`，按钮恢复为 START。重新启动，预期 `Done BA` 与 `Callback AB`，点击 PING 仍能更新计数。再启动并立即返回，旧任务不能更新后续页面。

## 原生列表与详情

[ProbeL4](ProbeL4/main.lua) 使用 [Lite 原生页与纯 VM](ProbeL4/nelua.json)。启动后应显示 `L4 Ready`，此时 OPEN 不可用。页面用同一 TextView 交替写系统字符串资源 ID 和文字，按当前系统语言核对 `getString`。

1. 点 Alpha，详情显示 `Detail Alpha`，点 OPEN 得到 `Opened Alpha 1`。
2. 详情中列表已隐藏。按系统返回，恢复 `List 1`，OPEN 不可用。点 Beta 再点 OPEN，应为 `Opened Beta 2`。
3. 点 DETACH 再点 OPEN，保持 `Detached 2`。返回列表，重新选 Alpha 并点 OPEN，应为 `Opened Alpha 3`。
4. 从屏幕边缘滑动返回，确认恢复 `List 3`；再次返回应执行宿主默认动作。内置运行回到编辑器，独立应用以系统任务栈为准。对照工程去掉整个 `onBackPressed` 声明后，在详情中也应直接执行默认动作。

外部结果验证使用新的页面和一份未通过 `file.pick` 选过的测试文本。点 MISSING，预期 `Missing unavailable`。点 EXTERNAL 进入系统选择器，返回取消得到 `External cancelled`。再次打开并选中文本，预期 `External -1 unselected`。请求创建后故意改写原 Intent，仍应打开选择器；返回的真实 Intent 可以取出 URI，但 `file.read` 没有新增选择记录。操作后菜单和返回仍应可用。

菜单验证从新启动的同一页面开始。启动时断言 `activity.intent` 可读并与显式方法取得相同 action；每次选择时断言 `item.itemId` 与 `item:getItemId()` 一致。点工具栏 NEXT 选中 Alpha，点 OPEN 再点 NEXT 应切到 Beta。打开溢出菜单选 RESET，显示 `Reset 0`。点工具栏左侧返回按钮应恢复 `List 0`，再点一次结束页面。另用副本将 `back = true` 改为 `toolbar = false`，删除 `:setShowAsAction(2)`，用系统菜单键检查 Activity 选项菜单；无操作栏主题下不保证可见入口。显式设置 `screen.toolbar().onMenuItemClick` 后只应交给新监听器。

## 原生异步事件

打开 [Probe27](Probe27/main.lua)（[配置](Probe27/nelua.json)），在测试设备的下载目录放一份内容已知的 UTF-8 `.txt` 文本。分别在内置运行、打包后独立安装并停止 IDE 的环境中验证。日志标签 `NeLuaC1`；只在测试工程里写日志。

1. 一秒内依次点 Delay 1s、Ping、Delay 1s，再长按 Ping。两个延时都只写回一次，计数显示 Ping 1 / Hold 1。检查启动、恢复、写入、清理顺序及 `thread=main`、`same=true`。以实际日志顺序确认两次等待重叠。
2. 点 Delay 1s 后立即点 Pick text。选择器保持打开超过一秒，旧页面不写回；返回取消后看到 `Pick: cancelled`，延时恢复。再点 Pick text 选中文本，确认同一事件先收到 URI，再完成读取，页面显示字节数和正文。
3. 等待期间旋转，按页面身份判断是否重建。再用改变系统字体大小等会重建 Activity 的操作，或直接退出。销毁前应有未完成事件的 cleanup，销毁后该事件不再 resume 或 write。新实例首次点击使用新的控件身份。复原设备设置。

## 原生多方法监听器

[Probe28](Probe28/main.lua) 通过[静态 Box](Probe28/res/layout/main.lua)的 ID 获取真实容器，在运行时用 `SeekBar(activity)` 构造并挂载滑块。使用[原生页配置](Probe28/nelua.json)分别内置运行和独立安装。初值 15，点 Change 后显示 Code 25。拖动到中间偏右，松手后 `onStopTrackingTouch` 等待 80 毫秒，显示 Stopped 和当前事件数。点 Detach、Change，进度增加，事件数和最后一次 User 文字不变；点 Attach、Change，恢复 Code 更新且事件数只加一。滑动过程的回调次数取决于设备，不能固定断言。

## 自动编译入口取证

仅在隔离测试构建应用 [probe26-entry.patch](probe26-entry.patch)，按混合版参数生成专用 IDE。构建完撤除补丁并核对 DynamicClassEmitter 源文件摘要，另存测试包，避免交付带日志的测试编译器。按进程在 System.out 中匹配 Probe26.enter。内置运行和独立 APK 分别取启动、空输入和 Alice 后的累计次数，应为 0、1、2，生成类和 fn0 名称相同。VM 对照应为 0、0、0。另核对生成 DEX 中 fn0 内的业务分支。见[设备记录](../../../docs/language-runtime/06-validation.md#2026-12-18-签名替换与低内存方法入口验证)。

## 原生页面自动编译

在带 D8 的单包 IDE 中打开 [Probe26](Probe26/main.lua)。不指定 jvmModules。先用空输入点 Check，再输入 Alice 后重试，应依次出现 Required 和 Accepted。点 Delay 后取消，等待超过三秒，确认仍是 Cancelled。点 Missing 再点 Fetch，网络可用时分别得到 Retry 404 和 OK 200。再次点 Delay 后回桌面，等四秒恢复，检查 Pause 和 Resume 计数及 Done。

对照输出面板和打包报告，只有 validate.lua 进入 DEX。独立安装后强停 IDE 再重复。核对 APK 索引和生成方法中的分支。静态产物审计只检查模块清单和依赖隔离，主线程准入由编译器测试验证。

## 单包产物一致性

[中大型工程夹具与越界用例](SCALE.md)可复测多模块工程。比对同一修订、相同后端的运行报告与打包摘要。使用 `check_native.py --unified` 的 `--application` 和 `--code-sha256` 参数，从独立包重算用户代码摘要。具体命令见[审计说明](../../../tools/runtime-audit/README.md#用户代码摘要)。

## 原生双包（历史）

在本体根目录用 JDK 21 和 Android SDK 37.2 串行构建。独立包名 `github.znzsofficial.neluaj.next` 与 `com.nekolaska.builder.next` 可与旧版并存，无需另装 Runner 或检出上游。

```powershell
./tools/with-test-temp.ps1 ./gradlew.bat --no-parallel -PneluaNativeIde=true :native-ide:testDebugUnitTest :native-ide:assembleDebug :native-ide:assembleRelease :phone-compiler:builderJar
$b = (Resolve-Path ../NeLuaJ+Builder).Path
$hostJar = (Resolve-Path runtime/android/build/libs/nelua-host.jar).Path
./tools/with-test-temp.ps1 "$b/gradlew.bat" -p $b --no-parallel "-PneluaHostJar=$hostJar" -PneluaBuildTemplate=true :native-builder:testDebugUnitTest :native-builder:assembleDebug :native-builder:assembleRelease
$ide = "apps/ide/build/outputs/apk/debug/native-ide-debug.apk"
$template = "$b/bundle-runtime/build/template/outputs/apk/release/bundle-runtime-release-unsigned.apk"
$builder = "$b/native-builder/build/outputs/apk/debug/native-builder-debug.apk"
python -B tools/runtime-audit/check_native.py --ide $ide --native-builder $builder --template $template
```

两仓都有手动工作流 Native preview pair。由本体触发时传入 `builder_sha`，由 Builder 触发时传入 `ide_sha`，均为另一仓已推送的完整 40 位提交号。两端核对 HEAD 后复用本体的[联建动作](../../../.github/actions/native-pair/action.yml)。两仓必须已包含独立模块和配套校验脚本。下载未签名双包时保留 pair.txt 和 SHA256SUMS。默认 VM 路线无需 D8。

### 本地签名与升级校验

在受信任的本体检出中运行。先审核两个 APK 和 Runtime 模板来源。使用本地配对构建的模板或从对应 Builder 中提取 `assets/nelua-template.apk`，与 pair.txt 中的摘要核对。签名仅在本机交互终端进行，一次输入 PKCS12 口令，脚本通过标准输入分别交给 SDK 签署双包。不要把口令写入脚本、参数、环境变量、CI 或日志。输出目录须为新目录。

```powershell
$pair = @{
    BuildTools = "$env:ANDROID_HOME/build-tools/37.0.0"
    KeyStore = $localP12
    CertificateSha256 = $trustedCertificateSha256
    Ide = "apps/ide/build/outputs/apk/release/native-ide-release-unsigned.apk"
    Builder = "$b/native-builder/build/outputs/apk/release/native-builder-release-unsigned.apk"
    Template = $template
    OutputDirectory = $newOutputDirectory
}
./tools/runtime-audit/sign-native-pair.ps1 @pair
```

首次发布使用独立核验的证书指纹。后续发布追加 `-OldIde` 和 `-OldBuilder`，指向可信的上版 Next 双包。工具要求两边各自的版本码严格增加。仅核查成品可使用 [check_release_pair.py](../../../tools/runtime-audit/check_release_pair.py)。Legacy 与 Next 包名不同，不能用 Legacy 充当升级基线。签名后交付前还要在隔离设备核对安装和数据保留。

核验手机导出 APK 时另传 `--application <路径>`。此项核对 DEX、资源、协议、许可与模板。签名和安装另验。见[手机工程手册](../../../docs/manual/phone-project.md)。

测试手机端混合导出时，先在本体运行 `./tools/with-test-temp.ps1 ./gradlew.bat --no-parallel "-PneluaPhoneD8=D:/Programs/AndroidSDK/build-tools/34.0.0/lib/d8.jar" :phone-compiler:builderJar :class-compiler:builderJar`。在上方 Builder 命令中追加同一 `-PneluaPhoneD8` 参数。隔离 Debug 使用本地 SDK，D8 随产品分发的条件仍需核对。Builder 校验两个编译器 JAR 的配对标记，使用同版本 ASM 和本地 D8。可通过 `-PneluaClassJar` 指定其他配对产物。按手册选两个模块，导出后应保留模板全部 DEX，新增一个连续编号的 DEX，类名与 modules.list 和 jvmModules 一致。

## 按模块混合编译

这是桌面 Builder 的独立 Debug 实验。先按下文构建同一份源码的 host.jar，使用 JDK 21。在本体根目录中执行，$d 为本次的产物目录。

```powershell
./tools/with-test-temp.ps1 ./gradlew.bat --no-parallel :compiler:installDist
$b = (Resolve-Path ../NeLuaJ+Builder).Path
$src = (Resolve-Path tests/runtime/pipeline/project).Path
./tools/with-test-temp.ps1 "$b/gradlew.bat" -p $b --no-parallel "-PneluaHybridSources=$src" "-PneluaHostJar=$d/host.jar" :bundle-runtime:assembleDebug
```

输入为受信任的 Lua 源目录，使用固定的实验应用身份，仅编译 Lua 模块。不可同时指定模板或已验证 Bundle。本节仅描述桌面自动选择策略。手机 Builder 采用上方的显式选择策略，不接收外部 Class 或 DEX。

编译器从同一份绑定 IR 校验 VM 语义，再选择能整体编译的模块。无捕获同步函数可作为 Lua 函数导出，使用当前 Globals。依赖 require、捕获变量或挂起的模块保留在 VM。语法错误或缺少模块会终止构建。日志及 `bundle-runtime/build/generated/hybrid/<本次目录>/output/targets.tsv` 记录 Class 名称、函数编号及源码行，或 VM 选择原因。报告表示编译选择，DEX 结果另查 APK。

Gradle 将生成类交给 D8，APK 仅保留一份模块实现。索引中普通行对应 .luac，带制表符的行指向 APK 内固定命名空间的类。链接失败直接报错。未验证这一入口的 R8、长循环取消或执行性能，仅限可信代码。

## 内置运行的双包实验

三份 APK 生成后可执行 `./tests/runtime/pipeline/check-pair.ps1 -Ide <内置运行版.apk> -Builder <打包器.apk> -Template <模板.apk>`。脚本核对当前检出的宿主协议标记和打包器内模板的完整摘要，输出三个文件的 SHA-256。签名与实际交接另验。遇到旧宿主缺标记时，从源码重新生成 host.jar 和模板，参见[协议维护约定](../../../docs/language-runtime/09-project-build.md#双包交接协议)。

先按下方步骤生成当前源码对应的 host.jar。用下面的命令构建含内置运行入口的 IDE Debug，另装手机 Builder 即可。无需安装 Runner APK。两个工具沿用同一调试签名。未传开关的 IDE 继续使用独立 Runner。

```powershell
./tools/with-test-temp.ps1 ./gradlew.bat --no-parallel -PneluaEmbedded=true "-PneluaHostJar=$d/host.jar" :app:assembleDebug
```

在带标记的文件中选择「在 IDE 内运行（实验）」，核对工程路径后确认信任。入口和子页只供本应用调用。独立进程 `:nelua` 与 IDE 共享应用权限和数据访问能力，不能作为不可信代码沙箱。实验包仍用 LuaJ++ 驱动 IDE 自身，不能用作旧工程发行底包。新应用通过 Builder 的独立 Runtime 模板导出。

## 手机上从新建到安装

先按下方步骤构建 host.jar、IDE 和 Runner，在本体仓库运行以下两条命令生成带独立 Runtime 模板的 Builder Debug。两个仓库应使用同一 Debug 签名。默认 Builder 不含实验入口。

```powershell
$b = (Resolve-Path ../NeLuaJ+Builder).Path
./tools/with-test-temp.ps1 "$b/gradlew.bat" -p $b --no-daemon --no-parallel "-PneluaHostJar=$d/host.jar" -PneluaBuildTemplate=true :bundle-runtime:assembleDebug
./tools/with-test-temp.ps1 "$b/gradlew.bat" -p $b --no-daemon --no-parallel "-PneluaHostJar=$d/host.jar" "-PneluaTemplate=$b/bundle-runtime/build/template/outputs/apk/debug/bundle-runtime-debug.apk" :app:assembleDebug
```

1. 内置运行版安装同签名 IDE 与 Builder 两个 Debug 包，外置运行版另装同签名 Runner。新建 NeLua 工程，打开带 `--!nelua` 的 main.lua。从运行菜单试运行或打包。两者读取同一规则生成的快照，包含当前 Lua 编辑文本和其他文件的磁盘版本。
2. `nelua.json` 指定应用身份，示例见下。新模板不再生成 `init.lua`。双配置时以 JSON 为准，详见[工程配置](../../../docs/language-runtime/09-project-build.md#工程配置)。`icon` 可省略，指定时使用工程内不超过 2048 × 2048 的 PNG。`assets/` 按相对路径保留，`await("asset.read", "hello.txt")` 读取 assets/hello.txt 的 UTF-8 文本，最多 256 KiB。暂不编译 Android res 目录。
3. `pages` 的值是模块名，例如 pages.detail 对应 pages/detail.lua。`endpoints` 仅接受 HTTPS。`trustedJava` 默认为 false，仅在信任全部代码时开启。Runner 中同包名共用存储，独立安装的应用另有自己的数据目录。
4. Builder 在手机上编译模块并签名，可另存或经系统安装器确认安装。使用本机 Builder 单独生成的实验密钥，清除 Builder 数据会失去覆盖更新能力。正式签名及旧工程打包流程不参与。

```json
{"appName":"Pocket Lab","packageName":"com.nekolaska.mobilecheck","versionName":"2.3.1","versionCode":23,"icon":"assets/icon.png","pages":{"detail":"pages.detail"},"endpoints":{"index":"https://www.lua.org/ftp/"},"trustedJava":false}
```

## 构建

本体和 Builder 采用相邻目录。使用 JDK 21、本体与 Builder 各自的 Gradle 包装器。首次构建宿主时使用与[独立 ART 实验](../../README.md#双后端与任务宿主)相同的固定上游检出和 Android 适配流程。下面的输出目录需要全新，已生成的同版本 host.jar 可复用。

```powershell
$d = 'D:/NeLuaJ-Test/integrated-01'
New-Item -ItemType Directory -Path $d
./tools/with-test-temp.ps1 pwsh -NoProfile -File tests/runtime/art/build.ps1 -Checkout D:/NeLuaJ-Test/runtimeA/luajvm -Sdk D:/Programs/AndroidSDK -OutputJar "$d/host.jar" -HostBundle
./tools/with-test-temp.ps1 ./gradlew.bat --no-parallel "-PneluaHostJar=$d/host.jar" :app:assembleDebug :nelua-runner:assembleDebug
./tools/with-test-temp.ps1 pwsh -NoProfile -File ../NeLuaJ+Builder/bundle-runtime/package.ps1 -Source tests/runtime/pipeline/project -HostJar "$d/host.jar" -Output "$d/package"
```

## 验证

1. 记录测试模拟器原包版本和工程目录状态。安装同签名 Runner 与 IDE。将 project 复制为 LuaJ/Projects/Pipeline，保留文件名和目录结构。
2. 在 Sora 打开 main.lua，从“运行”选“用 NeLua Runner 运行工程（实验）”。检查页面为 NeLua ready / 42，返回后原编辑器仍在。Runner 仅从 IDE 取得一次临时只读源码快照。进入后台可能触发 IDE 原有的保存策略。
3. 在另一份空测试工程写入以下 main.lua，再次显式试运行。应收到 main.lua 第 4 行的错误，选择“定位源码”确认高亮原行。编辑或替换文件后不得复用过期定位。
4. 安装 package/NeLua-standalone-debug.apk，直接从桌面启动。比较相同的可见文字，并逐项比对 APK 中 assets 与 bundle 的三个字节码和 modules.list。nelua.manifest 用于构建期校验，不应打入 APK。

```lua
--!nelua
return function()
    local missing = nil
    return missing.title
end
```

两条链路都使用 APPLICATION 及候选 VM。Runner 在独立应用内加载前端生成的文本。Builder 的电脑端模块使用已编译 Bundle。入口返回无参数函数，模块顶层不能挂起。三文件样例未配置 Java 授权、网络端点或路由。实验宿主不提供恶意脚本沙箱或死循环抢占。
