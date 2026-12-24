local deck = require "study.deck"

return function()
    ui.render({"Column", padding=18, gap=12, background="?color/background",
        {"Text", style="@style/Heading", text="题目目录"},
        {"Text", id="catalogProgress", style="@style/Caption", text="正在读取目录…"},
        {"List", id="catalogList", height=360},
        {"Button", id="catalogBack", style="@style/Action", text="返回"}
    })
    ui.click("catalogBack", function() ui.finish() end)

    local current = await("page.input")
    local rows, mastered = deck:summary()
    if not rows then
        ui.text("catalogProgress", "无法读取进度，请返回重试")
        return
    end
    if not current or not rows[current] then current = 1 end
    local count = #rows
    ui.text("catalogProgress", "已掌握 " .. mastered .. " / " .. count .. "    ·    当前第 " .. current .. " 张")

    local selecting = false
    ui.onItem("catalogList", function(index)
        if selecting then return end
        selecting = true
        ui.enabled("catalogList", false)
        local ok = await("page.finish", index)
        if not ok then
            selecting = false
            ui.enabled("catalogList", true)
            ui.text("catalogProgress", "未能打开题目，请重新选择")
        end
    end)

    local size = 4
    local function loadPage(offset)
        local last = offset + size
        if last > count then last = count end
        for i = offset + 1, last do
            local row = rows[i]
            local active = i == current
            local badge = ""
            if active then badge = "当前" end
            if row.learned then
                if active then badge = "当前 · 已掌握" else badge = "已掌握" end
            end
            ui.row("catalogList", row.title, row.question, badge, active)
        end
        ui.commitRows("catalogList", offset)
    end

    ui.pages("catalogList", count, size, current, loadPage)
    loadPage(current - 1 - (current - 1) % size)
end
