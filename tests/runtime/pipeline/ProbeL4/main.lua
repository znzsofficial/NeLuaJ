import "android.widget.ArrayAdapter"
import "android.widget.ListView"
import "android.widget.TextView"
import "android.widget.Button"
import "android.content.Intent"

local layout = {"Column", padding=16, gap=8,
    {"Box", id="rows", width="match", height=144},
    {"Box", id="detail", width="match", height=48},
    {"Box", id="action", width="match", height=56},
    {"Button", id="detach", text="DETACH"},
    {"Button", id="pick", text="EXTERNAL"},
    {"Button", id="missing", text="MISSING"},
    {"Text", id="state", text="L4 Ready"}
}
local views = screen.show { layout = layout, title = "Probe", back = true }
assert(activity.intent ~= nil)
assert(activity.intent:getAction() == activity:getIntent():getAction())

local list = ListView(activity)
local adapter = ArrayAdapter(activity, 17367043) -- android.R.layout.simple_list_item_1
adapter:add("Alpha")
adapter:add("Beta")
list:setAdapter(adapter)
views.rows:addView(list)

local detail = TextView(activity)
local ok = 17039370 -- android.R.string.ok
detail.text = ok
assert(tostring(detail.text) == activity:getString(ok))
detail:setText("Select a row")
views.detail:addView(detail)

local action = Button(activity)
action.text = "OPEN"
action.enabled = false
views.action:addView(action)

local selected = nil
local opens = 0
local function showDetail(name)
    selected = name
    views.rows.visibility = 8 -- View.GONE
    detail:setText(ok)
    assert(tostring(detail:getText()) == activity:getString(ok))
    detail.text = "Detail " .. name
    action.enabled = true
    -- Capture this row so a stale listener reports the previous selection.
    action.onClick = function(button)
        assert(button == action)
        opens += 1
        views.state.text = "Opened " .. name .. " " .. opens
    end
    views.state.text = "Selected " .. selected
end

function onBackPressed()
    if selected == nil then return false end
    selected = nil
    action.onClick = nil
    action.enabled = false
    detail.text = "Select a row"
    views.rows.visibility = 0 -- View.VISIBLE
    views.state.text = "List " .. opens
    return true
end

list.onItemClick = function(parent, row, position, id)
    showDetail(adapter:getItem(position))
end
views.detach.onClick = function(button)
    action.onClick = nil
    views.state.text = "Detached " .. opens
end

views.pick.onClick = async function(v)
    local intent = Intent(Intent.ACTION_GET_CONTENT)
    intent:setType("text/plain")
    intent:addCategory(Intent.CATEGORY_OPENABLE)
    local pending = page.external(intent)
    intent:setAction("com.example.probel4.MISSING") -- the request owns a copy
    local code, reason, data = await pending
    if code == nil then
        views.state.text = "External " .. reason
        return
    end
    if data == nil or data:getData() == nil then
        views.state.text = "No data " .. code
        return
    end
    -- External results must not silently grant file.read access.
    local text, err = await file.read(data:getDataString())
    assert(text == nil and err == "unselected")
    views.state.text = "External " .. code .. " " .. err
end

views.missing.onClick = function(v)
    local intent = Intent("com.example.probel4.MISSING")
    Task.launch(page.external(intent), function(code, reason)
        assert(code == nil)
        views.state.text = "Missing " .. reason
    end)
end

function onCreateOptionsMenu(menu)
    menu:add(0, 101, 0, "NEXT"):setShowAsAction(2)
    menu:add(0, 102, 1, "RESET")
end

function onOptionsItemSelected(item)
    local id = item.itemId
    assert(id == item:getItemId())
    if id == 101 then
        showDetail(selected == "Alpha" and "Beta" or "Alpha")
        return true
    elseif id == 102 then
        opens = 0
        views.state.text = "Reset 0"
        return true
    end
    return false
end
