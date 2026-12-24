--- Homepage data only. Call scan/chooseDirectory on an IO dispatcher, never from a binder.
local M = {}
local Directory = luajava.bindClass("com.nekolaska.home.HomeProjectDirectory")
local InitReader = require "mods.project.InitReader"
local Recent = require "mods.project.RecentProjects"
local cache = {}
local function readRecent(projects, inventory)
  local recent, readError = Recent.list()
  if readError then return nil, readError end
  if #recent == 0 then return {} end
  local selection = inventory.recentSelection()
  local opened = {}
  for _, record in ipairs(recent) do
    local match = selection.include(record.path)
    if match then
      local index = match.index
      local row = index and projects[index + 1]
      opened[#opened + 1] = { path = record.path, name = match.name, appName = row and row.appName,
        pkg = row and row.pkg, openedAt = record.openedAt }
      if selection.full then break end
    end
  end
  return opened
end

function M.scan(root)
  local ok, result = pcall(function()
    -- Passive inspection only. Recovery may move directories and must never race
    -- a live editor from this background scan. The foreground Retry action owns it.
    local persistence = require "mods.project.ProjectPersistence"
    local inspected, journal, detail = pcall(persistence.pendingRename)
    local migration = not inspected and { stage = "exception", error = tostring(journal) }
      or detail or journal
    local inventory = Directory.scan(root)
    if inventory.status ~= "ready" and inventory.status ~= "empty" then return { status = inventory.status } end
    local projects, nextCache = {}, {}
    local order = inventory.displayOrder()
    for index = 0, inventory.count - 1 do
      local entry = inventory.entryAt(index)
      local name = tostring(entry.name)
      local path, stamp = entry.path, entry.legacyStamp
      local info = cache[path]
      if entry.modern or not stamp or not info or info.stamp ~= stamp then
        local fields, _, modern, icon = InitReader.load(path)
        info = { appName = InitReader.field(fields, "app_name"), pkg = InitReader.field(fields, "package_name"),
          stamp = stamp, modern = modern, icon = icon }
      end
      if not info.modern then
        nextCache[path] = info
        info.icon = entry.legacyIcon
      end
      local appName = info.appName ~= "" and info.appName or nil
      if appName then order.setLabel(index, appName) end
      projects[#projects + 1] = { path = path, name = name,
        appName = appName, pkg = info.pkg, mtime = tonumber(entry.mtime) or 0,
        searchText = table.concat({ name, appName or "", info.pkg or "" }, "\n"):lower(),
        icon = info.icon }
    end
    cache = nextCache
    -- Join by inventory index before sorting. History errors must not replace a
    -- successful project scan or a previously rendered recent list.
    local historyOk, recent, recentError = pcall(readRecent, projects, inventory)
    if not historyOk then recent, recentError = nil, tostring(recent) end
    local indices, sorted = order.indices(), {}
    for index = 0, inventory.count - 1 do sorted[index + 1] = projects[indices[index] + 1] end
    return { status = migration and "rename_pending" or (#projects == 0 and "empty" or "ready"),
      projects = sorted, recent = recent, recentError = recentError, migration = migration }
  end)
  return ok and result or { status = "error", error = tostring(result) }
end
function M.filter(projects, query)
  query = tostring(query or ""):lower():match("^%s*(.-)%s*$")
  if query == "" then return projects end -- Treat this result as read-only.
  local out = {}
  for _, row in ipairs(projects) do
    local haystack = row.searchText or table.concat({ row.name or "", row.appName or "", row.pkg or "" }, "\n"):lower()
    if haystack:find(query, 1, true) then out[#out + 1] = row end
  end
  return out
end
function M.chooseDirectory(path)
  local ok, result = pcall(Directory.chooseDirectory, tostring(path or ""))
  return ok and result or nil
end
return M
