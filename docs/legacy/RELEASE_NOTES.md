# NeLuaJ+ 77 与 Standard Runtime 77 发版说明

[本体更新日志](../../CHANGELOG.md) · [Builder 更新日志](https://github.com/znzsofficial/NeLuaJ-Builder/blob/main/CHANGELOG.md) · [签名和 SHA-256](./HOME_VALIDATION.md#2026-12-14-本体与-standard-77-签名构建) · [发行构建步骤](./BUILDING.md#生成本体和-standard-的未签名发行包)

## 本次更新

77 版增加局部变量读写定位、声明来源及表字段补全。输入 `local data = user` 后，若 user 来自静态表，可输入 `data.` 查看字段。Java 对象可沿局部别名和简单函数返回值继续补全。分支、重赋值或动态写入使类型不确定时可能没有提示。

新增「设置 → Sora 编辑器」。光标动画默认关闭，可调整惯性滚动、回弹、双指缩放、行高与光标。Tab 模式同时影响回车缩进和 Lua 格式化。改进选区格式化，修复导入分析报错。Builder 保持 1.3.4（15），无需重新安装。

## 编辑器

- 首次打开默认使用 Sora Editor 0.24.7。在「代码 → 切换 · LuaEditor」可回退，重启后保留选择。切换前自动保存，遇到冲突会停止切换。成功切换会清空撤销历史。
- Lua 支持定义跳转与返回、跨文件引用、模块成员补全和诊断。点击波浪线可查看详情。无法静态确认的动态写入、遮蔽和别名可能没有提示。
- Java 类名、导入路径、对象方法、字段和参数提示在光标旁显示。支持更多源码、配置文件高亮和 JSON 错误定位。

## 配套 Builder 1.3.4

- Lua 输出可选原样保留、调试字节码和精简字节码。调试模式保留可用行号，精简模式会丢失部分调试信息。字节码不提供加密保护。
- 历史记录区分工程目录，旧记录提示归属限制。底包更新或缓存损坏会触发重新解包。
- 默认仍使用已安装 IDE。通过它导出的 APK 包含 Sora 代码和资源。可选 Standard 底包不含 Sora。

## Standard Runtime 如何发布

Standard 是本体 `:app` 的独立构建类型，共用 [main](../../legacy/app/src/main) 的运行时与 [本地库](../../legacy/app/libs/README.md)，使用 [standard](../../legacy/app/src/standard) 的清单、资源与启动脚本。它随本体递增版本，包名为 `github.znzsofficial.neluaj.standard`，以单独 APK 作为可选附件。它不需要单独的源码仓库。

默认流程仍使用已安装的本体。需要精简底包时，在打包设备安装 Standard，打开 Builder 的底包设置并选择 Standard。Builder 将工程资产写入所选底包的副本。最终应用的使用者无需另外安装 Standard。常规 `assembleStandard` 继承 Debug 配置，对外分发时须关闭调试标志并使用发布证书。

## 发布前核对

本体和 Standard 77 已在本机签名并验签。签名包的[底包边界](./RUNTIME_INVENTORY.md#签名版-77-的底包边界)已核对。编辑器交互取样使用开发包，仍需补充正式升级与签名工程导出验证。

1. 本体与 Standard 共用版本码 77，Builder 1.3.4（15）。本体现有 `release.signingConfig` 指向 debug，Builder 的 Release 未显式指定签名。两仓分别核对最终证书与各自已发布版本一致。密钥路径和口令只留在本机。
2. 保留 [Sora 许可](../../ide/sora/src/main/assets/Sora-LICENSE.txt)与[来源说明](../../ide/sora/src/main/assets/Sora-NOTICE.txt)。本体使用未修改的 [editor 0.24.7 源码对应制品](https://repo.maven.apache.org/maven2/io/github/rosemoe/editor/0.24.7/editor-0.24.7-sources.jar)，适配在 `legacy/app/src/soraProbe/java`。发布时随版本提供对应库源码、实际使用的本体源码和可重建材料，保留替换库的途径。修改 `legacy/app/build.gradle.kts` 的 `editorCore` 后重新构建本体，使用该本体重新导出工程。向使用 IDE 底包的分发者说明相同的依赖与材料范围。
3. 按资源名 `raw/sora_license` 和 `raw/sora_notice` 及原文核对许可，Release 可能缩短 ZIP 路径。记录签名、SHA-256 与 Builder 实际回执，抽查安装和升级。以正式包名打开工程，确认 Sora 首次加载、切回 LuaEditor、诊断与补全浮窗切换。用同一工程核对两条导出路径的实际回执、Lua 模式、签名和独立启动。窄屏大字、真机中文输入法、TalkBack 和完整输入成本对照仍缺样本。现有开发样本仅证明[已记录的条件](./HOME_VALIDATION.md#2026-12-14-正式-ide-接入)。
