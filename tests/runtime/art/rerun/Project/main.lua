--!nelua
import "android.util.Log"
import "android.os.SystemClock"
local version = require("marker")
local label = require("label")

return function()
    local marker = label(version)
    local fields = " marker=" .. marker .. " resource=" .. res.string.probe
    local layout = {"Box",
        {"Button", id="action", width="match", height="match",
            text="READY-" .. marker, textSize=32}}
    local function clicked(v)
        v.setText("DONE-" .. marker)
        Log.d("NeLuaBench", "clicked t=" .. SystemClock.elapsedRealtimeNanos() .. fields)
    end
    if activity then
        local views = {}
        local root = loadlayout(layout, views)
        views.action.setOnClickListener(clicked)
        activity.setContentView(root)
    else
        local views = ui.inflate(layout)
        ui.click("action", function() clicked(views.action) end)
    end
    Log.d("NeLuaBench", "ready t=" .. SystemClock.elapsedRealtimeNanos() .. fields)
end
