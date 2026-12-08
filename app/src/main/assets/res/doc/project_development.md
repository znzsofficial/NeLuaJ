# NeLuaJ+ project development / 工程开发约定

## Project files / 工程入口

- `main.lua` is the root entry for running the project and for the packaged app. Extra Lua pages may have their own entry scripts; preserve their existing resource and module lookup base. Use the project’s current routing pattern when opening another page.
- `init.lua` controls app identity, version, SDKs, theme, permissions and debugging. Use literal values for these fields. Project settings and Builder preflight read configuration without running it; an explicit app launch can still evaluate legacy configuration. See the [English reference](init_lua_en.html) or [Chinese reference](init_lua_zh.html) (`init_lua`) for aliases, defaults and compatibility.
- `res/layout/` contains Lua tables returned by layout modules; `res/string/` contains user-visible string resources when the project uses them. Put event handlers in the page, and move reusable application logic into project-owned modules when needed.
- The `empty` template binds the layout with `activity.setContentView(res.layout.main)`. Use `activity.setContentView(res.layout.main, views)` with a local `views = {}` when code needs to access a layout ID. The `blank` and other example templates may ship `app/screen.lua` to compose a toolbar. Keep that dependency only in projects that supply it.
- The `network_data`, `file_transfer`, `bottom_tabs` and `offline_library` examples keep runtime work in project-owned `app/` modules. Use their generated README to find the request/decoder, document I/O, page state, or database layer; the same modules ship in the APK.
- A generated APK ships the project’s assets and the selected runtime. Use documented runtime APIs and modules shipped with the project. Do not import the IDE’s private `mods.ui`, editor state, or route helpers into a standalone app.

按实际工程结构修改：根入口是 `main.lua`，工程配置以 `init.lua` 为准，正文布局独立放在 `res/layout/`。`app/screen.lua` 是部分示例自带的工具栏模块，空白工程直接调用 `setContentView`，不依赖它。绑定控件时用局部 `views` 表，Java/Kotlin 成员用点调用。布局属性和工具参数查[布局规范](layout_ai.md)（`layout_ai`）；资源定位查[资源模块](module_res.html)（`module_res`）；页面传参与结果查 [LuaActivity](LuaActivity.html)（`luaactivity`）。

## Runtime and validation / 运行与验证

- Syntax checks compile LuaJ++ without running the project. Layout checks inspect literal layouts without constructing views; a real preview executes project layout code when requested. Dynamic values or `unknown` results require verification in the Android runtime.
- The Agent’s restricted Lua sandbox is for pure Lua logic. It cannot validate behavior that requires `activity`, Java/Android classes or project files. Use an explicitly authorized project run for runtime behavior and inspect the actual UI for rendering, insets and lifecycle.
- An IDE run uses the IDE host’s manifest and system grants. For a standalone APK, declare necessary permissions in `init.lua` and account for the packaged app’s own grants. `debug_mode` controls additional runtime Toasts and becomes `android:debuggable` when built.
- The file transfer template uses [SAF URI pickers](module_saf.html) (`module_saf`) and background I/O. Choose a base runtime with `saf.pickDocument` and `saf.createDocument` when packaging it. An IDE run and an installed APK keep separate app-private preferences and databases.

语法通过只代表能编译；静态布局检查和受限 Lua 沙盒不能验证 Android 界面。工程运行、预览执行和 Builder 打包分别按各自的确认流程进行。

## Packaging and handoff / 打包交接

- Save the intended version of the project first. The IDE opens Builder for that project; opening Builder does not begin a build. Builder preflight freezes the project, base runtime and build choices for confirmation. To include later changes, start a new preflight.
- The generated APK can use a different base runtime and signing identity from the IDE. Verify the target package and version, Lua compilation mode, runtime compatibility, signing identity and output in Builder. A successful build confirms an exported artifact; installation is a distinct system handoff.

详见 [init.lua 字段约定](init_lua_zh.html)（`init_lua`）和 [LuaJ++ 语法](LuaJ++.html)（`luaj++`），并核对底包版本。外部 MCP 客户端用 `search_docs` 查本页，再用 `read_doc` 按章节读取；内置 Agent 用文档目录所列的随包路径。
