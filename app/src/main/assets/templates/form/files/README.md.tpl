# {{appNameText}}

表单交互 / Validated form · `{{packageNameText}}`

## 从这里开始 / Start here
- 改输入框提示 / Input hint：在 `res/string/zh.lua`（中文）或 `res/string/init.lua`（默认）里改 `name_hint`。Edit the same key in the Chinese or default strings file.
- 改按钮行为 / Button behavior：在 `main.lua` 里找提交或清空按钮的 `setOnClickListener`。Edit the listener for the relevant button.
- 改应用名 / App name：在 `init.lua` 里改 `app_name`。This also updates the screen title.

在 NeLuaJ+ 打开根目录运行 `main.lua`，通过 IDE 打包 APK 后安装。Android 8.0/API 26 起；支持 Material 3 与动态色主题。
Open the root in NeLuaJ+, run `main.lua`, then package and install the APK. Current theme: `{{themeNameText}}`.

## 表单与布局 / Form & layout
- `main.lua`: Submit trims the name, validates 1–40 Unicode characters and displays a greeting. Clear resets the form.
- `res/layout/main.lua`: Material text field, submit button, clear icon button and greeting. The clear button uses `materialIconButtonStyle`; `main.lua` sets its accessible label and tooltip.
- `init.lua` → `NeLuaJ_Theme`：改主题 / Change the theme.

不保存或发送名字，默认无权限。The name remains in the current page only; no storage or network permission is required. All helper source ships in the project.

测试空白名字、中文名字、超过 40 字符、清空按钮、键盘打开时的滚动、大字体和深浅色；再独立运行 APK。
Try empty/long input, Unicode names, clearing, keyboard scrolling and large text. Test the packaged app as well as IDE Run.
