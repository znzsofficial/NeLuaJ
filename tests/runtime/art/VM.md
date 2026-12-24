# ART 上的 Lua VM 对照

[VmComparison.java](VmComparison.java) 每个独立进程只编译并运行一个场景。固定走 PhoneBuild 的全 VM 路径，验证清单、字节码资产、无用户 DEX 和返回的 Lua 闭包。它不依赖编译对照专用接口，可使用保留相同 PhoneBuild 和 ModuleBundle 接口的旧 Debug IDE。原有 [AOT 对照](AOT.md) 用于同进程多计划比较。

## 批量运行

用 `-Paired -Baseline <上一版APK> -Earlier <更早APK> -AlsoStandalone` 可在一次设备任务内跑两代发射器对照和新旧 APK 独立进程对照。paired 行的 identical 表示两份字节码完全相同，作为本场噪声对照。旧包只用于编译受控样本，不能用工程外来字节码代替。

每个 APK 另用一个独立进程构建 25 个 Lua 模块，依次检查首次、同快照、只改资源、修改一个模块、撤销与删除依赖。记录 PhoneBuild 总耗时，核对用户代码摘要和资产。首次包含启动开销，单次序列仅作功能证据，不能据此估算缓存加速比。

先准备空闲的 API 34 只读测试 AVD、当前和旧版 IDE APK，以及与当前源码匹配的 phone-build、runtime-core、runtime-host、host-contract 模块 JAR。使用 PowerShell 7 和 JDK 21，在仓库根目录按实际设备和文件设置参数。用临时测试目录，不要与安装、构建或设备操作并行。

```powershell
$env:ANDROID_HOME = 'D:/Programs/AndroidSDK'
$base = 'D:/NeLuaJ-Test/preview-1218'
$apk = 'apps/ide/build/outputs/apk/debug/native-ide-debug.apk'
$common = @('pwsh','-NoProfile','-File','tests/runtime/art/run-vm.ps1',
            '-Serial','emulator-5576','-Apk',$apk,'-R8',"$base/d8-audit/r8link/r8lib.jar")
./tools/with-test-temp.ps1 @common -Output "$base/vm-aa-$([guid]::NewGuid())"
# 检查 A/A 后，按实际情况将 Baseline 指向有相同 VM 接口的历史 APK。
./tools/with-test-temp.ps1 @common -Baseline "$base/auto-aot/c3.apk" -Output "$base/vm-ab-$([guid]::NewGuid())"
```

[run-vm.ps1](run-vm.ps1) 只编译探针，复用固定 D8。两边使用同一个探针 ZIP 和同一份字符串样例。脚本只向已连接的测试模拟器新建目录推送文件，不安装应用，不启停设备。若使用自定义 ADB 服务端口，提前设置与启动模拟器时一致的环境变量。默认两轮，每场先 A 后 B，下一轮反向。可用 `-Rounds 1 -Scenes call` 做单场检查。

## 场景和读数

| 场景 | 一次调用 | 预期 |
| --- | --- | --- |
| counter | 500 次 s + 1 | 500 |
| sum | 500 次 s + i | 125250 |
| branch | 前 250 次加 i，后 250 次加 1 | 31625 |
| call | 500 次 s + inc(i)，inc 返回 i + 1 | 125750 |
| field | 500 次 t.s = t.s + i | 125250 |
| lookup | [真实页面文案](../../../samples/lua-releases/phone/lookup_status.lua) 查询 network | 网络连接失败 |

每个全新输出目录中的 results.txt 记录环境、APK 与探针哈希、源码及用户代码摘要。每个场景源码必须相同，同一 APK 的代码摘要也必须可重复。不同 APK 的字节码允许改变。

- build_us 和 load_us 分别度量快照编译、模块装载至 require 完成，不含读取样例、创建 Globals 或启动进程。cold_ns 是首次调用返回函数的耗时。
- 预热 12 批后记录 21 批。原先每批 6 次循环调用或 500 次查询，短批次容易受调度和预热影响。现在 counter、sum、branch 每批 128 次，call、field 每批 24 次，lookup 每批 4096 次。冷调用和每批末次校验返回数量、类型和值。raw_ns 按时间顺序列出批内平均每次调用耗时，p50_ns 和 p95_ns 为其第 11 和第 20 个有序值。包含 Java 进入 Lua 的成本，不能当作交互事件的 p95。
- A 是基线，B 是当前 APK。p50_change_B_over_A 为 B/A − 1，负值表示当前耗时更低。先看 A/A，相同 APK 的配对偏差超过 5% 时标出 aa_drift_gt_5pct=True，该批不足以决定是否采用优化。保留所有结果，模拟器读数须以真实设备复核。
- 即使 A、B 是不同 APK，第二轮起也会给出同一 APK、同一场景相对上一轮的 repeat 行。任一侧漂移超过 5% 时不据此场景宣称稳定加速。

## 同进程分离发射影响

原命令追加 `-Paired`。每场先用旧包执行 `export`，在设备测试目录新建带源码摘要、字节码摘要和编译用时的临时文件。只读本次探针自己生成的文件。新包在 `paired` 进程重编相同输入，校验旧输入与字节码摘要，再用当前运行时的两个独立 Globals 交替执行旧字节码（variant=A）和新字节码（variant=B）。奇偶轮互换加载和首批顺序。额外传 `-Earlier` 时分别对照 EA 和 AB，variant 始终按每对内的新旧角色解释。

旧包的 build_us 来自导出，不能当成每轮重编数据。成对冷调用共享进程初始化，优先看交替热批。两边 chunk 摘要相同时是字节码 A/A；差异只能反映噪声。隔离发射对照无法代替原命令对整套运行时的测量。历史独立进程结果漂移超过 5%，仅凭这些记录不能确定波动来自哪一个因素。
