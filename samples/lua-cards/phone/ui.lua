local layout = require("res.layout.main")
local view = {}

local function navigation(enabled)
    ui.enabled("catalog", enabled)
    ui.enabled("master", enabled)
    ui.enabled("prev", enabled)
    ui.enabled("next", enabled)
    ui.enabled("flip", enabled)
end

function view.bind(reveal, back, forward, online, catalog, master)
    ui.render(layout)
    ui.announce("face")
    ui.announce("status")
    ui.click("catalog", catalog)
    ui.click("master", master)
    ui.click("finish", function() ui.finish() end)
    ui.click("flip", reveal)
    ui.click("prev", back)
    ui.click("next", forward)
    ui.click("online", online)
    navigation(false)
end

function view.loading()
    navigation(false)
end

function view.render(index, total, title, text, answer, mastered)
    local labels = res.string
    local side = answer and labels.answer or labels.question
    ui.text("topic", title)
    ui.text("position", side .. "    " .. index .. " / " .. total)
    ui.text("flip", answer and labels.hide or labels.reveal)
    ui.text("face", text)
    navigation(true)
    if mastered == nil then
        ui.text("master", labels.remote)
        ui.enabled("master", false)
    else
        ui.text("master", mastered and labels.mastered or labels.master)
    end
end

function view.status(text, busy)
    ui.text("status", text)
    ui.text("online", busy and res.string.cancel or res.string.online)
end

return view
