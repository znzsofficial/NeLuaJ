--- Passive project metadata for the list and project menu.
local _M = {}
local aliases = { appname = "app_name", version_name = "ver_name", version_code = "ver_code",
  debugmode = "debug_mode", theme = "NeLuaJ_Theme" }

local File, Config
function _M.hasConfig(path)
  if not luajava or not luajava.bindClass then return false end
  Config = Config or luajava.bindClass("com.nekolaska.editor.NeLuaConfig")
  return Config.present(path)
end

-- Compare only for the details sheet. Never merge values or evaluate init.lua.
local function compareLegacy(path, values)
  File = File or luajava.bindClass("java.io.File")
  if not File(path .. "/init.lua").isFile() then return end
  local old = require("mods.project.InitLuaUtil").explicitMetadata(path).values
  if not old then return end
  local differences = {}
  for _, key in ipairs({ "app_name", "package_name", "ver_name", "ver_code" }) do
    local current, previous = _M.field(values, key), _M.field(old, key)
    if current and previous and current ~= previous then
      differences[#differences + 1] = key .. " · " .. current .. " ≠ " .. previous
    end
  end
  if #differences > 0 then
    return { detail = "nelua.json ≠ init.lua\n" .. table.concat(differences, "\n") }
  end
end

function _M.load(path, compare)
  if _M.hasConfig(path) then
    local ok, config = pcall(Config.read, path)
    if not ok or not config or config.error then
      local reason = ok and config and config.error or config
      return {}, { detail = tostring(reason or "nelua.json · —"),
        line = ok and config and config.line or nil }, true
    end
    local values = { app_name = config.appName, package_name = config.packageName,
      ver_name = config.versionName, ver_code = config.versionCode }
    return values, compare and compareLegacy(path, values) or nil, true, config.icon
  end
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
