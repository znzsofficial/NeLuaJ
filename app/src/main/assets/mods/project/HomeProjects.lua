--- Homepage data only. Call scan/chooseDirectory on an IO dispatcher, never from a binder.
local M = {}
local File = luajava.bindClass("java.io.File")
local Util = luajava.kotlinObject("com.nekolaska.io.LuaFileUtil")
local InitReader = require "mods.project.InitReader"
local Recent = require "mods.project.RecentProjects"
local cache = {}
-- Match the full staging name used by templates/FileWriter.lua.
local hex4 = "%x%x%x%x"
local stagingName = "^%.neluaj%-stage%-" .. table.concat({ hex4:rep(2), hex4, hex4, hex4, hex4:rep(3) }, "%-") .. "$"

local function readRecent(projects, prefix)
  local recent, readError = Recent.list()
  if readError then return nil, readError end
  local byPath = {}
  for _, row in ipairs(projects) do byPath[row.path] = row end
  local opened = {}
  for _, record in ipairs(recent) do
    local row = byPath[record.path]
    if row then
      opened[#opened + 1] = { path = row.path, name = row.name, appName = row.appName,
        pkg = row.pkg, openedAt = record.openedAt }
    else
      local stage = record.path:sub(1, #prefix) == prefix and record.path:sub(#prefix + 1):match(stagingName)
      if not stage and File(record.path).isDirectory() then
        opened[#opened + 1] = { path = record.path, name = record.path:match("[^/]+$") or record.path,
          openedAt = record.openedAt }
      end
    end
    if #opened == 5 then break end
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
    local dir = File(root)
    if not dir.exists() then return { status = "error", projects = nil } end
    if not dir.isDirectory() then return { status = "root_not_directory" } end
    -- A failed directory read isn't an empty project folder.
    if not dir.canRead() or dir.listFiles() == nil then return { status = "error" } end
    local entries = Util.listMeta(root)
    if type(entries) ~= "table" then return { status = "error" } end
    local projects, nextCache = {}, {}
    local prefix = root:gsub("/+$", "") .. "/"
    for _, entry in ipairs(entries) do
      local name = tostring(entry.name)
      if entry.isDir and not name:match(stagingName) then
        local path = prefix .. name
        local mtime = tonumber(Util.lastModified(path .. "/init.lua")) or 0
        local info = cache[path]
        if not info or info.mtime ~= mtime or mtime == 0 then
          local fields = InitReader.readFields(path, { "app_name", "package_name" }) or {}
          info = { appName = fields.app_name, pkg = fields.package_name, mtime = mtime }
        end
        nextCache[path] = info
        local appName = info.appName ~= "" and info.appName or nil
        projects[#projects + 1] = { path = path, name = name,
          appName = appName, pkg = info.pkg, mtime = tonumber(entry.mtime) or 0,
          sortName = (appName or name):lower(),
          searchText = table.concat({ name, appName or "", info.pkg or "" }, "\n"):lower(),
          icon = File(path .. "/icon.png").isFile() and (path .. "/icon.png") or nil }
      end
    end
    cache = nextCache
    table.sort(projects, function(a, b)
      if a.sortName == b.sortName then return a.path < b.path end
      return a.sortName < b.sortName
    end)
    -- History is a separate source. An unreadable or corrupt history must not
    -- replace a successful project scan or a previously rendered recent list.
    local historyOk, recent, recentError = pcall(readRecent, projects, prefix)
    if not historyOk then recent, recentError = nil, tostring(recent) end
    return { status = migration and "rename_pending" or (#projects == 0 and "empty" or "ready"),
      projects = projects, recent = recent, recentError = recentError, migration = migration }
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
  local ok, result = pcall(function()
    path = tostring(path or ""):match("^%s*(.-)%s*$")
    if path:sub(1, 1) ~= "/" or path:find("[\r\n]") then return nil end
    local dir = File(path)
    if not dir.isDirectory() or not dir.canRead() or dir.listFiles() == nil then return nil end
    return tostring(dir.getCanonicalPath())
  end)
  return ok and result or nil
end
return M
