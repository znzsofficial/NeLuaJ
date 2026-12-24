local layout = require("res.layout.main")
local views = {}
local root = loadlayout(layout, views)
activity.setContentView(root)

views.submit.onClick = async function(v)
    v.enabled = false
    defer do v.enabled = true end
    views.result.text = "计时中…"
    await Task.delay(1000)
    views.result.text = "1 秒到了！"
end
