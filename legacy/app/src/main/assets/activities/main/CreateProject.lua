-- Public entry point. Functions stay in the caller; navigation returns data only.
local M = {}
function M.show(deps)
  local ok, result = pcall(function()
    local navigation = require "mods.utils.ActivityUtil"
    if deps and deps.openConversation then return navigation.open("project_create", "conversation") end
    return navigation.open("project_create")
  end)
  if (not ok or result == false) and deps and deps.snack then deps.snack(res.string.project_create_failed) end
  return ok and result ~= false
end
return M
