# NeLuaJ+ 到 Builder 的打开协议

IDE 不会自己打包 APK。「项目 → 打包 APK」会把当前工程交给 [NeLuaJ-Builder](https://github.com/znzsofficial/NeLuaJ-Builder)。修改 action、extra、package 或 Activity 名称时，必须同步两端和两边的 manifest。

## 稳定契约

| 项目 | 值 |
|---|---|
| Builder package | `com.nekolaska.Builder` |
| Builder Activity | `com.nekolaska.MainActivity` |
| Intent action | `com.nekolaska.Builder.action.OPEN_PROJECT` |
| Project path extra | `com.nekolaska.Builder.extra.PROJECT_PATH` |

调用端：

- `legacy/app/src/main/assets/activities/main/Actions.lua` 的 `Actions.openBuild()`
- `legacy/app/src/ide/AndroidManifest.xml` 通过 `<queries>` 声明 Builder 包可见性；Standard 底包不包含 IDE 的打包入口。

Builder 接收端：

- Builder `AndroidManifest.xml` 声明公开的 `OPEN_PROJECT` intent-filter，并使用 `singleTop`
- Builder 只进入对应工程详情页，不会自动开始构建
- Builder 暂时不能切换页面时保留最新的打开请求；返回前台后继续处理。

## IDE 发送前的检查

1. 有活动文件时按文件所属工程定位；无文件时才使用当前工程根。目录须存在，不能拿文件浏览器停留的子目录冒充工程。
2. 解析 canonical path，确认工程根是 `LuaJ/Projects` 的直接子目录。解析或校验失败时停止交接。
3. 工程根目录有常规文件 `init.lua`。
4. 若当前有打开文件，先保存；保存失败则中止。
5. Intent 使用显式 `ComponentName`，并带 `FLAG_ACTIVITY_CLEAR_TOP | FLAG_ACTIVITY_SINGLE_TOP`。
6. 启动失败时提示未安装 Builder。

Builder 对传入工程同样核对规范路径和 `init.lua`。打开详情页后，仍需在 Builder 选择打包选项并确认本次构建；打开工程不会创建产物。完整 Builder 侧约定见 Builder 仓库的 `docs/BuilderMaintenance.md`。

Builder 先显示工程配置草稿和打包选项，预检再复制工程和底包。确认页显示包名、版本、底包、签名和输出；Lua 处理方式、素材来源和完整指纹可展开查看。改选项会重新预检。选择类时按返回只回等待，明确选择保留、移除或取消才继续。`LuaJ/Builds` 有同名 APK 时，新文件名会加后缀。

Builder 1.3.4 提供原样保留、调试字节码和精简字节码。预检与复核使用同一工程和底包副本。回执保留 `lua.precompiled` 并增加 `lua.mode`。已有 `.luac` 校验后复制。详见[Builder 更新日志](https://github.com/znzsofficial/NeLuaJ-Builder/blob/main/CHANGELOG.md)。

预检需要根级 `main.lua`。跨 `try` 跳转在原样复制和预编译模式都要求对应的底包能力；返回配置表的 `init.lua`、以及原样复制带 BOM 的 `init.lua`，也需要包含新版配置读取器的底包。

Builder 成功回执和工程详情均可进入「构建历史」；记录显示过去导出的 APK、底包版本和签名指纹。安装或分享前再次核验实际产物，没有工程路径的旧记录按包名关联。[版本 76 验证范围](./HOME_VALIDATION.md#2026-12-14-本体-76-与-builder-134-签名构建)单列签名和工程导出。历史样本见[动效回归与签名包记录](./HOME_VALIDATION.md#2026-12-09-文件栏与打包动效回归)。

工程配置以 `init.lua` 为准；IDE 项目设置和 Builder 预检共用静态解析与校验。设置页只替换修改过的值；IDE 表单／编辑器保存与 Builder 表单在同一文件锁内复核并发布。遇到忙或旧版本会保留输入，未参与文件锁的写入方仍可能与保存并发。确认页显示本次工程副本读到的版本。字段、别名与长短权限名的示例见应用内[配置说明](../../legacy/app/src/main/assets/res/doc/init_lua_zh.html)。

工程根目录可选的 `welcome.lua` 只在打包时生效，用来生成启动页窗口背景。字段和限制见应用内文档 `res/doc/welcome_zh.html`。
