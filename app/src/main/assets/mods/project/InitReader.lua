--- Passive project metadata for the list and project menu.
local _M = {}
local aliases = { appname = "app_name", version_name = "ver_name", version_code = "ver_code",
  debugmode = "debug_mode", theme = "NeLuaJ_Theme" }

function _M.load(path)
  local result = require("mods.project.InitLuaUtil").summary(path)
  if result.ok then return result.values, result.diagnostics and result.diagnostics[1] end
  return result.values, result.issue
end

function _M.field(init, key, fallback)
  local value = init and init[aliases[key] or key]
  if value ~= nil and value ~= "" then return tostring(value) end
  return fallback
end

function _M.readFields(path, keys)
  local init = _M.load(path)
  if not init then return nil end
  local result = {}
  for _, key in ipairs(keys) do result[key] = _M.field(init, key) end
  return result
end

function _M.readField(path, key)
  local init = _M.load(path)
  return _M.field(init, key)
end

return _M
