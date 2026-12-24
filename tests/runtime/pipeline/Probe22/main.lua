--!nelua
local layout = require("res.layout.main")
local validate = require("validate")

return function()
    local scratch = {}
    local rejected = false
    try
        ui.loadlayout({"Column", {"Text", id="dup"}, {"Text", id="dup"}}, scratch)
    catch(e)
        rejected = true
    end
    if not rejected or scratch.dup then error("partial bindings") end
    local views = {}
    local root = ui.loadlayout(layout, views)
    local activity = ui.activity()
    activity.setContentView(root)
    local repeated = false
    try
        ui.loadlayout({"Column"}, {})
    catch(e)
        repeated = true
    end
    if not repeated then error("second root accepted") end
    views.submit.setOnClickListener(function(v)
        local text = views.name.getText()
        local message = validate(text.toString())
        if v == views.submit then views.result.setText(message) end
    end)
end
