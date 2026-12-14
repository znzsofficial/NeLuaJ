local Screen = require "app.screen"
local Routes = require "app.routes"
local views = Screen.show(require "res.layout.main")

views.open.setOnClickListener(function()
  local message = tostring(views.message.getText()):match("^%s*(.-)%s*$")
  if message == "" then message = res.string.default_message end
  Routes.openDetail(message)
end)
