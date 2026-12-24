import "android.util.Log"
import "java.lang.Thread"
import "java.lang.System"

local views = {}
activity.setContentView(loadlayout({
    "Column", padding=12, gap=4,
    {"Button", id="delay", text="Delay 1s"},
    {"Button", id="ping", text="Ping"},
    {"Button", id="pick", text="Pick text"},
    {"Text", id="counts", text="Ping 0 / Hold 0"},
    {"Text", id="status", text="Done 0 / 0"},
    {"Text", id="result", text="No file"}
}, views))

local started, done, pings, holds, picks, reads = 0, 0, 0, 0, 0, 0
local page = System.identityHashCode(views.delay)

local function trace(stage, v, original)
    local thread = Thread.currentThread()
    Log.i("NeLuaC1", "C1 page=" .. page .. " " .. stage .. " thread=" .. thread.getName()
        .. " view=" .. System.identityHashCode(v) .. " original=" .. System.identityHashCode(original)
        .. " same=" .. tostring(v.equals(original)) .. " done=" .. done .. "/" .. started
        .. " ping=" .. pings .. " hold=" .. holds .. " read=" .. reads)
end

views.delay.onClick = async function(v)
    started += 1
    local id = started
    defer do trace("delay#" .. id .. " cleanup", v, views.delay) end
    local before = pings
    local writes = 0
    v.text = "Delay 1s #" .. id
    trace("delay#" .. id .. " start", v, views.delay)
    await Task.delay(1000)
    trace("delay#" .. id .. " resume", v, views.delay)
    v.text = "Delay 1s done #" .. id
    writes += 1
    done += 1
    views.status.text = "Done " .. done .. " / " .. started .. "  Ping +" .. (pings - before)
    trace("delay#" .. id .. " write=" .. writes, v, views.delay)
end

local function showCounts(v, stage)
    views.counts.text = "Ping " .. pings .. " / Hold " .. holds
    trace(stage, v, views.ping)
end

views.ping.onClick = function(v)
    pings += 1
    showCounts(v, "ping")
end

views.ping.onLongClick = function(v)
    holds += 1
    showCounts(v, "hold")
    return true
end

views.pick.onClick = async function(v)
    picks += 1
    local event = "pick#" .. picks
    local result = views.result
    result.text = "Picking"
    trace(event .. " start", v, views.pick)
    local uri, reason = await file.pick("text/plain")
    if not uri then
        result.text = "Pick: " .. (reason or "unknown")
        trace(event .. " " .. (reason or "unknown"), result, views.result)
        return
    end
    result.text = "Reading"
    trace(event .. " read", result, views.result)
    local text, err = await file.read(uri)
    if not text then
        result.text = "Read: " .. (err or "unknown")
        trace(event .. " error=" .. (err or "unknown"), result, views.result)
        return
    end
    reads += 1
    result.text = "Read " .. reads .. ": " .. #text .. " bytes\n" .. text
    trace(event .. " write bytes=" .. #text, result, views.result)
end

function onDestroy()
    Log.i("NeLuaC1", "C1 page=" .. page .. " destroy done=" .. done .. "/" .. started)
end
