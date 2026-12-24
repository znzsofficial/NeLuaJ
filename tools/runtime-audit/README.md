# Runtime APK 盘点

## 提交前隔离检出

在主仓根目录执行，目标必须是仓外尚不存在的目录。

```powershell
python -B tools/runtime-audit/check_sources.py --moves
if ($LASTEXITCODE) { throw '请先复核源码清单' }
./tools/with-test-temp.ps1 python -B tools/runtime-audit/preview_tree.py D:/NeLuaJ-Test/preview-check
```

预检检查源码路径、模块、字面量引用和可能误入的私有或生成文件。`--moves` 只列删除项的可能去向，不证明内容等价。提交前授权暂存后再用 `--require-index` 检查遗漏；Linux CI 在生成文件前执行同一检查。

脚本在目标目录内使用独立 Git 索引和对象目录，把当前工作文件（含未忽略的新文件、排除已删除文件）按 Git 属性检出到 `src/`。不会修改原暂存区，也不创建提交。先检查 `paths.txt`，核对新增资产来源、许可、密钥和用户数据。常见敏感扩展名检查不能代替人工审核。目录中的 `index` 和 `objects/` 依赖原仓对象，仅用于本地复查，不要上传。

在 `src/` 按 [CI](../../.github/workflows/android.yml) 的 native 矩阵执行对应任务。两种变体应各使用新的目录，并核对 `tree.txt` 一致。Gradle 依赖缓存、JDK、SDK、D8 和指定的本地 ECJ 不在检出内容中。树摘要不等于提交号，也不能证明远端已经收到未跟踪文件。正式发版仍需以实际提交的 Linux CI 为准。

## 用户代码摘要

新版同一后端的工程可用运行报告中的 64 位十六进制摘要核验独立包：

```powershell
python -B tools/runtime-audit/check_native.py --ide $ide --unified --backend hybrid --template $lite --application $apk --code-sha256 $expected
```

`$lite` 为同批 Lite Runtime 模板；其他档位使用匹配的模板和 `--profile`。先核验模块清单与原模板 DEX，再重算 `nelua-code-v1`：域名加 NUL，依次取 `assets/modules.list`、按 ASCII 路径排序的 `.luac`、若存在则取最后一个用户 DEX（固定名 `user.dex`）。每项为 ASCII 名加 NUL、4 字节大端长度、原始内容。摘要不涵盖普通资源、APK 签名和模板；这些另行核验。

## 正式 IDE 启用 Sora 后

不加试验开关。`check_graphs.py --ide-sora before.json after.json` 对照启用前的三份配置，要求仅 Debug 和 Release 增加 editor 0.24.7。`check_isolation.py --ide-sora --ide debug.apk --standard standard.apk` 可追加 `--release`、`--ide-export` 和 `--standard-export`，验证控件归属、测试夹具排除和两份原始许可资源。IDE 导出保留 DEX 和许可，替换工作台脚本。旧探针命令用于对照历史构建。

从本体仓库根运行。Python 3.11+ 标准库、Android SDK Command-line Tools 的 [apkanalyzer](https://developer.android.com/tools/apkanalyzer)（本次 24.0）和 JDK 17+。将工具加入 `PATH` 或传 `--analyzer`。只读本地已构建的单 APK，不安装、不运行 Lua、不解包到磁盘。仅对可信的本地构建使用。

```powershell
$sdk = 'D:/Programs/AndroidSDK/cmdline-tools/latest/bin/apkanalyzer.bat'
$dir = 'D:/NeLuaJ-Test/r0-1212'
$base = "$dir/app-75-2026-12-12_14_53_13.APK"
python -B tools/runtime-audit/audit.py --analyzer $sdk "base=$base" "empty=$dir/empty.apk" "list=$dir/list.apk" "file_transfer=$dir/file_transfer.apk" "legacy=$dir/legacy.apk" | Out-File -Encoding utf8 "$dir/report.json"
if ($LASTEXITCODE) { throw '查看各样本 error' }
python -B tools/runtime-audit/check.py --analyzer $sdk $base
```

每个 `标签=路径` 产生一条 `samples` 记录。用不同标签可重复传入同一个文件。标准错误给出对照摘要，标准输出是稳定 JSON；重定向只用**新报告路径**。`check.py` 也接受路线图中的历史 demo1，核对已知多 DEX 数字、重复扫描、输入哈希、缺文件、非 ZIP、损坏的第二个 DEX 和未知元数据。不要用 `python -O` 跑检查。

- `bytes` 是整个 APK；`groups` 的 `raw` / `compressed` 是非目录 ZIP 条目的字节和，不含签名块、对齐与目录开销。`native` 按 `lib/` 下 `.so` 路径列出；不会猜测 assets 中的动态载荷。`resources.arsc` 与各 DEX 的 SHA-256 均按解压字节计算；`res.treeSha256` 将 `res/` 下文件按完整路径排序，逐行拼接 `小写文件 SHA-256 + 两个空格 + 路径 + LF`，对 UTF-8 结果再做 SHA-256。
- 比对 `dex` 时取**文件名 → sha256**，压缩方式单独看。`packages` 为精确包名，`prefixes` 包含子包；内部类和编译器生成类也计数。沿 `class_defs → type_ids → string_ids` 读取定义，`markers` 给出所在 DEX，未定义为 `null`。仅处理根目录 `classes*.dex`、小端标准 035/037–040，每个解压后最多 256 MiB。重复条目、重复定义、无 DEX、未知格式或解析失败会报错，不输出部分总数。只校验用到的数据结构，不代替 ART、验签或全包完整性检查。
- `manifest` 取自 `apkanalyzer manifest print`，按声明保留类名和属性。`launchers` 查同一 filter 的 MAIN + LAUNCHER 或 LEANBACK_LAUNCHER，未推断组件实际启用状态。组件含 Provider 与 authority；权限请求与权限定义分列。缺失属性为 `null`，能力键只识别白名单：唯一字面值 `1` 为 `declared`，缺项 `absent`，其他或重复 `unknown`。工具失败时 `manifest=null` 且附 `error`。任一样本读取失败返回 1；不转储随意的 meta-data 值、assets 正文、签名材料或工程路径清单。

## Standard 门禁

`./gradlew :app:assembleDebug :app:assembleStandard` 后执行 `python -B tools/runtime-audit/check_standard.py --analyzer $sdk`，默认从两份构建元数据定位文件，或用 `--ide`、`--standard` 指向已留存的 APK。末尾可追加由该 Standard 普通打包的成品路径，逐一核对 DEX、包名相关 Provider、能力声明、公开入口、IDE 类、保活资源和服务。还会比对 `assets/PublicSuffixDatabase.list` 的 SHA-256，旧 Builder 丢失该文件的历史成品应报告失败。资源键采用表内字节探针，不做资源语义解析。此项只适用于首版 Standard 与普通不拆 DEX 的重建；不代替真机运行、签名或 SDK 兼容性验证。

## IDE 依赖隔离

在普通工作区使用下面的配方。两个本地 Android 库只在显式开启 `ideIsolationProbe` 时参与构建，不要把开关写进全局 Gradle 配置。先生成普通依赖图，再在同一工作区开启试验并构建三包。Release 只解析依赖。报告路径必须是新文件，构建串行执行，检查原生命令退出码。

```powershell
$env:NELUAJ_TEST_TEMP = 'D:/NeLuaJ-Test/scratch'
$out = "D:/NeLuaJ-Test/isolation-$([guid]::NewGuid().ToString('N'))"
$audit = 'tools/runtime-audit'
$sdk = 'D:/Programs/AndroidSDK/cmdline-tools/latest/bin/apkanalyzer.bat'
$graph = @('-I', "$audit/runtime_graph.gradle", '--no-configuration-cache', ':app:reportRuntimeGraphs')
& ./tools/with-test-temp.ps1 ./gradlew.bat @graph "-PruntimeGraphOutput=$out/before.json"
if ($LASTEXITCODE) { throw 'baseline failed' }
& ./tools/with-test-temp.ps1 ./gradlew.bat @graph "-PruntimeGraphOutput=$out/after.json" '-PideIsolationProbe=true' :app:assembleIdeProbe :app:assembleStandard :app:assembleDebug
if ($LASTEXITCODE) { throw 'probe build failed' }
& ./tools/with-test-temp.ps1 python -B -m unittest discover -s $audit -p 'test_*.py' -v
if ($LASTEXITCODE) { throw 'tool tests failed' }
& ./tools/with-test-temp.ps1 python -B "$audit/check_graphs.py" "$out/before.json" "$out/after.json"
if ($LASTEXITCODE) { throw 'dependency graphs differ' }
& ./tools/with-test-temp.ps1 python -B "$audit/check_isolation.py" --analyzer $sdk --report "$out/bases.json"
if ($LASTEXITCODE) { throw 'APK isolation failed' }
```

- [依赖图](./runtime_graph.gradle)记录各运行时配置实际选中的组件和依赖边，排除仅作为约束的边。单列本地文件的相对路径与 SHA-256。组件数包含直接依赖，不能当成 APK 内类数。[图对照](./check_graphs.py)要求三个常用变体分别与基线一致，试验图相对 Debug 只能增加 `:app → :probe-direct → :probe-leaf`。核对的是已选版本和本地输入，未对远程制品逐件验签。
- [APK 检查](./check_isolation.py)默认从构建元数据找包，留存包可传 `--ide`、`--standard`、`--probe` 和可选的 `--release`。`--report` 在所有检查通过后向新文件写入规则与各包盘点。试验包使用独立包名与 Provider，启动页只显示包名和两库返回的 `direct / leaf`，不加载 IDE 工作台。不要把它设为默认底包。
- [默认规则](./isolation_rules.json)要求试验包具备全部标记，其他包命中任意一项即失败。`--rules` 可指定非空 JSON 对象，类别为 `classes`、`packages`、`resourceKeys`、`assets`、`native`、`components`、`permissions`，每类用非空字符串数组。类查实际 DEX 定义，包名包含子包，资源键检查短 ASCII 键的字符串池字节，资产写完整 ZIP 路径，原生库可用文件名或带 ABI 的完整路径。未列入规则的内容仍须比对依赖图与盘点报告。
- 对同批不拆 DEX 成品，追加 `--ide-export` 和 `--standard-export`，各自后接一个或多个 APK 路径。除隔离标记外还比对所属底包的各 DEX 与运行时后缀表哈希。未传成品时只证明底包检查通过。另核对 Builder 回执的底包、输出哈希及独立启动，见[隔离计划](../../docs/legacy/IDE_DEPENDENCIES.md)。
- 反向对照只用于默认规则。手选 `.ideprobe` 导出无同名资产的空工程，给脚本传 `--probe-control` 和该 APK 路径。预期保留试验包的 DEX、类、包名及资源键，两个试验资产应被替换。该成品不能计入普通导出。所有输入按 SHA-256 拒绝重复，`--release` 还会拒绝可调试包，实际构建来源另查打包记录。

## Sora 核心试验

沿用上节的 `$out`、`$audit`、`$sdk`、`$graph` 和同工作区普通图 `before.json`。首次解析需要 Maven Central。使用新的输出路径，两个开关都只在命令行传入。

```powershell
& ./tools/with-test-temp.ps1 ./gradlew.bat @graph "-PruntimeGraphOutput=$out/sora.json" '-PideIsolationProbe=true' '-PideSoraProbe=true' :app:assembleIdeProbe :app:assembleStandard :app:assembleDebug
if ($LASTEXITCODE) { throw 'Sora build failed' }
& ./tools/with-test-temp.ps1 python -B "$audit/check_graphs.py" --sora "$out/before.json" "$out/sora.json"
if ($LASTEXITCODE) { throw 'Sora dependency graphs differ' }
& ./tools/with-test-temp.ps1 python -B "$audit/check_isolation.py" --sora --analyzer $sdk --report "$out/sora-apks.json"
if ($LASTEXITCODE) { throw 'Sora isolation failed' }
```

对照普通成品时追加 `--ide-export` 与 `--standard-export`。图检查限定 0.24.7 核心及其三条共享依赖，不能升级公共库。APK 检查在原有 8 个标记之外核对 CodeEditor、Sora 包、SoraPane、`codeEditorStyle` 资源键、试验页与文件会话脚本、许可与来源文件，共 16 项。此处针对固定的 QA 工程，用户工程若有同名文件需另核实来源。单独的本地夹具模式继续使用原配方。详见[试验说明](../../docs/legacy/IDE_DEPENDENCIES.md#sora-核心试验)。

## Sora 工作台试验

日常工作台只需 `-PideStandaloneWorkbench=true`。沿用上节的工具变量和普通图，`$out` 使用新的绝对路径。只需试用时可以省略依赖图参数和普通两包任务，保留 `:app:assembleIdeProbe`。

```powershell
& ./tools/with-test-temp.ps1 ./gradlew.bat @graph '-PideStandaloneWorkbench=true' "-PruntimeGraphOutput=$out/standalone.json" :app:assembleIdeProbe :app:assembleStandard :app:assembleDebug
if ($LASTEXITCODE) { throw 'Standalone workbench build failed' }
& ./tools/with-test-temp.ps1 python -B "$audit/check_graphs.py" --standalone-workbench "$out/before.json" "$out/standalone.json"
if ($LASTEXITCODE) { throw 'Standalone dependency graphs differ' }
& ./tools/with-test-temp.ps1 python -B "$audit/check_isolation.py" --standalone-workbench --analyzer $sdk --report "$out/standalone-apks.json"
if ($LASTEXITCODE) { throw 'Standalone isolation failed' }
```

输出 `NeLuaJ-Workbench-75-*.APK`。工作台依赖图相对普通 Debug 只加 Sora 核心，检查 17 项标记，其中 9 项夹具标记必须缺席。禁止和 `ideIsolationProbe` 并用。与下方工作台共用包名和输出目录，安装会相互替换。仍仅用于本地开发。

**保留含夹具的三开关模式**，用于直接和传递依赖对照。它沿用 `ideProbe` 构建类型，输出为 `NeLuaJ-Sora-Workbench-75-*.APK`，安装包名为 `github.znzsofficial.neluaj.ideprobe.workbench`，可与普通 IDE 及私有样本版并存。工作台会访问真实的工程目录，独立包名只隔离应用私有数据。复测请用一次性测试环境中的样本工程。保留旧试验 APK 时先复制到独立证据目录，三种试验共用输出目录。

```powershell
$flags = @('-PideIsolationProbe=true', '-PideSoraProbe=true', '-PideSoraWorkbench=true')
& ./tools/with-test-temp.ps1 ./gradlew.bat @graph @flags "-PruntimeGraphOutput=$out/workbench.json" :app:assembleIdeProbe :app:assembleStandard :app:assembleDebug
if ($LASTEXITCODE) { throw 'Workbench build failed' }
& ./tools/with-test-temp.ps1 python -B "$audit/check_graphs.py" --sora "$out/before.json" "$out/workbench.json"
if ($LASTEXITCODE) { throw 'Workbench dependency graphs differ' }
& ./tools/with-test-temp.ps1 python -B "$audit/check_isolation.py" --sora-workbench --analyzer $sdk --report "$out/workbench-apks.json"
if ($LASTEXITCODE) { throw 'Workbench isolation failed' }
```

沿用上节的普通图与工具变量。工作台与私有样本版的依赖图规则相同。APK 检查用工作台专属的 `SoraWorkbench.lua` 取代两份样本脚本，共 15 个标记。另拒绝残留的样本脚本和根目录下的样本会话副本，对照同次 Debug 的 7 份共享脚本哈希、权限、组件和查询包名。Provider authority 和私有权限随应用 ID 改变。工作台模式不接受 `--probe-control`，请勿把试验包用作底包。关闭第三个开关恢复私有样本，关闭全部开关恢复普通构建。语言功能可用[定向 JVM 命令](../../tests/README.md#sora-语言功能)验证，Sora 适配测试只在开启核心试验时加入。

## 生成对照组

另选空目录，使用固定的桌面 LuaJ++ 和当前模板生成器；此步骤只针对仓库测试夹具，独立于 APK 盘点。先确认模板快照与选定底包相符。

```powershell
$env:NELUAJ_TEMPLATE_FIXTURES = (New-Item -ItemType Directory 'D:/NeLuaJ-Test/r0-replay').FullName
$env:NELUAJ_ASSETS = 'legacy/app/src/main/assets'
javac -encoding UTF-8 -cp tests/libs/luajpp.jar -d tests/out tests/Run.java
java '-Dfile.encoding=UTF-8' -noverify -cp 'tests/libs/luajpp.jar;tests/out' Run tools/runtime-audit/samples.lua
Copy-Item -Recurse tools/runtime-audit/R0_legacy $env:NELUAJ_TEMPLATE_FIXTURES
```

`R0_legacy` 是合成的旧式布局与动态绑定夹具。保持 LF 文件字节以复现工程哈希。工程指纹沿用 `treeSha256` 算法，路径为相对工程根的 `/` 分隔路径。验收设备、Builder 选项和回退条件见[运行时盘点](../../docs/legacy/RUNTIME_INVENTORY.md)。

## R1 扩展验收

换一个空目录并在运行 `samples.lua` 前设置 `$env:NELUAJ_RUNTIME_MATRIX = '1'`，即可用 `Registry.IDS` 生成全部 `R1_<id>` 工程（默认主题）。复制 `tools/runtime-audit/R1_abi` 到同一目录，另将 `legacy/app/src/main/res/drawable/icon.png` 复制到该工程根测试图标替换。复测 R0 前移除该环境变量。

选择 Standard，逐个关闭和开启「预编译 Lua」，保持「选择并移除 Java 类」关闭。用相同证书签名，核对回执和成品。源码模式逐文件比对工程字节，预编译模式核对 Lua 二进制头及非 Lua 文件，两个模式均单列运行时后缀表。卸载开发工具和底包后运行。ABI 工程应显示 `ABI OK: example.co.uk`，覆盖返回表配置、跨 `try` 循环控制与 `finally` 顺序、OkHttp 离线域名查询。该工程不申请网络权限。
