# {{appNameText}}

运行 `main.lua`，点击 **+1** 更新计数。入口用 `loadlayout(layout, views)` 加载原生控件，
通过 `activity.setContentView(root)` 显示页面。修改 `views.increment.onClick` 可更换点击行为。

用布局助手打开 `res/layout/main.lua` 调整控件。布局文件先导入 Android 类，再把类放在控件表的第一项。
应用名、包名、版本和运行底包由 `nelua.json` 管理。切换底包时请同步检查按钮类的导入和使用。
图片放入 `assets/`。在 `res/values/strings.json` 中写入 `{"title":"Hello"}`，
布局中用 `text="@string/title"` 引用。中文翻译放在 `res/values-zh/strings.json`。
