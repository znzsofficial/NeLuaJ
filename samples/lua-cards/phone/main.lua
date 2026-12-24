local deck = require "study.deck"
local view = require "ui"

-- Compare numeric components, never evaluate text returned by the server.
local function latest(listing)
    local offset, highest, version = 1, 0, nil
    local pattern = "lua%-([1-9]%d?%d?)%.(%d%d?%d?)%.(%d%d?%d?)%.tar%.gz"
    while true do
        local start, stop, major, minor, patch = string.find(listing, pattern, offset)
        if not start then return version end
        local rank = (tonumber(major) * 1000 + tonumber(minor)) * 1000 + tonumber(patch)
        if rank > highest then
            highest = rank
            version = major .. "." .. minor .. "." .. patch
        end
        offset = stop + 1
    end
end

return function()
    local busy = false
    local fetching = false
    local generation = 0
    local version = nil
    local shown = false

    local function draw()
        if version then
            local text = "Lua 官网下载目录中，版本号最高的正式源码包是哪一版？"
            if shown then text = "Lua " .. version end
            view.render(1, 1, "在线一题", text, shown)
        else
            view.render(deck.index, deck.count, deck.title, deck:face(), deck.revealed, deck.mastered)
        end
    end

    local function move(step, selected)
        if busy then return end
        busy = true
        generation += 1
        if fetching then await("http.cancel", "index") end
        view.loading()
        if version then step = 0 end
        if deck:load(step, selected) then
            version = nil
            draw()
            view.status("", false)
        else
            if deck.index then draw() end
            view.status("本地读写失败，请重试", false)
        end
        busy = false
    end

    local function catalog()
        if busy then return end
        busy = true
        generation += 1
        if fetching then await("http.cancel", "index") end
        view.status("", false)
        local selected, reason = await("page.open", "catalog", deck.index)
        busy = false
        if selected then
            move(0, selected)
        elseif reason ~= "cancelled" then
            view.status("目录暂时无法打开", false)
        end
    end

    local function master()
        if busy or version or not deck.index then return end
        busy = true
        if deck:toggle() then
            draw()
            if not fetching then view.status("", false) end
        else
            view.status("未能保存掌握状态", fetching)
        end
        busy = false
    end

    local function online()
        if fetching then
            await("http.cancel", "index")
            return
        end
        if busy then return end
        fetching = true
        local started = generation
        view.status("正在读取 Lua 官网目录…", true)
        local body, reason, status, attempts = await("http.get", "index")
        fetching = false
        if started ~= generation then return end
        local value = nil
        if body then
            value = latest(body)
            if not value then reason = "format" end
        end
        if value then
            shown = false
            version = value
            draw()
            view.status("来源 lua.org · 上一张或下一张返回本地", false)
        elseif reason == "cancelled" then
            view.status("请求已取消，可重新获取", false)
        elseif reason == "http" then
            view.status("官网返回 " .. status .. "，稍后可重试", false)
        elseif reason == "format" then
            view.status("目录格式有变化，未找到版本号", false)
        else
            view.status("暂时无法连接，已尝试 " .. (attempts or 0) .. " 次", false)
        end
    end

    view.bind(function()
        if busy then return end
        if version then shown = not shown
        else deck.revealed = not deck.revealed end
        draw()
    end, function() move(-1) end, function() move(1) end, online, catalog, master)
    local restored = await("page.restored")
    move(0, restored)
end
