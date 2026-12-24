--!nelua
import "java.lang.Thread"
local layout = require("res.layout.main")

return function()
    local views = {}
    local root = ui.loadlayout(layout, views)
    local activity = ui.activity()
    activity.setContentView(root)
    local handle = nil
    local count = 0
    local function stop()
        if handle then
            Task.cancel(handle)
            handle = nil
        end
    end
    local function fetch(key)
        stop()
        views.status.setText("Loading")
        handle = Task.launch(http.get(key), function(body, reason, code, attempts)
            handle = nil
            local thread = Thread.currentThread()
            if body then
                views.status.setText(thread.getName() .. " " .. code .. " bytes=" .. #body)
            else
                views.status.setText("Retry " .. (reason or "unknown") .. " " .. (code or 0))
            end
        end)
    end
    views.fetch.setOnClickListener(function(v) fetch("index") end)
    views.fail.setOnClickListener(function(v) fetch("missing") end)
    views.delay.setOnClickListener(function(v)
        stop()
        views.status.setText("Waiting")
        handle = Task.launch(Task.delay(3000), function()
            handle = nil
            views.status.setText("Done")
        end)
    end)
    views.stop.setOnClickListener(function(v)
        stop()
        views.status.setText("Cancelled")
    end)
    views.ping.setOnClickListener(function(v)
        count += 1
        views.count.setText("Ping " .. count)
    end)
end
