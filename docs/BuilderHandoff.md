# NeLuaJ+ 到 Builder 的打开协议

IDE 不会自己打包 APK。项目菜单的“构建”会把当前工程交给 [NeLuaJ-Builder](https://github.com/znzsofficial/NeLuaJ-Builder)。修改 action、extra、package 或 Activity 名称时，必须同步两端和两边的 manifest。

## 稳定契约

| 项目 | 值 |
|---|---|
| Builder package | `com.nekolaska.Builder` |
| Builder Activity | `com.nekolaska.MainActivity` |
| Intent action | `com.nekolaska.Builder.action.OPEN_PROJECT` |
| Project path extra | `com.nekolaska.Builder.extra.PROJECT_PATH` |

调用端：

- `app/src/main/assets/activities/main/Actions.lua` 的 `Actions.openBuild()`
- `app/src/main/AndroidManifest.xml` 通过 `<queries>` 声明 Builder 包可见性

Builder 接收端：

- Builder `AndroidManifest.xml` 声明公开的 `OPEN_PROJECT` intent-filter，并使用 `singleTop`
- Builder 只进入对应工程详情页，不会自动开始构建
- Builder 暂时不能切换页面时保留最新的打开请求；返回前台后继续处理。

## IDE 发送前的检查

1. 当前工程名非空，目录存在。
2. 工程根目录有常规文件 `init.lua`。
3. 若当前有打开文件，先保存；保存失败则中止。
4. extra 发送 canonical path；canonical 失败时回退到拼接路径。
5. Intent 使用显式 `ComponentName`，并带 `FLAG_ACTIVITY_CLEAR_TOP | FLAG_ACTIVITY_SINGLE_TOP`。
6. 启动失败时提示未安装 Builder。

Builder 只接受 canonical `LuaJ/Projects` 下含 `init.lua` 的工程。打开详情页后，仍需在 Builder 选择打包选项并确认本次构建；打开工程不会创建产物。完整 Builder 侧约定见 Builder 仓库的 `docs/BuilderMaintenance.md`。

Builder 的确认页使用已复制的工程和底包；想纳入后续修改时，应取消并重新检查打包信息。导出到 `LuaJ/Builds` 的 APK 不会覆盖旧同名文件。

预检需要根级 `main.lua`。跨 `try` 跳转在原样复制和预编译模式都要求对应的底包能力；返回配置表的 `init.lua`、以及原样复制带 BOM 的 `init.lua`，也需要包含新版配置读取器的底包。

从 Builder 工程详情点「构建历史」可查看本工程过去导出的 APK、底包版本和签名指纹，并安装或分享仍能通过核验的产物。没有工程路径的旧记录按包名关联。

工程配置以 `init.lua` 为准；IDE 项目设置和 Builder 预检共用静态解析与校验。设置页只替换修改过的值；IDE 表单／编辑器保存与 Builder 表单在同一文件锁内复核并发布。遇到忙或旧版本会保留输入，未参与文件锁的写入方仍可能与保存并发。确认页显示本次工程副本读到的版本。字段、别名与长短权限名的示例见应用内[配置说明](../app/src/main/assets/res/doc/init_lua_zh.html)。

工程根目录可选的 `welcome.lua` 只在打包时生效，用来生成启动页窗口背景。字段和限制见应用内文档 `res/doc/welcome_zh.html`。
