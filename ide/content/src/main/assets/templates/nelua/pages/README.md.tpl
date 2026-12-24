# {{appNameText}}

运行 `main.lua`，点击「打开详情」，再点「确认并返回」查看首页的状态变化。
在详情页点工具栏的返回按钮或按系统返回键会取消本次操作。

- `nelua.json` 的 `pages` 将路由名 `detail` 映射到模块 `detail.lua`。
- 首页调用 `screen.show(layout)`，工具栏默认显示应用名。
  详情页调用 `screen.show(layout, "详情")`，子页默认显示返回按钮。
  两次调用各自返回当前页面的控件表 `views`。
- 首页用 `page.open` 发送字符串，详情页用 `page.input` 读取。
- 详情页用 `page.finish` 返回结果。若首页重建，可通过 `page.restored` 接收待交付的结果。
- 两个页面的布局分别在 `res/layout/main.lua` 和 `res/layout/detail.lua`。
  在布局助手里修改控件 ID 时，也要更新相应页面的事件绑定。
