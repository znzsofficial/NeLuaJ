# IDE 与独立 Runtime 的同源验证

[project](project/main.lua) 是一份不需要外部服务的三文件工程。保持目录结构，用同一份文件测试两条链路。仅对自有、可信的工程使用 Runner 和实验包。

## 按模块混合编译

这是桌面 Builder 的独立 Debug 实验。先按下文构建同一份源码的 host.jar，使用 JDK 21。在本体根目录中执行，$d 为本次的产物目录。

```powershell
./tools/with-test-temp.ps1 ./gradlew.bat --no-parallel :compiler:installDist
$b = (Resolve-Path ../NeLuaJ+Builder).Path
$src = (Resolve-Path tests/runtime/pipeline/project).Path
./tools/with-test-temp.ps1 "$b/gradlew.bat" -p $b --no-parallel "-PneluaHybridSources=$src" "-PneluaHostJar=$d/host.jar" :bundle-runtime:assembleDebug
```

输入为受信任的 Lua 源目录，使用固定的实验应用身份，仅编译 Lua 模块。不可同时指定模板或已验证 Bundle。现有手机端快照、工程配置和资源合并流程仍走 VM，不接收外部 Class 或 DEX。

编译器从同一份绑定 IR 校验 VM 语义，再选择能整体编译的模块。无捕获同步函数可作为 Lua 函数导出，使用当前 Globals。依赖 require、捕获变量或挂起的模块保留在 VM。语法错误或缺少模块会终止构建。日志及 `bundle-runtime/build/generated/hybrid/<本次目录>/output/targets.tsv` 记录 Class 名称、函数编号及源码行，或 VM 选择原因。报告表示编译选择，DEX 结果另查 APK。

Gradle 将生成类交给 D8，APK 仅保留一份模块实现。索引中普通行对应 .luac，带制表符的行指向 APK 内固定命名空间的类。链接失败直接报错。未验证这一入口的 R8、长循环取消或执行性能，仅限可信代码。

## 内置运行的双包实验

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
./tools/with-test-temp.ps1 "$b/gradlew.bat" -p $b --no-daemon --no-parallel "-PneluaHostJar=$d/host.jar" "-PneluaTemplate=$b/bundle-runtime/build/outputs/apk/debug/bundle-runtime-debug.apk" :app:assembleDebug
```

1. 安装 IDE、Runner 和 Builder 这三个 Debug 包。新建 NeLua 工程，打开带 `--!nelua` 的 main.lua。使用运行菜单中的实验入口试运行或打包。两者读取同一规则生成的快照，包含当前编辑器文本和其他文件的磁盘版本。
2. `nelua.json` 指定应用身份，示例见下。`init.lua` 供原 IDE 识别，打包时不执行。`icon` 可省略，指定时使用工程内不超过 2048 × 2048 的 PNG。`assets/` 按相对路径保留，`await("asset.read", "hello.txt")` 读取 assets/hello.txt 的 UTF-8 文本，最多 256 KiB。暂不编译 Android res 目录。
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
