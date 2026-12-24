local lookupStatus = require("lookup_status")
local views = {}
activity.setContentView(loadlayout(require("res.layout.detail"), views))
local version
views.save.enabled = false
views.retry.enabled = false

local function lookup()
    views.retry.enabled = false
    views.save.enabled = false
    views.status.text = "正在查询 lua.org…"
    Task.launch(http.get("index"), function(body, reason, code)
        views.retry.enabled = true
        if not body then
            views.status.text = lookupStatus(reason or "unknown", false) .. (code and (" · " .. code) or "")
            return
        end
        local name = "lua-" .. version .. ".tar.gz"
        local found = string.find(body, name, 1, true) ~= nil
        views.status.text = lookupStatus(nil, found) .. name
        views.save.enabled = found
    end)
end

views.retry.onClick = lookup
views.save.onClick = async function(button)
    button.enabled = false
    views.retry.enabled = false
    local ok, reason = await store.put("favorite", version)
    if ok then
        local finished, err = await page.finish(version)
        if finished then return end
        views.status.text = "已收藏，返回失败：" .. tostring(err)
    else
        views.status.text = "收藏失败：" .. tostring(reason)
    end
    button.enabled = true
    views.retry.enabled = true
end

Task.launch(page.input(), function(value)
    if not value then
        views.status.text = "缺少版本号"
        return
    end
    version = value
    views.title.text = "Lua " .. version
    lookup()
end)
