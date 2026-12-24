--- Keep the existing LuaKV location even when a caller changes its root.
local KV = require "mods.utils.LuaKV"
local History = luajava.bindClass("com.nekolaska.home.HomeProjectHistory")
local M = {}

local function store()
  return History(KV.nsPath("home") .. "/recent-projects.json")
end

function M.list()
  local snapshot = store().list()
  if snapshot.error then return {}, snapshot.error end
  local rows = {}
  for index = 0, snapshot.count - 1 do
    local row = snapshot.recordAt(index)
    rows[index + 1] = { path = row.path, openedAt = row.openedAt }
  end
  return rows
end

function M.record(path, openedAt)
  local history, failure = store()
  if tonumber(openedAt) then failure = history.record(tostring(path or ""), tonumber(openedAt))
  else failure = history.record(tostring(path or "")) end
  return failure == nil, failure
end

function M.rename(oldPath, newPath)
  local failure = store().rename(tostring(oldPath or ""), tostring(newPath or ""))
  return failure == nil, failure
end

return M
