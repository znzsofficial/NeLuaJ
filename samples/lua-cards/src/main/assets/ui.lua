local view = {}

ui.root("page")
ui.padding("page", 22, 14)

ui.group("page", "header", true)
ui.label("header", "brand", "LUA   /   语言基础")
ui.font("brand", 13, "#176452", true)
ui.layout("brand", 1, 0, 0, 0)
ui.button("header", "catalog", "目录")
ui.font("catalog", 15, "#176452", true)
ui.button("header", "finish", "结束学习")
ui.font("finish", 14, "#42665D", false)

ui.label("page", "topic", "学习卡片")
ui.font("topic", 30, "#162F2B", true)
ui.layout("topic", 0, 0, 6, 10)
ui.meter("page", "meter")

ui.group("page", "card", false)
ui.background("card", "#FFFFFF", 24)
ui.padding("card", 22, 22)
ui.layout("card", 1, 188, 16, 16)
ui.group("card", "meta", true)
ui.label("meta", "position", "正在读取卡片…")
ui.layout("position", 1, 0, 0, 0)
ui.button("meta", "master", "标为掌握")
ui.font("master", 14, "#176452", true)
ui.font("position", 15, "#457168", true)
ui.label("card", "face", "")
ui.font("face", 22, "#18332F", false)
ui.layout("face", 1, 84, 12, 0)
ui.announce("face")

ui.button("page", "flip", "查看答案")
ui.background("flip", "#176452", 16)
ui.font("flip", 18, "#FFFFFF", true)
ui.layout("flip", 0, 56, 0, 4)
ui.group("page", "actions", true)
ui.button("actions", "prev", "上一张")
ui.button("actions", "online", "在线一题")
ui.button("actions", "next", "下一张")
ui.font("prev", 15, "#154C40", false)
ui.font("next", 15, "#154C40", false)
ui.font("online", 15, "#176452", true)
ui.layout("prev", 1, 52, 0, 0)
ui.layout("online", 1, 52, 0, 0)
ui.layout("next", 1, 52, 0, 0)
ui.label("page", "status", "")
ui.font("status", 13, "#456A60", false)
ui.layout("status", 0, 24, 0, 0)
ui.announce("status")

local function finish()
    ui.finish()
end

local function navigation(enabled)
    ui.enabled("catalog", enabled)
    ui.enabled("master", enabled)
    ui.enabled("prev", enabled)
    ui.enabled("next", enabled)
    ui.enabled("flip", enabled)
end

function view.bind(reveal, back, forward, online, catalog, master)
    ui.click("catalog", catalog)
    ui.click("master", master)
    ui.click("finish", finish)
    ui.click("flip", reveal)
    ui.click("prev", back)
    ui.click("next", forward)
    ui.click("online", online)
    navigation(false)
    ui.mount("page")
end

function view.loading()
    navigation(false)
end

function view.render(index, total, title, text, answer, mastered)
    ui.text("topic", title)
    ui.progress("meter", index, total)
    local count = "    " .. index .. " / " .. total
    if answer then
        ui.text("position", "答案" .. count)
        ui.text("flip", "回看问题")
    else
        ui.text("position", "问题" .. count)
        ui.text("flip", "查看答案")
    end
    ui.text("face", text)
    navigation(true)
    if mastered == nil then
        ui.text("master", "在线")
        ui.enabled("master", false)
    elseif mastered then
        ui.text("master", "已掌握 ✓")
    else
        ui.text("master", "标为掌握")
    end
end

function view.status(text, busy)
    ui.text("status", text)
    if busy then
        ui.text("online", "取消请求")
    else
        ui.text("online", "在线一题")
    end
end

return view
