--!nelua
---@class Settings
---@field title string
local Settings = {}
local settings: Settings? = require("settings")

local function title(value: Settings?): string
    return value?.title ?? "NeLua"
end

return function()
    local count: number = 41
    count += 1
    ui.root("page")
    ui.padding("page", 24, 32)
    ui.label("page", "result", title(settings) .. " / " .. count)
    ui.font("result", 24, "#185B4F", true)
    ui.mount("page")
end
