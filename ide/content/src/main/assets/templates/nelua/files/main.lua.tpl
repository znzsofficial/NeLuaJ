local layout = require("res.layout.main")
local views = {}
local root = loadlayout(layout, views)
activity.setContentView(root)

local count = 0
views.increment.onClick = function()
    count = count + 1
    views.value.text = tostring(count)
end
