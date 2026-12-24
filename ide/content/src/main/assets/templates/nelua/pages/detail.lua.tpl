local layout = require("res.layout.detail")
local views = screen.show(layout, "详情")

Task.launch(page.input(), function(message)
    if message then views.message.text = message end
end)

views.confirm.onClick = async function(button)
    button.enabled = false
    local ok = await page.finish("详情页已确认")
    if not ok then
        views.message.text = "未能返回，请重试"
        button.enabled = true
    end
end
