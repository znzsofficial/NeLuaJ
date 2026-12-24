local layout = require("res.layout.main")
local views = screen.show(layout, "填写资料")

local function reject(message)
    views.name.setError(message)
    views.name.requestFocus()
end

views.submit.onClick = function()
    local text = views.name.getText().toString()
    local name = string.match(text, "^%s*(.-)%s*$")
    if name == "" then
        reject("请输入姓名")
        return
    end
    if utf8.len(name) > 40 then
        reject("姓名不能超过 40 个字符")
        return
    end
    views.name.setError(nil)
    views.name.text = name
    views.result.text = "你好，" .. name .. "！"
    views.name.enabled = false
    views.submit.enabled = false
end

views.clear.onClick = function()
    views.name.enabled = true
    views.submit.enabled = true
    views.name.text = ""
    views.name.setError(nil)
    views.result.text = ""
    views.name.requestFocus()
end
