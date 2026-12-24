--@preview-view demo.MeterView extends android.view.View onDraw(android.graphics.Canvas)
import "demo.MeterView"
import "android.util.Log"
import "java.lang.System"
import "java.lang.Thread"

local views = {}
activity.setContentView(loadlayout({"Column", padding=16, gap=8,
    {"Box", id="plot", width="match", height=180},
    {"Button", id="state", text="READY"},
    {"Button", id="fail", text="DRAW ERROR"}
}, views))

local state, draws, failNext = "READY", 0, false
local meter
local function trace(stage)
    Log.i("ProbeDraw", "view=" .. System.identityHashCode(meter) .. " " .. stage
        .. " state=" .. state .. " draws=" .. draws .. " thread=" .. Thread.currentThread():getName())
end

meter = MeterView(activity, function(view, canvas)
    assert(view == meter)
    draws += 1
    if failNext then
        failNext = false
        trace("onDraw error")
        error("ProbeDraw intentional onDraw failure")
    end
    if state == "READY" then
        canvas:drawRGB(30, 80, 220)
    else
        canvas:drawRGB(255, 150, 20)
    end
    trace("onDraw")
end)
trace("created")
views.plot:addView(meter, -1, -1)

local function update()
    state = "DONE"
    views.state.text = state
    trace("click")
    meter:invalidate()
end
meter.onClick = update
views.state.onClick = update
views.fail.onClick = function()
    failNext = true
    trace("request error")
    meter:invalidate()
end

function onResume() trace("onResume") end
function onPause() trace("onPause") end
function onDestroy() trace("onDestroy") end
