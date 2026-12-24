# LuaJ++ Legacy 已发布并封存

2026-12-15 维护者确认 Legacy 已发布。以本体 77、可选 Standard 77 和 Builder 1.3.4（15）作为本地归档基线，保留原包名、签名和默认 IDE 底包。停止常规回移和重打包，后续功能面向 NeLua 主线。

## 冻结依据

- 本体及 Standard 对应发布提交 `aea3f5e0375e232e0d69b791bb0eb41a4e7923c3`，Builder 对应 `8613a4598a8bbdead259132f250f9defad1140f2`。
- 两仓 `app/build/outputs/apk/release-signed/` 下三个 APK 的 SHA-256 均与本体发布提交中的[签名记录](../legacy/HOME_VALIDATION.md)一致。本次用 Android Build Tools 37.0.0 的 apksigner 复核，三包 v2、v3 均通过，证书 SHA-256 均为 `8a01cb538e2f8530c5b984a30cadacc6b19c6a978ade849f52aab0ee27766af8`。
- 下列哈希仅对应本地归档。未重新验证线上下载件、干净检出重建、签名安装升级及签名工程导出后独立启动。

| APK | SHA-256 |
| --- | --- |
| app-77-2026-12-14_18_23_21.APK | `aa22f783cdd4548ed98073dd4b0eb2b07d755ad6f18ff029e64b500253cdbbce` |
| NeLuaJ-Standard-77-2026-12-14_18_23_21.APK | `d96d6ae4b4ae12ea3d0afd0647a80df5e2c532623b09f1ca5265926ce272760e` |
| Builder-2026-12-14_17_12_08-1.3.4.APK | `66d298df09798716e6b4d867064ca4ee6837fa2c8306e1acec83186e555c24f9` |

## 源码恢复

两仓均已推送 `legacy` 分支及附注标签，指向上面的发布提交。源码包在打标签前生成。本地已从各自的 main 制作独立 Git bundle，`git bundle verify` 确认两份均包含该分支的完整历史。未提交的新版工作区和未跟踪文件不在其中。以下文件与三个 APK 一起存放于 `D:/NeLuaJ-Test/legacy-freeze/`。

| 本地源码包 | SHA-256 | 远端发布标签 |
| --- | --- | --- |
| NeLuaJ-77.bundle | `72d2d6677c53b8583384b854110ab45861d86ff66f86c3a8bea8aeb6e1e844cc` | `legacy-77` |
| Builder-1.3.4.bundle | `da7df4f6679be43ab34b250b919a382887997c92566851f6ba3888d73100a8c1` | `legacy-1.3.4` |

恢复时核对哈希，在空目录下分别运行以下命令。源码包保留了 Git 已跟踪的 wrapper。SDK、缓存、外部依赖及本地签名配置需单独准备。两份历史包只用于本地恢复，公开分发前需另行审查历史文件。

```powershell
git clone -b main D:/NeLuaJ-Test/legacy-freeze/NeLuaJ-77.bundle NeLuaJ+
git clone -b main D:/NeLuaJ-Test/legacy-freeze/Builder-1.3.4.bundle NeLuaJ+Builder
```

## 维护边界

1. 三个 APK 的原件保留，副本 SHA-256 已复核。若需重建，按对应提交的构建说明核对参数、依赖和许可。私钥、口令及用户工程不另行归档。
2. 旧版迁移说明可单独发布。大纲、诊断列表及定位需要配套的 UI 和分析接口，建议留在新主线。若需修补旧版，从相应发布提交独立检出，仅回移能在旧引擎复现并独立验证的修复。
3. 新版若采用独立应用标识，需同步更新 IDE、Builder、Provider 和签名校验的交接配置。旧工程默认只读，迁移使用副本。见[旧核心退出条件](02-compatibility.md#旧核心的维护与退出条件)。
