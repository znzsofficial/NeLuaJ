import "android.widget.SeekBar"

local layout = require("res.layout.main")
local views = {}
local root = loadlayout(layout, views)
local slider = SeekBar(activity)
slider.max = 100
slider.progress = 15
views.slot.addView(slider)
activity.setContentView(root)
assert(views.slot.getChildAt(0) == slider)

local attached = true
local changes = 0
local function report(label)
    views.state.text = label .. " " .. slider.progress .. " / " .. slider.max .. " events=" .. changes
end
local listener = {
    onProgressChanged = function(bar, progress, fromUser)
        assert(bar == slider)
        changes += 1
        views.value.text = (fromUser and "User " or "Code ") .. progress
        report("Attached")
    end,
    onStartTrackingTouch = function(bar)
        report("Tracking")
    end,
    onStopTrackingTouch = async function(bar)
        local old = changes
        await Task.delay(80)
        if attached and changes == old then report("Stopped") end
    end
}
slider.onSeekBarChange = listener
report("Attached")

views.change.onClick = function(v)
    slider.progress = (slider.progress + 10) % 101
    if not attached then report("Detached") end
end
views.toggle.onClick = function(v)
    if attached then
        slider.onSeekBarChange = nil
        attached = false
        v.text = "Attach"
        report("Detached")
    else
        slider.setOnSeekBarChangeListener(listener)
        attached = true
        v.text = "Detach"
        report("Attached")
    end
end
