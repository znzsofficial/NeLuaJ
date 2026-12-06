local Screen = require "app.screen"
local layout = require "res.layout.main"

-- Edit name_hint in res/string/init.lua or res/string/zh.lua to change the input hint.
-- Edit app_name in init.lua to rename the app.
local views = Screen.show(layout)

-- Use the MaterialButton's themed icon tint, not a background replacement.
local AndroidR = luajava.bindClass "android.R"
local clear = views.clear
clear.setIcon(activity.getDrawable(AndroidR.drawable.ic_menu_close_clear_cancel))
-- Pass translated labels verbatim; layout attributes also parse values such as "100%".
local clearLabel = res.string.clear_action
clear.setContentDescription(clearLabel)
clear.setTooltipText(clearLabel)

views.submit.setOnClickListener(function()
  local name = tostring(views.name.getText()):match("^%s*(.-)%s*$")
  if name == "" then
    views.nameBox.setError(res.string.name_required)
    views.name.requestFocus()
    return
  end
  if utf8.len(name) > 40 then
    views.nameBox.setError(res.string.name_too_long)
    views.name.requestFocus()
    return
  end
  views.nameBox.setError(nil)
  views.result.setText(res.string.greeting_prefix .. name .. "!")
end)

clear.setOnClickListener(function()
  views.name.setText("")
  views.nameBox.setError(nil)
  views.result.setText("")
  views.name.requestFocus()
end)
