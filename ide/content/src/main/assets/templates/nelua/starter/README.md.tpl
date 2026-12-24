# {{appNameText}}

运行 `main.lua`，页面会显示应用名。用布局助手打开 `res/layout/main.lua`，
添加控件并设置 ID。在 `activity.setContentView(root)` 之后，用 `views.title.text = "你好"`
可以更新标题。布局文件只放静态布局，事件和逻辑写在入口中。

在 `nelua.json` 中修改应用名、包名和版本。修改应用名后，布局里的标题可单独调整。
