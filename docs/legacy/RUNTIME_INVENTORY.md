# 运行时依赖与 APK 基线

最新进展见[签名版 77](#签名版-77-的底包边界)。开发构建见[正式 IDE 底包](#2026-12-14-正式-ide-底包)，此前取样见[同工程三模式对照](#2026-12-14-同工程三模式对照)及[Sora 工作台隔离](#2026-12-14-sora-工作台隔离)，私有样本与两条导出路径见[Sora 依赖隔离](#2026-12-14-sora-依赖隔离)，本地夹具基线见[IDE 依赖隔离](#2026-12-13-ide-依赖隔离)，此前全模板取样见 [R1 扩展验收](#r1-扩展验收)。下方 R0 的 37.0 编译失败为历史记录，已通过 37.2 解决。

## 签名版 77 的底包边界

[本体与 Standard 77](./HOME_VALIDATION.md#2026-12-14-本体与-standard-77-签名构建) 的签名包通过 13 项隔离标记核对。默认 IDE 底包有 3 个根 DEX、13,058 个类，仍含编辑器、Sora、Agent 与 MCP。可选 Standard 有 2 个根 DEX、12,125 个类，未发现 `com.nekolaska.agent`、`ai`、`editor`、`home`、`mcp` 实现包及 Sora。证据为 `D:/NeLuaJ-Test/release-77-1214/release.json`。本轮未用 Builder 导出签名工程。

## 签名版 76 的底包边界

本次核对 `D:/NeLuaJ-Test/release-76-1214/NeLuaJ-76/` 两个签名 APK 的 SHA-256，均与 `release.json` 的盘点输入一致。[签名与哈希](./HOME_VALIDATION.md#2026-12-14-本体-76-与-builder-134-签名构建)和[构建脚本](../../legacy/app/build.gradle.kts)可交叉核对。

| 检查项 | IDE 76（默认底包） | Standard 76（可选） |
|---|---|---|
| `com.nekolaska.agent`、`ai`、`mcp` 及其子包 | 有，含 MCP 客户端与服务端代码 | 已排除 |
| `com.nekolaska.editor`、`home` 与 Sora | 有 | 已排除 |
| `AgentKeepAliveService`、Agent 与 MCP 脚本 | 含保活服务和 IDE 脚本 | 无保活服务，无相关脚本 |
| DEX / 类数 | 2 / 13,042 | 2 / 12,125 |

Standard 与本体共用 LuaJ++、Java 桥接及其他公共库。排除 IDE 的实现包不表示清除了所有通用网络、界面或基础工具类。`com.nekolaska.io`、`data`、`widget` 等仍存在。

**选择底包决定导出内容。** 常规 Builder 打包会替换工程脚本并保留底包 DEX。使用默认 IDE 底包时，用户 APK 可能含 IDE 类，即使未使用相关功能。若要排除上述实现，安装 Standard 并在 Builder 选择它。这里核对的是签名底包，下面的导出对照来自开发构建。签名版 76 导出的实际工程仍待独立取样。

## 2026-12-14 正式 IDE 底包

[本轮构建与哈希](./HOME_VALIDATION.md#2026-12-14-正式-ide-接入)。`D:/NeLuaJ-Test/ide-release-prep-1214/fix/bases.json` 对照同一 R1_list 副本、同一 Builder 组装测试和下表六份未签名 APK。IDE 及其导出保留 Sora、18 个 DEX 和两份 `res/raw/sora_*.txt`。Standard 及其导出 16 个 DEX，均无 Sora。13 项隔离标记和许可原文检查通过。默认底包仍为 IDE。

此轮组装使用初版 `app-75-2026-12-14_17_01_20.APK`（SHA-256 `ad14c1d452d90a5cd3cc00b1c2c8bdc865f0dd0cc5f12a1a97ab829f54990aec`），入口存在保留字错误，不可交付。Builder 组装会替换该脚本。修正后核对 DEX 与许可内容未变，最终两底包检查见 `corrected.json`。未用修正包重复组装。

| 样本 | SHA-256 |
|---|---|
| `debug-as_is.apk` | `e99373d8511ee3464a81ebf73eeedf5d36660d8c7d77c3897ebea6b7f966652e` |
| `debug-debug.apk` | `578211fea01a8e0d87925393ff5127c433090856177227da266804d853eb4a85` |
| `debug-stripped.apk` | `6c1ef03fe84cf08eb3fac80e20e41ec0c1b55fd84d10b5e867a7ea50f67ba1bd` |
| `standard-as_is.apk` | `dbdae077702e57dfcace348ff30afe10e7083a5f92684b51a61a295d18596e8c` |
| `standard-debug.apk` | `111c2b5cdeca0d237d8455294922d68f6183a198d808337c292b352d2c6407e7` |
| `standard-stripped.apk` | `0aa4e237266c0be33c607d609fc3d3484cb3aaa75a3f53a543a8f6d225cd668b` |

## 2026-12-14 同工程三模式对照

`D:/NeLuaJ-Test/next-integration-1214/`。使用 `-PideStandaloneWorkbench=true`，对照 12 月 13 日普通依赖图，普通 Debug、Standard、Release 配置不变，试验包单独增加 Sora 0.24.7。未构建 Release。工作台首轮和修正包见[设备记录](./HOME_VALIDATION.md#2026-12-14-导入路径与联合构建)，本次对照使用同批 15_28_58 的两份底包。两底包 minSdk 26，版本码 75。

| 构建 | DEX / 类 | SHA-256 |
|---|---|---|
| `app-75-2026-12-14_15_28_58.APK` | 18 / 13146 | `63f5c860de3a3b60cb4ede81bca56e67e52eb51bddea7745cc669d1f089a8e7b` |
| `NeLuaJ-Standard-75-2026-12-14_15_28_58.APK` | 16 / 12901 | `08b142ebddeef45b300fb93212ec51af93e7defdd83313bdb30e1d3de1442f0b` |
| `Builder-2026-12-14_15_49_48-1.3.3.APK` | 未统计 | `5d9db8ec3643c5b39e2a472198a43314654c77633fd946d73bd9a6528c294fdd` |

Builder JVM 测试调用实际 `assembleUnsignedApk`。固定清单样本 `R1_list`（`com.neluaj.qa.list.check`、1.0 / 2、SDK 26 / 33），保留服务，不解 DEX。共享缓存，切模式命中，切底包重新解包。各自产物 DEX 与来源一致，同模式两条路径的工程 Lua 资产摘要相同。原样模式的入口与副本一致，调试与精简输出不同。首次对照后把测试预检工程路径改为相对路径，补 SDK 断言，单独重跑该测试。最终 `pairs-8793748323932241057/` 及 `fix/bases.json`、`fix/isolation.log` 含六份输出和修正工作台的检查结果。两轮 `check_isolation.py --standalone-workbench` 均通过 17 项标记检查，Standard 路径未发现所查 IDE 专属标记。

| 未签名样本 | 字节 | SHA-256 |
|---|---:|---|
| `debug-as_is.apk` | 9764154 | `d591a616be759d75f9df9d5638d4e3f28f5477a5f797327f03bbad6a7c6e202c` |
| `debug-debug.apk` | 9772346 | `1386401243af98f0b2aaf224abb155ed3130266f6c937a361ff54e726450870a` |
| `debug-stripped.apk` | 9768250 | `1bac6455273d5ff888fb07e4dd0032a7bb87417f08cc54f8063954d3f4728c43` |
| `standard-as_is.apk` | 9522215 | `e07645f1311ebf32490d018e5c9c8bc4d2253f22b535ae5c95efe29faf36074e` |
| `standard-debug.apk` | 9530407 | `fabd0ec6c22349e5801fdf1aad837f35abf23a5c707137c01c4871d45d231f94` |
| `standard-stripped.apk` | 9526311 | `339b4e4300625e80036b6d9f810e3df33d9e426da48430609903a5e8cb93a816` |

`.properties` 来自预检输入，签名字段为空。用户打包后仍需对照实际成品摘要、签名回执、安装与独立启动。Standard 继续可选，默认仍用 IDE。

## 2026-12-14 Sora 工作台隔离

### 独立工作台与底包预检

2026-12-14，证据在 `D:/NeLuaJ-Test/p1-sora-popup-1214/`。使用[单开关命令](../../tools/runtime-audit/README.md#sora-工作台试验)离线构建。`check_graphs.py --standalone-workbench` 对照 12 月 13 日的 `ide-isolation-1213/before.json`，Debug、Release、Standard 的依赖边和本地文件哈希不变，工作台相对 Debug 仅增加 Sora 核心 0.24.7。`check_isolation.py --standalone-workbench` 通过 17 项标记检查，工作台要求的 8 项命中、禁止的 9 项夹具标记均未出现，另两包均零命中。21 项检查工具测试通过。见 `workbench.json`、`bases.json`、`graphs.log`、`isolation.log`。

| 本体仓库 APK | 字节 | 类数 / DEX | SHA-256 |
|---|---:|---:|---|
| `app-75-2026-12-14_12_21_38.APK` | 11,749,765 | 13,142 / 18 | `b9e614eeaa547e94610b794b32ef5316c754f36d4ba04e981dfd9cdc5c36fda1` |
| `NeLuaJ-Standard-75-2026-12-14_12_21_38.APK` | 10,366,214 | 12,901 / 16 | `f7970b4605841380e33b0c6a1e6bf2e9647dd98c691a1ab839a37b80927bf3e6` |
| `NeLuaJ-Workbench-75-2026-12-14_12_21_38.APK` | 12,208,636 | 13,814 / 18 | `2423e0c3d71e5786cac0aa26fade968c08cdcda1dffae3d8701d1390471135b2` |

**Builder。** 首包 `Builder-2026-12-14_12_23_31-1.3.3.APK`，SHA-256 `4c7d94313dfd15c3def382ede75f70927c402b94985b285e7a81b456344eadbb`。同批 Standard 作为重建夹具，112 项 JVM 通过，无跳过。Android 14 只读模拟器，安装后核对四包哈希。缺 Standard 时有安装提示，仍能保留显式选择。安装后旧工程副本 LegacyQA 未声明 SDK，预检按 21/29 拒绝低于底包 26 的配置，提示更换底包或调整工程。`init.lua` 哈希未变。NavCheck 26/33 用同一 Standard 进入确认页，显示来源与最低 API。见 `missing-options.xml`、`legacy-preflight.xml`、`nav-preflight.xml`。

首次取样 `recheck.png` 发现安装后重新选择同包名，选项页沿用旧状态。改为关闭选择器时刷新，选项页进入选择器时传递工程 SDK。修复包 `Builder-2026-12-14_12_46_12-1.3.3.APK`，SHA-256 `9bd537714320a2e49b385d52b9ef6408f56329cefa011c0e1e20aae41be85799`。`builder-fix/` 内 9 项相关 JVM 测试通过，新一轮只读模拟器的 `before-install.xml`、`after-install.xml`、`refreshed.xml` 确认缺包到装好后同名选择正确刷新。切回默认已清除偏好键，`restored.xml` 中本体 73 是该模拟器原有版本，仅证明恢复选择。

本轮未制作 Release、未在设备上启动成品打包或签名，不能由预检推断新成品和回执已验收。保留原本体默认和 Standard 自选，继承 DEX 的规则没有改变。

### 报错点提示接入后

[诊断浮窗](./HOME_VALIDATION.md#2026-12-14-sora-报错点提示)沿用 Sora 0.24.7 内置组件。三开关离线构建，`check_graphs.py --sora` 与 12 月 13 日普通图对照通过，`check_isolation.py --sora-workbench` 通过 15 项标记、清单和共享脚本对照。未构建 Release 或重复导出。证据在 `D:/NeLuaJ-Test/p1-sora-tooltip-1214/`。

| 产物 | 字节 | 类数 / DEX |
| --- | ---: | ---: |
| `app-75-2026-12-14_10_47_37.APK`，SHA-256 `cb348c8bbcd6c6e9885cbd5a79593b818ab579a70991cd88605fb7a1a28bbd73` | 11,727,738 | 13,128 / 18 |
| `NeLuaJ-Standard-75-2026-12-14_10_47_37.APK`，SHA-256 `e6a2231d7ae52d1da362847bed897f58631ff375c6cd07674d55a84114a53c11` | 10,366,214 | 12,901 / 16 |
| `NeLuaJ-Sora-Workbench-75-2026-12-14_10_47_37.APK`，SHA-256 `fc79515d2421e644d32f20e5fd2a07552cd3a73d8911fa501278f1834b289994` | 12,159,250 | 13,782 / 19 |

### 词表补全接入后

再次使用下方三开关离线构建。[本轮工作台](./HOME_VALIDATION.md#2026-12-14-sora-词表补全)通过依赖图与 15 项 APK 标记隔离检查。词表索引沿用已有类名数据与 TextWarrior 的内置名称，未增加依赖。普通 Debug、Standard、Release 配置与 12 月 13 日普通图一致。未构建 Release，未重复导出。证据位于 `D:/NeLuaJ-Test/p1-sora-words-1214/`。

| 产物 | 字节 | 类数 / DEX |
| --- | ---: | ---: |
| `app-75-2026-12-14_10_32_10.APK`，SHA-256 `89a38aa37edb407c02b6249649227e4e8512b0c95003f5800438040f943783d7` | 11,727,622 | 13,128 / 18 |
| `NeLuaJ-Standard-75-2026-12-14_10_32_10.APK`，SHA-256 `403a3cd0cd80f43431f4794e57a9317633848cc5115e340fd1c02cfd1946cd3c` | 10,366,218 | 12,901 / 16 |
| `NeLuaJ-Sora-Workbench-75-2026-12-14_10_32_10.APK`，SHA-256 `66828f78a0315d0c9f12ee3d4d18ed5ca6a1c363a84958f394ca596fe3c796a1` | 12,158,270 | 13,781 / 19 |

随后只调整试验工作台的输入连接，单独重建 `NeLuaJ-Sora-Workbench-75-2026-12-14_10_35_29.APK`，SHA-256 `cf76f6e1a6bcae1e30a4e3669e4a5e036c3dc1cf65366c7e5ed575a643a7c37b`。12,158,290 字节，13,781 类、19 DEX。与表中普通 Debug 及 Standard 对照，15 项 APK 隔离标记仍通过。见 `D:/NeLuaJ-Test/p1-sora-ime-1214/workbench.json`。

### 语言功能接入后

[本轮验证](./HOME_VALIDATION.md#2026-12-14-sora-语言功能)与下方首轮使用相同三个开关。离线构建，`check_graphs.py --sora` 对照 12 月 13 日普通依赖图通过。打开 Sora 试验开关时仅额外为 JVM 单测添加控件及其适配源码，普通 Debug、Standard、Release 运行时依赖图保持不变。共享 Kotlin 分析类随 IDE 编译。未构建 Release。

| 产物 | 字节 | 类数 / DEX |
| --- | ---: | ---: |
| `app-75-2026-12-14_10_23_39.APK`，SHA-256 `17e21bbfc0e7534721cc53be925c01a6d343ff201a07a570d08667ac6d8ebc0e` | 11,723,142 | 13,125 / 18 |
| `NeLuaJ-Standard-75-2026-12-14_10_23_39.APK`，SHA-256 `c035f1b2cb3fb06b87e2ff9891b6c8a2a69cdbad532f0ca2cf22b6ce1c466a40` | 10,366,214 | 12,901 / 16 |
| `NeLuaJ-Sora-Workbench-75-2026-12-14_10_23_39.APK`，SHA-256 `b2e6aa965534be712938c16e582a763c7b73076725131b22f94098da7eb47221` | 12,153,118 | 13,777 / 19 |

工作台比同批 Debug 多 429,976 字节。`check_isolation.py --sora-workbench` 通过 15 项标记及共享脚本、清单对照。未复跑导出。证据在 `D:/NeLuaJ-Test/p1-sora-language-1214/` 下的 `graphs.json`、`workbench.json`、`workbench.log`。

### 首轮工作台

离线同批[三开关构建](../../tools/runtime-audit/README.md#sora-工作台试验)。`check_graphs.py --sora` 与 12 月 13 日普通图对照通过，普通 Debug、Standard、Release 配置无漂移，工作台在 Debug 之上仍只添加两层本地夹具和 Sora 核心。Release 未构建。证据位于 `D:/NeLuaJ-Test/p1-sora-workbench-1214/` 的 `graphs.json` 和 `workbench.json`。

| APK | 字节 | 类 / DEX | SHA-256 |
| --- | ---: | ---: | --- |
| `app-75-2026-12-14_10_08_40.APK` | 11,712,858 | 13,116 / 18 | `5a4a89a85300bdc00b01772055612f0cf9e777253c546ae3e9187b353205cc47` |
| `NeLuaJ-Standard-75-2026-12-14_10_08_40.APK` | 10,366,218 | 12,901 / 16 | `1eb6f3ddb1c476d42e7924dd516ba413c30c9f71c65cdaef8fc12094c4677d33` |
| `NeLuaJ-Sora-Workbench-75-2026-12-14_10_08_40.APK` | 12,135,262 | 13,754 / 19 | `4b6dbdcd0bceb03106020c57defe2f8173b8bd49c63d4783deb1fcf4045249b0` |

`check_isolation.py --sora-workbench` 通过。仅工作台试验包命中 15 项标记。7 份入口与编辑器共享脚本和普通 Debug 逐字节一致，无私有样本脚本。按应用 ID 对齐私有权限和 Provider authority 后，清单权限、已定义权限、组件与查询包名对照通过。试验包比普通 Debug 多 422,404 字节，包含夹具和工作台接入代码。未以试验包作底包，未重复跑 Builder 导出。见[设备验证](./HOME_VALIDATION.md#2026-12-14-sora-工作台试验)。

## 2026-12-14 Sora 依赖隔离

本次两项开关同时启用，命令见[工具说明](../../tools/runtime-audit/README.md#sora-核心试验)。试验使用 [editor 0.24.7](https://repo.maven.apache.org/maven2/io/github/rosemoe/editor/0.24.7/) 的核心 AAR，SHA-256 `cdfdacdb3ac8605b190768d93f504935400c9aa37b773dc6f6c840311faf2b4c`，对应源码包 `bed28a8d9bb171fb0f2bdea97e4ab2308628d01a56f8e65f4a0f014619d280a1`。[许可与分发待办](./IDE_DEPENDENCIES.md#sora-核心试验)仍保留。

- `checkIdeProbeAarMetadata` 通过。`check_graphs.py --sora` 与 12 月 13 日普通图逐项比较，Debug、Standard 和 Release 仍为 44 个直接依赖、119 个选中节点，另有 3 个本地 JAR 的哈希不变。Release 仅查配置。
- ideProbe 为 46 个直接依赖、122 个选中节点，仅增加本地 direct、leaf 和 Sora 核心。核心复用 annotation 1.11.0、collection 1.7.0 和 kotlin-stdlib 2.5.0。工作台与试验包的依赖分开。试验 APK 内入口、两个试验脚本、两个许可及来源文件、EditorAdapter 和 EditorSession 均与构建时源码逐字节一致。
- 本地证据目录为 `D:/NeLuaJ-Test/p1-sora-1214`，含 `after.json`、构建日志和试验 APK。控件行为另见[编辑器记录](./HOME_VALIDATION.md#2026-12-14-sora-核心试验)。

| 包 | 字节 | SHA-256 |
| --- | ---: | --- |
| `app-75-2026-12-14_09_32_13.APK` | 11,710,930 | `403e46182ef1cbff07fb819fbe0c6e81617a9ee7786aef4e0813be79db984952` |
| `NeLuaJ-Standard-75-2026-12-14_09_32_14.APK` | 10,365,978 | `cc11c672511946042eb93e1e7f81ce40f01f99b22c3f295f49aeee5ce52c8149` |
| `NeLuaJ-Sora-Probe-75-2026-12-14_09_24_52.APK` | 11,017,552 | `4bf31913e58f7cb983d41f506f72a5b51203cd990d7c8aefc24f3d3d8a10146b` |

| 预编译空工程成品 | 字节 | SHA-256 |
| --- | ---: | --- |
| 默认 IDE | 9,821,192 | `7608602ff1a38683e54538f51e8a10ada4aa4f81cf7d78e53cb8e9f0e5160e00` |
| 自选 Standard | 9,616,196 | `25a9c1a70ab68103d08ca8235309d78a74f2febcdbec2b3f8e2ad0421a325eb3` |

- Android 14 只读 NeLuaJ_UI，复用归档 Builder 1.3.3（14），SHA-256 `e38433bd0325a9e9609de3f30ed94e4f161fded9bb917dbb652897e787c63d79`。仅对 `R1_empty` 开启预编译，使用模拟器内同一临时测试证书。核对安装包、确认页、回执的底包和输出哈希。卸载 IDE、试验包、Standard、Builder 后依次安装两个成品，均进入 LuaActivity，保留 `debug/`、`standard/` 的回执和页面。
- `check_isolation.py --sora` 检查五个 APK。仅试验包命中 16 个标记（13,751 类、19 个 DEX），普通 Debug（13,115 类、18 个 DEX）、Standard（12,900 类、16 个 DEX）与两条导出均无命中。两成品与各自底包的 DEX 和 OkHttp 公共后缀表一致，见 `paired.json`。没有把 Sora 试验包选作底包，未覆盖其他模板、源码模式或 Release 包。

试验包比 12 月 13 日夹具版多 424,925 字节，包含控件、适配代码、脚本和其他源码变化。两包同为试验入口，不据此推算完整 IDE 切换控件的净开销。

随后只修复了 [LuaEditor 左右键选区](./HOME_VALIDATION.md#2026-12-14-左右方向键与代理对)。09:50:01 三包的 SHA-256 见该节。Debug 为 11,711,190 字节、13,116 类，Standard 为 10,366,218 字节、12,901 类，试验包为 11,017,808 字节、13,752 类。三包各增加一个边界处理类，DEX 数量不变。`keys/fixed.json` 的 16 个标记检查通过。没有重复导出。

后续按 [IDE 依赖隔离计划](./IDE_DEPENDENCIES.md#第一批工作)复核新增第三方库的归属。已有 Standard 取样仅覆盖当时的包和检查项。新增库要分别核对依赖图、底包和两条导出路径，沿用下方能力矩阵记录结果。

## 2026-12-13 IDE 依赖隔离

**构建条件。** 本体 75 的同一工作区，编译平台 37.2，离线串行构建。先在改动构建脚本前留存 `before.json`，再开启 `-PideIsolationProbe=true` 留存 `after.json`，并在同一条 Gradle 命令中构建三包。命令见[检查工具](../../tools/runtime-audit/README.md#ide-依赖隔离)。证据目录为 `D:/NeLuaJ-Test/ide-isolation-1213/`。

| 运行时配置 | 直接依赖 | 选中组件总数（含直接） | 另计本地文件 | 与基线对照 |
|---|---:|---:|---:|---|
| Debug、Release、Standard 各自 | 44 | 119 | 3 | 三者各自选中版本、依赖边及本地文件哈希不变。Release 只解析配置 |
| ideProbe | 45 | 121 | 3 | 相对 Debug 只增加 `:app → :probe-direct → :probe-leaf` |

本地文件为 `libs/IconDrawable.jar`、`libs/textfield.jar`、`build/filtered-libs/luajpp_nocglib_without_luajava.jar`。图中保留 NanoHTTPD 等既有依赖，未按调用次数移除公共库。已有兼容性风险和待核实项仍按[能力矩阵](#依赖与公开能力矩阵)处理。

| 底包或试验包 | 字节 | DEX / 类 | SHA-256 |
|---|---:|---:|---|
| `app-75-2026-12-13_23_22_19.APK` | 11,708,276 | 18 / 13,110 | `561840a4dbc0b0b9c413bd037cfe419057b44157ef2f006d794d6eb2e6c9a7ad` |
| `NeLuaJ-Standard-75-2026-12-13_23_22_19.APK` | 10,364,886 | 16 / 12,895 | `211d0e3263f875e1707142314eee14b2e74e0a33e6a14a41001e663872be0da7` |
| `NeLuaJ-IDE-Probe-75-2026-12-13_23_22_19.APK` | 10,592,627 | 19 / 13,117 | `3980f7189a708ab98dd70cb2fe57bf2f3a4edc1b251b14f5d6d76b8f02955c13` |

Android 14 只读 AVD 上三包同时安装，设备端 APK 哈希与上表一致，两个 Provider 的 authority 均随各自包名变化。`run-as pwd` 显示三个不同的私有目录，未验证共享存储隔离。独立的 `.ideprobe` 显示包名和 `direct / leaf`，解压后的两份文本资产内容正确。该包不携带工作台脚本，不能据三包大小推算真实编辑器库的增量。

**成品条件。** 使用留存测试 Builder `Builder-2026-12-12_19_22_06-1.3.3.APK`，SHA-256 `e38433bd0325a9e9609de3f30ed94e4f161fded9bb917dbb652897e787c63d79`。同次临时安装生成测试证书 `4EF446E818C8DD653E71A4D79FC9FD162AA0F2A659297D73F5DDD3CD0E4F4AC2`。普通打包、不拆 DEX、预编译 Lua，V1/V2/V3。每个工程只复制一次，先默认本体，再手选 Standard。样本取自 `D:/NeLuaJ-Test/r1-matrix/projects/`，新旧清单同包名，版本码分别为 2 和 1。旧版是留存模板工程，真实用户旧工程仍待验证。

| 所选底包 | 样本 | 成品字节 | 成品 SHA-256 |
|---|---|---:|---|
| 本体 | empty | 9,821,192 | `0453b73fc2f1f2433e8094eb4e42ecd168978abcbfb893842417b54fef8bc20e` |
| 本体 | list | 9,829,804 | `51d3f39aaf2c6267ecfca0548ca0694152ab15194fe46ccf6bbdccf54f860269` |
| 本体 | oldlist | 9,829,804 | `4167157b8c78c6132be0a9b44b0a8b8bcb219890ec9044978a3d3c412d4e6375` |
| Standard | empty | 9,612,100 | `59fbfc6d785152834944c72a09bc03b7a30866cc9c4c906368ca45d8cae4d8b4` |
| Standard | list | 9,624,808 | `dcbad2335795ecc984279a3cf5fb8cc3ed365406f11840efe7e580d14bc7890f` |
| Standard | oldlist | 9,624,808 | `0be6c6f1bc0a99b6f169d9724743b0bacf46a01768583475a1ddc9d2d692371e` |
| 试验包（反向对照） | empty | 9,821,251 | `c54e64c658b771a3a41af2c9520dc7820896ebbe2dd725a945534fbd4934f04e` |

**实测结果。** 每份回执的底包包名、底包及成品 SHA-256、测试证书、预编译选项均与实物或测试配置匹配。先卸载本体、Standard、试验包和 Builder，随后七份成品逐个安装、启动、卸载。空工程进入 `LuaActivity` 且无错误文本，新旧清单出现任务输入控件。仅验证启动，未重复执行 [R1](#r1-扩展验收) 的持久化和覆盖升级用例。

- 七份成品均通过桌面 `apksigner verify --min-sdk-version 23 --print-certs --verbose` 的 V1/V2/V3 检查，证书摘要与回执一致。指定 23 仅为同时检查 V1，实物最低 SDK 仍为 26，未据此推断低版本可运行。
- [八个标记](../../tools/runtime-audit/isolation_rules.json)在试验包全部命中。普通本体、Standard 及两者的六份成品均为零命中。七份成品的逐 DEX 哈希、类数及 OkHttp 后缀表与各自底包相同。
- **手选试验包会带入依赖。** 空工程保留全部 19 个 DEX，包含入口、直接库、传递库和对应包名，也保留两个资源键。两份测试资产被工程资产替换。只看资产或关闭编辑器界面都无法证明库已移除。真实候选库先留在独立变体，默认底包继续用普通本体。
- 十份 APK 均无原生库。本体、Standard、试验包的 `res/` 条目数依次为 1,037、1,036、1,037，各自导出后数量不变。三包 `resources.arsc` 依次为 838,040、837,216、838,252 字节，各自成品为 838,096、837,272、838,308 字节。组件数依次由 12、11、12 变为 9、8、9，权限请求数由 25、1、25 变为 1、1、1。成品仅请求自身的 `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`。空工程含 5 项资产，两种清单各 11 项，含后缀表。
- 证据目录的 `paired.json` 保存十份 APK 的盘点和本轮规则，`exports.log`、`control.log`、各子目录的 `.properties` 和 `*-run.xml` 分别保存回执校验及启动证据。Builder 使用上次已测 Debug，并未重建或验证后续 Builder 源码。尚未验证真实候选库、Release 实物、CI 与 API 26，未变更默认底包。

## R0 盘点

2026-12-12。承接[路线图](./LEGACY_ROADMAP.md#r0运行时边界与产物基线)。[盘点器及复测命令](../../tools/runtime-audit/README.md)只读取已有 APK。报告中的「必需」指沿用现有宿主并保持公开行为；「候选」需要用工程和设备验证，不能作为类删除清单。

**R0 结论：建议试独立 Standard。** 四份默认成品都继承了底包全部 18 个 DEX、13,055 个类定义，以及 Agent 保活服务的清单注册和通知资源。工程资产已替换、平台权限也按工程重写。第一批试验应从底包源头隔离 IDE 原生代码、清单和资源，继续使用 Builder 的普通保留 DEX 路径。四份 APK 均在卸载 IDE 和 Builder 后独立启动。

## 两套输入

两仓 `main` 分别为 `f5f5186` / `4b6e77e`，均只有 `:app`。起点暂存区均为空，本体 62 个已跟踪文件修改及未跟踪路线图、Builder 7 个文件修改。已复核[正式包](./AGENT_REFACTORING_MASTER.md#本地-apk)、[14:53 Debug 对](./HOME_VALIDATION.md#2026-12-12-本地回归)及历史 demo1 的 SHA-256。历史包只验读取器。

1. **实际底包**：本体 `app-75-2026-12-12_14_53_13.APK`，SHA-256 `9628c210b5436000d60b1617bd4f4453b26a790868346d301bb41d9b8b6430c4`。Builder `Builder-2026-12-12_14_53_20-1.3.3.APK`（14），`092609ef6aae1b8f614eb9b192c1f1ba6c19b6b0620b8588dcb459b8d7022b34`。本体 `assets/templates/`、`assets/mods/project/templates/`、`assets/mods/utils/ProjectTheme.lua` 共 98 个 APK 文件与工作区逐字节一致，按工具说明的树哈希（含 `assets/`）为 `27d46ce149332b4623cf6ecf8031f43d3209456425982c6cd26fd5d9dc0da446`。
2. **当前声明和解析**：18:15 后的两仓版本目录已变。用包含未提交改动的构建输入副本、JDK 17、各自 wrapper，串行跑 `:app:dependencies --configuration debugRuntimeClasspath` 和 `:app:assembleDebug`。初次离线缺 Builder `kotlin-parcelize-runtime:2.5.0`，联网解析成功。两仓随后均在 `:app:checkDebugAarMetadata` 失败：`coil-gif`、`coil-android`、`coil-svg-android`、`coil-core-android` 3.7.0 要求编译 API ≥37.1，本体还多 `coil-network-okhttp-android`、`coil-network-core-android`，项目均为 37.0。故没有把新版本归入 14:53 APK。证据 `D:/NeLuaJ-Test/r0-1212/NeLuaJ+-build.log`、`NeLuaJ+Builder-build.log`。**R1 前先恢复可构建的同条件对照组**：单独确认兼容的 Coil 版本或两仓编译 SDK 小版本及 CI 镜像；保持 min/target 与用户工程配置独立。R0 保留两仓现有配置。

## 同条件实测

证据目录 `D:/NeLuaJ-Test/r0-1212/`：`report.json`、`projects/`、四个 `<id>.apk` 与 `<id>.properties`、`device.ps1`、`device.log`、复核页、回执、运行结果与 `cold-logs.xml` / `warm-logs.xml`。盘点器用历史 demo1 连扫两次，结果相同、输入 SHA 未变，复现 18 DEX / 13,040 定义 / AI 48 / MCP 107 / assets 4。另验 `java.lang.Object` 引用未计为定义，缺文件、非 ZIP、损坏的第二个 DEX、缺失与未知字段均通过。不能把整个 `android.app` 包排除，样本确有该包下的定义。

**复测条件**：Android 14 只读 `NeLuaJ_UI`，x86_64、2 核 / 2048 MiB、1080×2340 / 420 dpi、SwiftShader、构建 `UE1A.230829.036.A1/11228894`。新装上述 Debug 对，用 [samples.lua](../../tools/runtime-audit/samples.lua) 和合成旧式夹具，逐个放入 `/sdcard/LuaJ/Projects/R0_<id>`。包名 `com.neluaj.qa.r0.<id>`，版本 1.0 (1)，min/target 26/33、debug、默认主题、空权限。Builder 每次重启进程选择同一已安装本体，沿用初始选项：Lua 预编译、普通不拆 DEX、保留图标与 DEX 缓存选项、保留 Lua 服务，关闭壁纸／无障碍／通知监听。四份回执的底包及输出 SHA-256 均与实物相符，V1/V2/V3，测试证书 SHA-256 `7e696262e047b6b9c76c8275e7bb9aa27b4cb192dab3399c6ab015cf9574c16c`。

| 顺序 | APK 字节 | assets 个数，压缩 / 原始字节 | 确认 → 安装按钮 | 卸载两端后逐个安装，从 SplashWelcome 启动 |
|---|---:|---:|---:|---|
| empty | 9,731,002 | 4，1,145 / 1,528 | 20.75 s | 通过，前台 LuaActivity 空布局，未出现错误文字 |
| list | 9,743,710 | 10，11,740 / 17,781 | 15.08 s | 通过，新建并勾选 R0Task，强停重启后仍勾选 |
| file_transfer | 9,743,716 | 10，11,573 / 18,714 | 14.59 s | 通过，打开系统选择器、取消回调、加载样例、系统另存，收到保存成功；未读回文件比字节 |
| legacy | 9,730,868 | 2，741 / 947 | 14.96 s | 通过，内联 loadlayout 输出 `NavController + LottieAnimationView`，两个实例均创建成功；未测图导航或动画播放 |

第一项新装冷缓存，后续三项保留普通解码缓存且键相同，未展开日志确认逐项命中。计时始于复核页点确认，止于自动化观察到结果，含 UI 采样，不含预检、安装和启动。**拆 DEX 单测**：随后用同一个 empty 仅打开类选择，跳过注释和调试信息；独立键首次到选择器 **186.49 s**（解码 178.756 s、写缓存 3.893 s），返回等待、重启 Builder 后再次到选择器 **7.99 s**（日志确认恢复 4.468 s）。两次都返回等待，未重建或导出。各一次，不能跨工程或与[此前 demo1](./HOME_VALIDATION.md#2026-12-12-本地回归)推断回归。

| 样本 | 工程树 SHA-256（相对路径，算法见工具） | 输出 SHA-256 |
|---|---|---|
| empty | `e1ca1c9cafef3723c6eca053e045f71e85dcf36b0a569e20cf2e9bcb99040ba1` | `676588abc92783599a3e14a6b246a4375c14b32a5d31d6bb235f82f9b0aad0f2` |
| list | `bc1196738195cb89c99e20818bf3bafa3c9e9318d1ec216a07d38e39d9be3318` | `2462e423a69865751141c76274ccff74de55ff144e24aaab05114255bb92ac16` |
| file_transfer | `3aa08925060591571b690f08eb9cae3ab5f58bfe936e8cb359839201b04303aa` | `1665938ae17b813604fb66ce1a10d6ff65520c84dc649a32ac276cf2122929d8` |
| legacy | `09a00aeb4b3a2faeb1b701c4ebe712f23df911edaca39f2add99bb5aaa8effc5` | `e393437c8fe19f93c4d0286ef17a4ac1f39afd57659eacb9e60ced41b3e429f7` |

### 底包与成品逐层比对

ZIP 非目录条目，单位字节，双数为压缩 / 原始。Builder 自身作为工具对照，不参与底包差值计算。

| 项 | 本体 Debug | empty | Builder Debug |
|---|---:|---:|---:|
| APK | 11,652,875 | 9,731,002 | 15,442,114 |
| DEX 个数 / 类定义 | 18 / 13,055 | 18 / 13,055 | 18 / 17,779 |
| DEX 字节 | 9,008,812 / 22,004,284 | 8,151,700 / 22,004,284 | 10,847,976 / 26,806,416 |
| resources.arsc | 838,040 / 838,040 | 838,096 / 838,096 | 1,533,792 / 1,533,792 |
| res/ | 414,868 / 827,397 | 413,022 / 821,669 | 440,222 / 861,777 |
| assets/ | 1,111,202 / 3,137,672 | 1,145 / 1,528 | 0 / 0 |
| AndroidManifest.xml | 3,763 / 16,112 | 2,635 / 9,668 | 2,176 / 7,896 |
| lib/ 下 .so | 0 | 0 | 0 |

- **代码**：四份成品逐 DEX 的文件名与解压 SHA-256 全等于本体。压缩字节少了 857,112，实际移除的 DEX 类数为零。`AiHttpClient` / `AgentKeepAliveService` 在 `classes4.dex`，`McpServerHost` / `FileMutationEngine` 在 `classes3.dex`，`McpHttpClient` 在 `classes8.dex`，`NanoHTTPD` 在 `classes18.dex`。四组 APK 的资产路径分别与各自工程文件集合相同，预编译后不要求 Lua 内容哈希相同。
- **资源**：`res/` 保留全部 1,037 条路径，相对底包 862 条内容哈希变化；四份成品的 `res/` 树哈希相同。各自 `resources.arsc` 哈希不同，包含 `agent_keepalive_title` 键；资源重编码不能按变化条数推算删除量。还有 ZIP 开销、签名块及 `META-INF` 等条目。
- **清单**：四份成品在盘点字段中除包名派生值外一致，仍为 `LuaApplication`、`SplashWelcome`、26/33、debug、两项能力声明 `1`。组件 12 → 9：移除壁纸、无障碍、通知监听服务；保留 3 个 Activity、`LuaService`、`AgentKeepAliveService`（不导出）、`LuaSandboxService`（`:lua_sandbox`）、两个 Provider 及 `ProfileInstallReceiver`。Provider 前缀改为工程包名，后缀 `.fileprovider`、`.androidx-startup`。`queries` 仍列 Builder。
- **权限**：请求 25 → 1。24 个 `android.permission.*` 请求全部移除（包括 INTERNET、存储和前台服务），只剩重命名后的 `<工程包名>.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` 定义与请求。注册服务不证明它已执行或具备启动所需权限。Builder 自己是 26/37、4 个组件、5 项请求、两项运行时标记均缺省。

## 从安装到第一行 Lua

1. Builder `BuildInputs.kt` 的 `readInstalledBase` / `freezeBaseApk` 要求可见且已安装的单 APK；复制前后校验身份、文件信息和 split，读归档元数据。`snapshotProject` 冻结工程，`prepareInitConfig`、`prepareLua` 根据能力检查配置、源码及已有字节码。`com.nekolaska.luajpp.try_loop_transfer=1` 和 `com.nekolaska.luajpp.init_return_table=1` 分别关联跨 try 跳转及返回表／未预编译 BOM。元数据只证明声明，行为须单独验。
2. `Editor.decode` 按底包路径、大小、SHA、`deDex` 及拆解选项分缓存；`DecodedApkResources` 按底包包名选中资源包，改标签、图标和包名。`BuildManifest` 写工程身份、SDK、debug、权限、服务和 Provider；`Editor.clearAssets` 清底包资产（按选项留 `dexopt`），再复制工程。`BuildPipeline` 仅在 `deDex` 开启并有 Smali 时等待选择；普通重建检查 DEX 名、长度和 CRC。随后读回清单、签名、验签、导出与回执沿用原链路。
3. 成品启动：[LuaApplication](../../legacy/app/src/main/java/com/androlua/LuaApplication.kt) 初始化，`SplashWelcome` 按版本与更新时间将 assets 解到私有目录，转 `LuaActivity`。`LuaDexLoader.loadLibs`、`JsePlatform.standardGlobals`、`initENV` 与 `ProjectInitRuntime` 负责工程加载和配置，发布类加载器、注入布局、任务、文件、网络、SAF、资源与 R，执行 `main.lua` 和 `onCreate`。未设置页面时还有日志视图。详见 [LuaActivity](./LuaActivity.md)、[运行时](./LuaJRuntime.md)。

## 依赖与公开能力矩阵

源码路径相对本体 `legacy/app/src/main/`，Builder 路径相对相邻仓库。直接依赖看两仓 `legacy/app/build.gradle.kts` 的 `implementation` 和本地 `fileTree`；传递依赖由解析树核对。脚本可按类名动态访问；表中列举调用点与反例，不能靠静态搜索判定移除安全性。

在 D 盘另取两仓 HEAD 构建脚本、版本目录及 wrapper，串行离线重放 `:app:dependencies --configuration debugRuntimeClasspath`，输出 `NeLuaJ+-baseline.txt` / `NeLuaJ+Builder-baseline.txt`，根级条目 44 / 22，无 FAILED。用作 14:53 的**参考解析图**，不是该次出包时锁定的完整依赖证明。下列类数按包前缀含子包，不能相加估算可节省字节。

| 声明与解析证据 | 实物定义：本体及四份输出 / Builder |
|---|---|
| Kotlin stdlib 2.4.21 → 当前 2.5.0；两图传递 coroutines-android 1.10.2、profileinstaller 1.4.1；Okio JVM 3.18.1 → 3.18.2 | `kotlinx.coroutines` 885 / 885，`okio` 128 / 128；两端都有 ProfileInstallReceiver |
| Material 1.14.0、AppCompat 1.8.0；本体直接 Navigation 2.10.2、Lottie 6.7.1 | Material 1,432 / 1,422，Navigation 357 / 0，Lottie 338 / 0；`androidx.navigationevent` 另有 32 / 32 |
| Coil 3.6.3 → 当前 3.7.0；本体参考图中网络扩展请求 OkHttp 4.12.0，选中直接声明的 5.5.1。Builder 有 OkHttp 和网络扩展别名，未引入 | `coil3` 477 / 395，`okhttp3` 446 / 0 |
| 本体直接 NanoHTTPD 2.3.1、Zip4j 2.11.6 → 当前 2.12.0；本体源码 AI、MCP、home、io | `fi.iki.elonen` 28 / 0，Zip4j 118 / 0，AI 48 / 0，MCP 114 / 0，home 16 / 0，io 39 / 0 |
| 本地 JAR、补丁和源码独立核验，Gradle 模块树不能覆盖这些输入 | `org.luaj` 431 / 368，`com.androlua` 326 / 40，`vinx` 4 / 0，`com.reandroid` 0 / 1,905，`org.jf` 0 / 1,256，`com.android.apksig` 0 / 310，`com.beust.jcommander` 0 / 53 |

| 归属 / 能力 | 来源、使用方与可见入口 | 清单、资源或代码证据 | 拿掉的影响与复测 |
|---|---|---|---|
| 运行必需 · LuaJ++ 与桥接 | 本地 `luajpp_nocglib.jar` → `patchLuajppRuntime` → `filteredLuajppJar`；12 个接管类族含字符串、JSE、IO、Java 转换；Lua `luajava`、`require`、动态库 | `runtimeTakeoverClasses`、`gradle/runtime-patch/`、两项 ABI 标记；ASM 是构建工具 | 缺类、重载或字节码语义漂移。跑 `verifyRuntimeTakeover`、UTF-8、代理、旧字节码、try、返回表及 BOM，保留旧二进制退路 |
| 运行必需 · Android 宿主 | 源码与历史 JAR，直接 Activity/AppCompat/Core/Fragment/Lifecycle/Preference/Startup，Kotlin 标准库、传递协程；`activity`、`service`、`task`、`xTask` | Application、Splash、Activity/X、LuaService、Startup、FileProvider；`LuaApplication` 与 `LuaActivityStorage` 用 Preference，`LuaActivityFiles` 用 `${packageName}.fileprovider` | 缺入口、偏好或 URI 交接失败。冷启动、重启、更新、子页、服务和分享；保留可选服务开关与 xml 配置 |
| 运行必需 · 布局与主题 | 直接 Material、RecyclerView、Constraint/Coordinator/Drawer、Core、CustomView 等；`res`、`loadlayout`、`setContentView`、`R` | `ProjectInitRuntime` 反射 `R.style`，`LuaActivity` 导入 `github.znzsofficial.neluaj.R`；`LuaActivityUI` 用 `log_list`、`toast_layout`；`WelcomeTheme`、`drawable/icon`、welcome 占位资源 | 缺主题或日志页崩溃。测 empty、list、错误页、深浅色、动态图标与自定义 welcome；先保留资源命名空间和主题全集 |
| 运行必需 · 存储、网络、图片 | 直接 Zip4j、OkHttp、Coil 核心/GIF/SVG/网络、传递 Okio；`file`、`okhttp`、`okHttp`、`saf`、`res` | `LuaFileUtil` 同时用于启动和文件功能；`LuaApplication.newImageLoader`、`ResourceFiles`、`LayoutSrcLoader`、`org/luaj/android/saf.kt`。联网按工程声明 INTERNET | 整包去掉 `io` 或网络栈会破坏宿主。测归档、网络、图片、`pickDocument(mimeType, callback)` 及 `createDocument(fileName, mimeType, callback)`；SAF 不能只查 ABI 标记 |
| IDE 专用候选 · Agent | 源码 `com.nekolaska.ai`；`mods/agent/AgentChat.lua`、`AgentTurn.lua`、`Markdown.lua` 按名调用 | `AgentKeepAliveService`、`agent_keepalive_*`、dataSync；OkHttp 与宿主共享 | 去掉后 IDE 的模型请求、渲染、后台保活或直调该类的工程失效。仅试验底包隔离整组；检查组件、资源和类同步退出，IDE 仍能对话与取消 |
| IDE 专用候选 · MCP | 源码 `com.nekolaska.mcp`、直接 NanoHTTPD；`MCPClient.lua`、`mods/mcp/ServerUi.lua`、`EditorBridge.lua` | `McpServerHost.kt` 引用 `fi.iki.elonen`，客户端复用 OkHttp；无需独立 launcher | 去掉破坏 IDE 的入站／出站与直接用 NanoHTTPD 的工程。先隔离 MCP 代码，NanoHTTPD 独立验证后再决定；测 IDE 握手与老工程绑定 |
| 待确认 · 工作台和写入引擎 | 源码 `home`、`ProjectInitEditor`、`FileMutationEngine`；`mods/files`、编辑器与 MCP 共用 | `com/nekolaska/layout/LayoutStringSource.kt` 也用 `inspect`、`decodeUtf8`；`ProjectInitRuntime` 与配置编辑不同职责 | 按包删除会损坏字符串定位／共享写入或动态使用。先分清工具与宿主引用，复测预览、定位、配置、冲突和恢复；首轮保留混用部分 |
| 可选扩展候选 · Navigation 与 Lottie | 直接 Navigation common/fragment/runtime/ui、Lottie；`luajava.bindClass` 动态构造 | `activities/resource/ResourceBrowserActivity.lua` 列出两组 R；见 [旧式夹具](../../tools/runtime-audit/R0_legacy/main.lua) | 旧工程找不到类或资源。Standard 首版保留；用显式构造和后续导航、动画资源工程验，不能用普通双页模板代替 |
| 可选扩展候选 · 其他 UI | 直接 ViewPager/2、SwipeRefresh、动画、fastscroll、折叠副标题；`LuaPagerAdapter`、`LuaFragmentAdapter`、`AnimateRecyclerHolder`、`PopupRecyclerAdapter` | `LayoutSchema`、资源浏览器和 `FileBrowserView.lua`；部分适配器跨 IDE 和脚本 | 适配器缺父类或布局加载失败。保留整组至翻页、刷新、动画与列表老工程覆盖 |
| 待确认 · 其余 AndroidX 和历史控件 | 直接 draganddrop、dynamicanimation、gridlayout、palette、documentfile、window、emoji2、transition、annotation、collection；本地 `IconDrawable.jar`、`textfield.jar` | 资源浏览器、`LayoutSchema`、`ProjectSettingsActivity.lua`，部分为底层传递依赖；`vinx.*` 可直接绑定 | 删直接依赖后可能仍传递引入，或丢失类、主题资源。逐项核对解析树、DEX、R 和旧布局，默认保留 |
| Builder 工具 · 重建和签名 | APKEditor 源码、本地 ARSCLib、JCommand、smali、apksig；`Editor`、`BuildPipeline`、`MySigner`，无用户 Lua 入口 | Builder 自身的打包页、验证与输出；直接 ViewBinding、Material、AndroidX、Coil、fastscroll 支撑工具 UI | 缺失会损坏解码、签名或工具 UI。测真实底包普通重建、选类、验签与导出；不作为用户底包依赖 |
| Builder 工具 · Lua 编译器 | 本地 `luajpp.jar` + `luajpp-try-transfer.jar`，`mergeLuajppCompiler` 覆盖 `Lua`、`LuaClosure`、`LexState`、`FuncState`；桌面测试另用 `tests/libs/luajpp.jar` | `BuildInputs` 对照底包元数据，工具 JAR 不直接复制给工程 | 预编译与宿主不匹配。源码／字节码双测 + 缺能力拒绝；保留 overlay 和两份原始哈希 |

## Standard 最小试验与回退

1. **起点**：解决编译阻塞后，同一次快照产出兼容底包和独立 applicationId 的单 APK，复用现有宿主、桥接补丁、R 命名空间和公共资源。新底包需有 MAIN/LAUNCHER、能在 Builder 查询范围内被发现，安装后用现有自选入口。先验证包名与固定 `R`、资源包名、Provider 及 capability 的关系，保留基本启动脚本，避免本体工作台随包初始化。具体模块数量、另建仓与档位均待定。
2. **第一批**：仅在试验产物隔离 AI、MCP 与工作台入口。核对服务、`ic_agent_notify`、多语言 `agent_keepalive_*`、对 Builder 的专用查询与 DEX 同步处理；先查共享资源和脚本按名引用，保留公共 OkHttp、文件、布局、主题、服务和扩展类。验收新底包**及其空成品**中 AI、MCP 包定义为 0、无保活服务和专用通知资源；兼容底包仍可提供对应能力。工具若被旧工程直接调用，回到兼容底包。NanoHTTPD、编辑器组件及文件事务代码各自另验，不能整包排除 `com.nekolaska` 或 `com.androlua`。
3. **对照与退回**：同设备、同 Builder、同构建类型和签名、同工程树、同选项；各自清缓存后测冷，再同键测热，分别记录预检、普通导出、拆解／缓存／到选择器、独立首启、内存峰值，重复多次报告分布和实际 APK 字节。先复验上述四样本，随后覆盖 11 模板适用组合、真实旧工程、源码和字节码、API 26、缺能力拒绝、图标与 welcome、签名更新、分享及物理设备。独立运行、公开能力、资源、签名或更新任一失败，即用原本体重新预检并以原工程身份和证书重建；默认入口不切换，已安装应用更新遵守版本码规则。
4. **仍待取证**：本体和测试 JAR 与[二进制清单](../../legacy/app/libs/README.md)哈希一致，Builder 编译器基线和 overlay 与 `mergeLuajppCompiler` 固定值一致。准确上游、源码、授权及可复现构建仍缺；冷拆日志自报 APKEditor 1.4.9、ARSCLib 1.3.9，而文件名为 `ARSCLib-1.4.0.jar`（SHA-256 `828d7f64ce61c9e67d2f627c3e47c5ec36a9539862f906c0c3af9cd835e04f82`），须独立追溯。手工旧式夹具不能覆盖实际存量项目。低于底包下界的 SDK（旧配置缺省 21/29）、真机与真实分享目标、1.3.1 同条件性能对照沿用项目待办。

## R1：Standard 试验

2026-12-12。两仓改用 SDK Platform 37.2（本机 revision 2），保留原 min/target、版本目录和 wrapper。当前 Kotlin 2.5.0、Coil 3.7.0、本体 Zip4j 2.12.0。两仓依赖图、Debug 构建与 JVM 测试通过（339 + 102，零跳过）。Builder 的真实重建测试使用 18:52 的 37.2 本体，测试夹具要求含 Agent 服务，因此 Standard 另做 APK 门禁和设备验证。IDE Release 已检查清单、资源和资产合并。远程 CI 未执行。

**复测入口**：[构建与自选底包](./BUILDING.md#standard-试验底包) · [APK 门禁](../../tools/runtime-audit/check_standard.py)。证据 `D:/NeLuaJ-Test/r1-372/`。`bases.json` 中 `before` 是引入新变体前的 18:52 本体；`debug`、`standard` 是 19:01 同次 Gradle 调用、同版本 `75_20261212_1901`、同 Debug 签名设置的两个 APK。本体拆分前后逐 DEX 哈希、资源树、资源表、组件集合和权限请求一致。

| APK | 字节 | SHA-256 |
|---|---:|---|
| `app-75-2026-12-12_19_01_55.APK` | 11,667,175 | `ad2faf52c6e23ca0d91759994d8de04fe1ef9861d94c2427b646c26d6febd3e8` |
| `NeLuaJ-Standard-75-2026-12-12_19_01_55.APK` | 10,364,726 | `470f4d82fcb93b2650be3bd23d08f0865d5d71cf528f72ab0da6d98bf01ac7da` |
| `Builder-2026-12-12_18_53_58-1.3.3.APK` | 15,460,222 | `1f9dda4877322ff7df6855d490da926d0750043c966029344579a0a4e4551853` |

**底包差异**：18 → 16 DEX，13,088 → 12,894 类，DEX 原始字节 22,044,708 → 21,639,176。精确包统计的减少全部来自 `com.nekolaska` 下 `ai` 48、`agent` 16、`mcp` 114、`home` 16。两端均含 LuaJ++、主题、文件事务、SAF、Navigation、Lottie、NanoHTTPD 和网络／图片栈。IDE 的 329 个资产换成两个 Lua 启动文件及依赖带入的 `PublicSuffixDatabase.list`。Standard 的安装包标识为 `github.znzsofficial.neluaj.standard`，启动时只显示包名；无 Builder 查询、Agent 服务和通知资源；清单只请求按包名生成的动态接收器权限。两端都保留两项 ABI 声明、公共服务和各自包名的 Provider。**底包小 1,302,449 字节，用户 APK 的差额须另测**，因为 Builder 原本就替换 assets。

### 用户成品对照

以下为 18:53 Builder 的历史配对结果。该版本会丢失 OkHttp 的域名后缀表，19:22 修复后成品增加了该资产，不能跨批次计算 Standard 的体积收益。

同一 Android 14 只读 AVD，复用上文四个工程树且逐个校验哈希。验证 IDE 首页与 Standard 包名页后，先用默认本体，再从 Builder 打包选项的底包输入框改为 `github.znzsofficial.neluaj.standard`。两组均按表中顺序、同一 Builder、默认预编译、不拆 DEX、V1/V2/V3，测试证书 SHA-256 `8852e46a450fab6c8ab9717ec8bbcd84593b69fcb737f3b12a262cd2e914f66b`。底包和输出哈希均与回执匹配，完整记录在证据目录 `exports.json`、`debug/`、`standard/`、`device.log`。

| 工程 | 本体成品 B | Standard 成品 B | 减少 B | 确认至安装按钮，秒（本体 / Standard） |
|---|---:|---:|---:|---:|
| empty | 9,743,290 | 9,571,062 | 172,228 | 16.12 / 18.12 |
| list | 9,755,998 | 9,583,770 | 172,228 | 13.49 / 14.66 |
| file_transfer | 9,756,004 | 9,579,680 | 176,324 | 14.64 / 14.45 |
| legacy | 9,743,156 | 9,570,928 | 172,228 | 13.39 / 14.37 |

两组每个成品都完整保留对应底包的逐 DEX 哈希，压缩后 DEX 为 8,163,242 / 7,991,136 B。四份 Standard 成品实减 **1.77%～1.81%**；组件 9 → 8，保活服务、通知资源和四个 IDE 包均已退出。assets 路径均与工程一致。两组 empty 为各底包首次构建，list 日志确认缓存恢复 642 / 733 ms，后两项沿用缓存，未取得逐项命中日志。计时含 UI 采样，每格一次，尚无构建提速证据。

卸载 IDE、Standard 和 Builder 后，八份成品均进入 `LuaActivity`。Standard 空工程无错误文本；list 从本体成品以同包名、同证书、同版本码覆盖安装，勾选保留，取消勾选后强停重启仍生效；文件示例通过 SAF 取消与样例另存；旧式工程成功构造 Navigation 与 Lottie 对象。`check_standard.py` 已核对两底包和四份 Standard 成品。下一批按上文对照条件补齐源码模式、实际旧工程、全模板、网络与依赖资产、低版本设备、正式升级和性能分布，再考虑默认入口。当前仍以 IDE 为默认底包。

## R1 扩展验收

2026-12-12，复用 19:01 的 IDE 与 Standard、同一 Android 14 只读 AVD。Builder Debug `Builder-2026-12-12_19_22_06-1.3.3.APK`，SHA-256 `e38433bd0325a9e9609de3f30ed94e4f161fded9bb917dbb652897e787c63d79`。本轮证据 `D:/NeLuaJ-Test/r1-matrix/`：`Matrix.ps1`、`matrix.log`、`verify.py`、`verified.json`、`source/`、`bytecode/`。执行顺序和检查方法见[扩展夹具](../../tools/runtime-audit/README.md#r1-扩展验收)。

**修复运行时资产丢失。** OkHttp Android 5.5.1 通过 AssetManager 打开 `PublicSuffixDatabase.list`。两份底包与 AAR 中该文件的 SHA-256 均为 `c75ab827afd7ffff59a51b14729c25dbfc3b45237eb40ccf02bec7b7d44304a4`，旧成品缺失。Builder `Editor` 仍清理原工程，在写入当前工程后由 `RuntimeAssets` 从冻结 APK 恢复这一项，旧解码缓存也走同一路径。有同名且内容不同的文件或目录时预检拒绝；相同文件可用，无该项的底包不占用工程路径。Builder 全套 JVM 使用 Standard 底包，103 项通过、零跳过；再用 IDE 底包定向重建通过，覆盖冷解码、热恢复及损坏恢复。APK 检查脚本现校验该资产的 SHA-256。

**25 份实物。** 默认主题 11 模板 × 源码／预编译，加 `R1_abi` 两种模式和旧版清单对照 1 份。旧清单使用本体，其余 24 份使用 Standard。均不拆 DEX、V1/V2/V3、同一测试证书 `88aae8b5c4b96c08eafb69efcaeb169121aea54f253965439c34a8ea4e4e8949`。逐项核对回执、包名、版本码、权限、DEX 与底包哈希、工程路径集合和后缀表；源码和非 Lua 文件逐字节相同，预编译 Lua 检查二进制头。仅 `network_data` 请求 INTERNET。两种模式的 Standard 空成品均 9,612,100 B。卸载两端工具与底包后逐个安装运行，复测后均有 UI 证据。

| 试验 | 结果与边界 |
|---|---|
| 空工程、空白页面、表单 | 空布局启动、正文、输入后问候通过。`blank` 源码版首次只见标题，正文节点存在但文本空；同一 APK 干净安装复测正常，原因待查。保留 `failed-run-blank-source.xml` 和 `source/blank-run-first.xml`。 |
| 清单升级 | 采用 12 月 9 日版本生成并留存的 `Template_list_check`（`Screen.wrap`），本次用本体底包重打版本码 1。新增并勾选 CarryOver，强停重启确认；新模板使用同一包名和偏好文件名，版本码改 2。先覆盖安装 Standard 源码版，再同版本覆盖预编译版，勾选均保留。未使用正式签名或外部用户工程。 |
| 导航、设置、WebView | 详情收到默认文案，偏好重启恢复，网页按钮点击后计数为 1。 |
| 网络、文件、多栏目、离线资料库 | 随包 JSON 与无效 URL 提示、样例加载、收藏页切换、SQLite 新增与重启读取通过。多栏目覆盖后正确恢复收藏页，首次脚本预期首页而误报；干净安装复测首页切换正常。未测公网 HTTPS。 |
| ABI 与欢迎页 | 两种模式均确认返回表标题、跨 try 的 continue/break 和 finally 顺序、OkHttp 离线 `topPrivateDomain()` 返回 `example.co.uk`。成品含图标、welcome XML 和 5,959 B 的欢迎文字图。图标沿用本体 PNG，不能证明换图后的显示或自适应图标兼容。 |

### 启动解压与后续边界

`SplashWelcome.kt` 现在由 `ensureAssetDirectory` 统一处理解压根、显式目录和文件父目录。多个线程并发创建同一父目录时，若 `mkdirs()` 返回失败，再核实该路径是否已成为目录；同名普通文件仍报错。`AssetDirectoryTest` 模拟另一写入者先建目录以及普通文件阻挡两种情况。19:54 本体 JVM 341 项通过。

`D:/NeLuaJ-Test/r1-blank/`：Android 14 只读 AVD，内存降为 1280 MiB。原 `blank` 源码 APK 和用 19:54 Standard 重建的源码 APK 各清数据启动 20 次，日志和文件清单均显示 8 个文件。新包 20 次均检查正文；原包首轮检查正文，余轮按解压异常采集界面。原版未复现，**目录竞争是已修复的独立缺陷，最初缺字的根因仍未证实**。再次出现时保留同次 XML、`SplashWelcome` 日志和私有目录中文件，不做无证据的循环重测。

19:54 本体 / Standard SHA-256 分别为 `62e581b09d42cc3481eacc7f6e8a5a119caf1fe4a833ef2ce8504b968c57de2c`、`29bed20fefaf8c43cbd4189332c20aca1850ada152b6f67143457bb8799be667`；新 `blank.apk` 为 `47a588833360e754713500cb25e5a2a0c8d4d0f3c6a3d1b41267145403fcbcfd`，门禁通过。之后的[编辑器构建](./HOME_VALIDATION.md#2026-12-12-编辑器与临时目录)另计。

**暂停**：API 26 镜像下载中断，没有设备结果。按用户决定不再自动下载、重试或启动。**待验**：外部真实旧工程、不同图标、真实网络、真机安装分享及新 Builder 同条件多次性能对照。保留本体为默认底包。
