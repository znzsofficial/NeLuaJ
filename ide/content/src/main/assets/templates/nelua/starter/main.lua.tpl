local layout = require("res.layout.main")
local views = {}
local root = loadlayout(layout, views)
activity.setContentView(root)
