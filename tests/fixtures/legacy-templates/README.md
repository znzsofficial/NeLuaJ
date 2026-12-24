# Legacy 模板回归样本

2026-12-23 从工作区 `legacy/app/src/main/assets/templates/` 按原相对路径提取七个文件。只用作测试数据，不参与应用打包。它们代表迁移时的模板输入，后续旧版模板变更无需自动覆盖样本。

- `network_data`、`file_transfer`：`LegacyProjectCopyTest` 检查缺失模块、权限、文档迁移提示和源文件不变性。
- `nelua/manifest.lua`：`NeLuaTemplateTest` 将其作为文本读取，比较新版生成器的文件清单，不执行旧脚本。
