# {{appNameText}}

输入姓名后点「提交」。去掉首尾空白后，姓名需要有 1 到 40 个字符。
提交成功后点「清空」即可重填。示例只更新当前页面，不保存或上传数据。

在 `main.lua` 中，`screen.show(layout, "填写资料")` 安装页面并设置工具栏标题。
返回的 `views` 按 ID 保存原生控件，例如 `views.name` 对应姓名输入框。
在 `res/layout/main.lua` 修改控件 ID 时，也要更新事件里的 `views` 字段。
