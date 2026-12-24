# {{appNameText}}

运行后点「开始计时」，页面会立即显示「计时中…」，一秒后显示「1 秒到了！」。
计时期间重复点击不会重新开始。结束后可以再次计时。

在 `res/layout/main.lua` 修改控件。入口 `main.lua` 调用 `loadlayout`，
把原生控件按 ID 放入 `views`，再用 `activity.setContentView(root)` 显示页面。
点击事件用 `async function(v)` 绑定。`await Task.delay(1000)` 等待一秒，
期间界面可响应，随后在主线程更新文字。`defer` 在事件结束时恢复按钮。

本工程在 `nelua.json` 中开启了 `trustedJava` 和 `experimentalSyncUi`。
脚本可以调用 Android API，请只运行可信代码。
