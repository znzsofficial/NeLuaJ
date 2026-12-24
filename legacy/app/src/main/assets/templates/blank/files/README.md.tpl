# {{appNameText}}

空白页面 / Blank page · `{{packageNameText}}`

## 从这里开始 / Start here
- 改页面提示 / Page hint：在 `res/string/zh.lua`（中文）或 `res/string/init.lua`（默认）里改 `blank_message`。Edit the same key in the Chinese or default strings file.
- 加按钮事件 / Click handlers：在 `main.lua` 的 `Screen.show(layout)` 后写点击逻辑。Add handlers after that call.
- 改应用名 / App name：在 `init.lua` 里改 `app_name`。This also updates the screen title.

## 运行与打包 / Run & package
在 NeLuaJ+ 打开工程根目录，运行 `main.lua`；使用 IDE 的打包功能生成 APK 后安装。
Open the project root in NeLuaJ+, run `main.lua`, then use the IDE's APK packaging action to install a standalone app. Minimum Android version: 8.0 (API 26).

## 布局与主题 / Layout & theme
- `res/layout/main.lua`：在滚动布局中添加或调整控件 / Add or arrange widgets in the scrollable layout.
- `init.lua` → `NeLuaJ_Theme`：当前主题 / Current theme: `{{themeNameText}}`. Supports Material 3, dynamic color, Material Components and Compat.
- NoActionBar 主题下，在 `main.lua` 用 `Screen.show(layout, nil, false)` 隐藏工具栏。 / With a NoActionBar theme, use `Screen.show(layout, nil, false)` in `main.lua` to hide the toolbar.

默认无需权限，不保存数据。No permissions or persistent data are needed by this template. Optional modules, if selected, are copied into this project; its runtime never imports the IDE's internal helpers.

验收：分别运行有/无 ActionBar 主题，检查深浅色、大字体和横屏；打包后再独立启动。
Check light/dark mode, large text and landscape, then launch the installed APK independently.
