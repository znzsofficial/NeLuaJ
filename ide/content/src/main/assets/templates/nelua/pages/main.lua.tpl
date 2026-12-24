local layout = require("res.layout.main")
local views = screen.show(layout)

Task.launch(page.restored(), function(result)
    if result then views.status.text = result end
end)

views.openDetail.onClick = async function(button)
    button.enabled = false
    defer do button.enabled = true end
    local result, reason = await page.open("detail", "来自首页的消息")
    if result then
        views.status.text = result
    elseif reason ~= "cancelled" then
        views.status.text = "未能打开详情，请重试"
    end
end
