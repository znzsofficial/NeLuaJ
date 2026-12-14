local function openPreferences()
  return activity.getSharedPreferences({{packageNameLua}} .. ".settings", 0)
end
local M = {}

local function read(preferences)
  return {
    friendly = preferences.getBoolean("friendly", true),
    large = preferences.getBoolean("large", false),
  }
end

local function write(preferences, settings)
  local editor = preferences.edit()
  editor.putBoolean("friendly", settings.friendly)
  editor.putBoolean("large", settings.large)
  return editor.commit()
end

function M.load()
  local ok, result = pcall(function() return read(openPreferences()) end)
  if not ok then return nil, result end
  return result
end

function M.save(settings)
  local ok, result = pcall(function()
    assert(type(settings) == "table" and type(settings.friendly) == "boolean"
      and type(settings.large) == "boolean", "Invalid settings")
    local preferences = openPreferences()
    local previous = read(preferences)
    local committed, saved = pcall(write, preferences, settings)
    if committed and saved == true then return true end
    -- A failed commit can still publish the attempted values in this process.
    local current = read(preferences)
    if current.friendly == settings.friendly and current.large == settings.large
        and (previous.friendly ~= current.friendly or previous.large ~= current.large) then
      write(preferences, previous)
    end
    return false
  end)
  return ok and result == true
end

return M
