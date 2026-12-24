# Java 编译平台：设计与实验

[正式排期](../DEVELOPMENT_ROADMAP.md#java-编译平台-p1p5) · [当前交付链](16-execution.md#java-源码接入边界) · [B3.3 基线](06-validation.md#b33-八题版与真实依赖)

## 决策与边界

2026-12-23，J 集中收尾只做编译与补全一致性修正、桌面签名核验。完整平台的生成、三档签名提取、共享索引和旧实现退出保留为后续扩展，不再作为 Lua 后端的前置条件。

本机 `stageA-jl1.log` 中 `probePlatformVerify` 对 SDK 37.2 按文件名排序、以 4 字节大端长度分隔裁剪后的内存 Class，SHA-256 为 `3f56691ae2ee03b5227be3dbfbbad5f2ea1bfc419c5f84ddd130a980a546ba3f`。排除编译专用符号后，在 119 个同名类型上核对 794 个公开或受保护的直接声明方法，签名及变参标志差异 0，异常声明差异 11（含 `Resources.getString` 等）。该数值只描述手写子集的共同方法；不代表覆盖了完整 SDK。

保留 ECJ、D8、工程快照、库解析、资源链接与按清单加载。暂停按样例大批补写 `tools/java-platform/api`。现有 120 个 Class 的手工包仍供 IDE 默认构建与回归，待 P5 验收后再退出。P1 仅做本地对照，手册以实际发布能力为准。

平台类型来自选定 Android 公开 API 与同源 Java 标准库；桌面 JDK 仅供构建工具使用。编译专用符号单列，禁止作为用户可调用 API 发布。Runtime 以各档实际依赖和最终保留的公开接口为准，IDE 自身类路径不参与工程解析。用户库、R 类、Java 源码和草稿只属于对应快照，重复类型明确报错，不能靠查找顺序悄悄覆盖。

### 共享数据约定

- 平台标识包括输入来源及摘要、API 大小版本、生成器与索引版本、编译专用符号版本。底包标识另含档位、依赖锁定结果及实际可用签名。切换平台、档位、库或草稿使对应查询失效。
- 类型以二进制名标识，成员以所有者、名称和 JVM 描述符标识。保留可见性、静态性、继承、内部类、泛型、常量、异常、注解及来源；另查 API 引入、弃用、移除和扩展版本。缺少证据时保留未知状态。
- 编译器按需取得 Class 数据；补全、导航、帮助、诊断共用同源查询索引，避免反射加载用户类。平台声明、Runtime 提供类均不交给 D8 作为用户程序输入。Java 语法与目标、compileSdk、minSdk 和脱糖能力独立核验。
- 以同一工程比较编辑候选、ECJ 解析及两端真实调用。覆盖 Lite 排除 AndroidX、切档、冲突、库替换、取消、失效及错误回退。先测平台索引和缓存，再评估 B3.4 工程输入及产物限额。

## 来源和许可

本机 `platforms/android-37.2/package.xml` 中协议 3.4 对复制、修改、分发与衍生用途设限，3.5 将开源组件交由对应开源许可管理。SDK 安装目录中的 `android.jar`、`data/api-versions.xml`、`data/annotations.zip` 只作本机验证输入。不能从本机可读、可编译或体积变小推导出分发许可。

P2 前需核对 AOSP 对应版本公开 API 签名、标准库和生成工具各自来源、版本、许可、NOTICE、覆盖差异及可重建性；AndroidX、Material 逐依赖核对。未经核准的文件、生成字节和索引均不进仓库、IDE 或用户包。保留已核实的自有编译符号及测试夹具。

2026-12-23 只读查证 `android17-qpr2-release` 分支（下列对象 ID 为当时 Gitiles 返回的文件标识，分支会移动）：

- [prebuilts/sdk 37.2](https://android.googlesource.com/platform/prebuilts/sdk/+/refs/heads/android17-qpr2-release/37.2/public/) 提供 `api/android.txt`（`c5cc7a24798ba85b0e6589376e76ddf3520aa96e`）和 `android.jar`（`24b131c67a1626b2d76852511c1f59f9a1c763d1`）。根 [NOTICE](https://android.googlesource.com/platform/prebuilts/sdk/+/refs/heads/android17-qpr2-release/NOTICE) 为 SDK 协议。本机 JAR 的 Git blob 为 `7cc16cf93b4d45b2be3cf3a4c0f802725b7be4c6`，不能直接假定内容一致。
- [frameworks/base/core/api](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-qpr2-release/core/api/) 的 `current.txt`（`e8077772ad5e4b136bd2dd425318109abe858abf`）在 `Android.bp` 中是 `non-updatable-current.txt` 输入。还需要可更新模块，不能单靠此文件覆盖整个平台。
- [libcore/api](https://android.googlesource.com/platform/libcore/+/refs/heads/android17-qpr2-release/api/) 的 `current.txt`（`62033bda226254dcb5f211b7c7dab0253e1712c4`）单独维护。根 `Android.bp` 的 `libcore_license` 聚合 Apache、BSD、GPL 带 Classpath 例外等多项许可，不能套用构建脚本自身的许可证。以上只核对了目录与构建说明，尚未逐文件确认再分发条件。

## P1 桌面对照

2026-12-23，JDK 21、固定 ECJ 3.33.0、Android 37.2 revision 2。本地 SDK SHA-256 `2507cf762abe2171a8cb3c289837fc71f2e66e598f396f1cc10bb7dc10020329`，版本表 `03553ed82088a2764877aad933ca195891f4807ba4d2bfdac6ea03f8cd38b03b`。原 120 类平台（57,620 B）和 4,096 项、解压 2 MiB 保护不变。完整平台仅存在于[桌面探针](../../compiler/java/src/test/java/com/nekolaska/compiler/PlatformProbe.java)的测试进程中。`JavaPlatformTypes.Source` 把类型存在性、包查询、字节读取与 ECJ 编译会话分开；生产入口仍固定读取内置平台，没有用户可设的 SDK 路径。

### 复现

按[开发交接](../HANDOFF.md#按需验证)设置 JDK、`ANDROID_HOME`、`ORG_GRADLE_PROJECT_neluaPhoneD8`、`ORG_GRADLE_PROJECT_neluaEcj`。八题版依赖见[组装脚本](../../samples/lua-cards/README.md#八题版与第三方依赖)。从主仓执行：

```powershell
$env:ORG_GRADLE_PROJECT_neluaCheckAndroid = 'D:/Programs/AndroidSDK/platforms/android-37.2/android.jar'
$env:ORG_GRADLE_PROJECT_neluaDeckLibs = 'D:/NeLuaJ-Test/preview-1218/b33deck/libs'
./tools/with-test-temp.ps1 ./gradlew.bat --offline --no-parallel --no-daemon :java-compiler:probeJavaPlatform
```

`probePlatformBaseline`、`probePlatformSdk`、`probePlatformSignatures`、`probePlatformVerify` 各用独立 JVM、128 MiB 最大堆。没有指定 `neluaDeckLibs` 时只跳过八题对照，日志以 `deck=false` 标记。验证以本次 37.2 为基准；换版本先核对反例和专用符号。SDK 只读，签名字节仅留在内存，压缩结果写入空输出流。SDK 与用户库均不加入测试 JVM 类路径。

### 实测与取舍

| 模式 | 首次编译 ms | 交替改稿中位 ms | 首编前后已用堆差值 B | 翻卡样例缓存的 Class 字节 |
| --- | ---: | ---: | ---: | ---: |
| 现有手写包 | 440.04 | 3.91 | 9,903,672 | 全部 57,620 |
| SDK 按需读 | 495.43 | 7.68 | 18,809,528 | 221,209 |
| SDK 按需读后去方法体 | 520.31 | 7.18 | 20,881,248 | 109,171 |

每种模式一次进程冷编译（含平台初始化和 ECJ 启动），随后交替两份 Lambda 草稿共 9 次，逐次核对 `Flip.class` 变化。两条 SDK 路径各建立 335 个包，实际读 18 个 Class、命中 162 次。堆差值含临时分配与 JVM 波动，未扣 GC、未测峰值或 Android PSS。第三组在读入后才裁剪，不能据此估计预生成包的手机速度。

- SDK 的 6,536 个 Class 共 13,423,638 B，去除 Code 后为 7,595,447 B。原 ZIP 条目压缩数据 4,842,885 B，重新压缩签名 3,187,832 B，未含 ZIP 目录或新索引，压缩参数也可能不同。ASM 生成的结构数据只交给 ECJ，不是可执行 Class。ECJ 结构比较全部通过。`View`、`Double`、`Float` 对自身比较也会因 NaN 报差异；仅这类情况另比 NaN 原始位并归一化后复核其余结构。未证明所有注解与工具属性都无损。
- 纯 SDK 的 Lambda 仍报 `Flip.java:1:1` 缺 `LambdaMetafactory`。两条 SDK 路径都只在缺失时补本仓包内可见的该符号；直接导入它、桌面 AWT、JUnit、AndroidX 均失败。四种监听器、八题 Java（真实 JAR/AAR，使用等价的测试 R 常量）和扩展样例（MediaPlayer、系统 R、ConcurrentHashMap、版本常量）在两条路径的工程 Class 逐字节相同。扩展样例在默认平台失败。验证还覆盖 2 MiB 缓存淘汰和回读、取消后重编、移除库与重名保护。
- `data/api-versions.xml` 有 7,047 个 class 节点，匹配 6,530 个现有类型。缺少版本记录的是 `android.annotation` 下的 FlaggedApi、NonNull、Nullable、RequiresFlag 和 `androidx.annotation` 下的 RecentlyNonNull、RecentlyNullable。版本未知应显式保留；不能根据包前缀把后两项当成完整 AndroidX。表内有 1,217 个 `sdks`、1,144 个 `removed` 属性，含小版本号。尚未逐成员验证。

**P2 后续扩展（不阻塞 Lua 主线）**：优先对照可追溯的源签名及可更新模块，核实许可和覆盖率。以构建时生成签名、独立名称索引、按需读取和有界缓存为候选；保留 SDK 直读作本机对照。先验证哈希稳定、专用符号隔离、元数据保真与损坏拒绝，再在真机或模拟器比较峰值和耗时。未批准切换默认平台或扩大平台、工程容量限制。
