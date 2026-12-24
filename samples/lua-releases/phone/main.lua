local views = {}
activity.setContentView(loadlayout(require("res.layout.main"), views))

local function showSaved(version)
    views.saved.text = version and ("已收藏 Lua " .. version) or "暂无收藏"
end

views.search.enabled = false
Task.launch(store.get("favorite"), function(version, reason)
    if reason then
        views.saved.text = "读取收藏失败：" .. reason
    else
        showSaved(version)
        if version and views.version.getText().toString() == "" then
            views.version.text = version
        end
    end
    views.search.enabled = true
end)

views.search.onClick = async function(button)
    local version = views.version.getText().toString()
    if #version > 12 or not string.match(version, "^%d+%.%d+%.%d+$") then
        views.status.text = "版本号格式示例：5.4.7"
        return
    end
    button.enabled = false
    defer do button.enabled = true end
    views.status.text = ""
    local saved, reason = await page.open("detail", version)
    if saved then
        showSaved(saved)
    elseif reason and reason ~= "cancelled" then
        views.status.text = "打开详情失败：" .. reason
    end
end
