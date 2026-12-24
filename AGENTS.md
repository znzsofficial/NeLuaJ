# NeLuaJ+ 开发入口

接手现有工作区时先读 [开发交接](docs/HANDOFF.md) 和 [路线图起点](docs/DEVELOPMENT_ROADMAP.md#压缩后从这里开始)。先核对工作区，文档中的版本与测试结果只代表记录时的状态。

- 默认新版在 `apps/ide`（`:native-ide`），内置 `ide/packager`（`:pack-ui`），独立应用使用 `apps/runtime-template`。路径见 [目录清单](docs/STRUCTURE.md)。`legacy/app`（`:app`）和同级 Builder 仅供旧版对照。
- 本地未跟踪文件可能是完整模块。保护未提交工作、两仓版本目录、Gradle wrapper、测试资产与用户工程。没有明确授权不清理、签名、改版本、提交或推送。
- Windows 优先 PowerShell 7。修改保持原编码和换行。构建及设备任务串行，通过 `tools/with-test-temp.ps1` 使用测试临时目录。按影响范围选择测试，Android 行为变化再集中设备验证。
- 当前暂停发行收尾。接续阶段以[当前工作顺序](docs/DEVELOPMENT_ROADMAP.md#当前工作顺序)为准，旧批次编号只供追溯。开发中用定向反例核对改动，阶段合稿后集中验收。进度、验证范围和剩余问题用中文简述。
