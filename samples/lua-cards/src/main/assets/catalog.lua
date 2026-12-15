return function()
    local selecting = false
    local function selectRow(index)
        if selecting then return end
        selecting = true
        ui.enabled("catalogList", false)
        local ok, reason = await("page.finish", index)
        if reason then
            selecting = false
            ui.enabled("catalogList", true)
            ui.text("catalogProgress", "未能打开题目，请重新选择")
        end
    end

    ui.root("page")
    ui.padding("page", 18, 14)
    ui.group("page", "header", true)
    ui.label("header", "catalogHeading", "题目目录")
    ui.font("catalogHeading", 26, "#162F2B", true)
    ui.layout("catalogHeading", 1, 0, 0, 0)
    ui.button("header", "catalogBack", "返回")
    ui.font("catalogBack", 15, "#176452", true)
    ui.click("catalogBack", function() ui.finish() end)
    ui.label("page", "catalogProgress", "正在读取目录…")
    ui.font("catalogProgress", 15, "#42665D", false)
    ui.announce("catalogProgress")
    ui.layout("catalogProgress", 0, 24, 6, 14)
    ui.list("page", "catalogList", "catalogTitle", "catalogQuestion", selectRow)
    ui.layout("catalogList", 1, 0, 0, 0)
    ui.mountFixed("page")

    local count, current, mastered = await("summary")
    if not count then
        ui.text("catalogProgress", "无法读取进度，请返回重试")
        return
    end
    local size = 4
    local retry = nil
    local progress = "已掌握 " .. mastered .. " / " .. count .. "    ·    当前第 " .. current .. " 张"

    local function loadPage(offset)
        retry = nil
        local rows = await("deck.page", offset, size)
        local length = count - offset
        if length > size then length = size end
        local i = 1
        while i <= length do
            if not rows or not rows[i] then
                retry = offset
                ui.text("catalogProgress", "读取失败，轻触这里重试")
                return
            end
            i += 1
        end
        i = 1
        while i <= length do
            local row = rows[i]
            local active = offset + i == current
            local badge = ""
            if row.learned then badge = "已掌握" end
            if active then
                if row.learned then badge = "当前 · 已掌握" else badge = "当前" end
            end
            ui.row("catalogList", row.title, row.question, badge, active)
            i += 1
        end
        ui.commitRows("catalogList", offset)
        ui.text("catalogProgress", progress)
    end

    ui.click("catalogProgress", function()
        if retry and not selecting then loadPage(retry) end
    end)
    ui.pages("catalogList", count, size, current, loadPage)
    loadPage(current - 1 - (current - 1) % size)
end
