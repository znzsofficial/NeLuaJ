--!nelua
local validate = require("validate")
local views = {}
activity.setContentView(loadlayout(require("res.layout.main"), views))
local resumes, pauses = 0, 0
local handle = nil

function onResume()
    resumes += 1
    views.life.text = "Resume " .. resumes .. " Pause " .. pauses
end

function onPause()
    pauses += 1
end

function onDestroy()
    print("Probe26 destroyed")
end

views.submit.onClick = function()
    views.result.text = validate(views.name.getText().toString())
end

local function cancel()
    if handle then Task.cancel(handle) end
    handle = nil
    views.status.text = "Cancelled"
end

local function fetch(key)
    cancel()
    views.status.text = "Loading"
    handle = Task.launch(http.get(key), function(body, reason, code)
        handle = nil
        views.status.text = (body and "OK " or "Retry ") .. (code or reason or "unknown")
    end)
end

views.fetch.onClick = function() fetch("index") end
views.fail.onClick = function() fetch("missing") end
views.stop.onClick = cancel
views.delay.onClick = function()
    cancel()
    views.status.text = "Waiting"
    handle = Task.launch(Task.delay(3000), function()
        handle = nil
        views.status.text = "Done"
    end)
end
