--!nelua
local layout = require("res.layout.main")

return function()
    local count = 0
    ui.render(layout)
    ui.click("increment", function()
        count = count + 1
        ui.text("value", "" .. count)
    end)
end
