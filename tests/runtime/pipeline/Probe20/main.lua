--!nelua
import "java.lang.Thread"
local score = require("score")
return function()
    local function here()
        local thread = Thread.currentThread()
        return thread.getName()
    end
    local before = here()
    local views = ui.inflate({"Column", padding=24, {"Text", id="value", text=before}, {"Button", id="ok", text="Check"}})
    ui.click("ok", function()
        views.value.setText("clicked " .. here() .. " " .. score(5))
    end)
    await Task.delay(400)
    views.value.setText(before .. " / " .. here() .. " " .. score(7))
end
