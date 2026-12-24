# Legacy 工作区

`app/` 保存旧版 Android 模块的当前工作树，包含发布后未提交的改动。发布基线见[封存记录](../docs/language-runtime/legacy-freeze.md)，历史设计和验证见[旧版资料](../docs/legacy/README.md)。请勿用发布标签覆盖此目录。

- 默认开发入口为 `apps/ide`。显式 `:app:` 任务或 `-PneluaLegacy=true` 启用旧宿主。需要同时加载两套入口时再加 `-PneluaNativeIde=true`。
- `app/src/test` 中保留旧方言、LuaJ++ 宿主、旧界面及其集成测试。新版编辑器、工程模板、设置与迁移测试由 `apps/ide/src/test` 运行。旧 Lua 套件继续通过 `tests/run_tests.ps1` 启动。
- `app/version.properties`、`app/release` 和 `app/build/outputs` 随旧模块整体移动。已签名包和本机版本记录不得纳入源码提交。历史记录内的 `app/` 路径按对应发布提交理解。
- 独立 Builder 保持原仓。历史对照构建用 [临时输入脚本](../tools/legacy-builder-inputs.ps1) 提供其预期布局。此脚本只服务 VM 模板对照，不向主仓写入旧路径。
