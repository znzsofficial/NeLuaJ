--- Private workspaces grouped by source file, with a separate record for each launch.
local M = {}
local LIMIT = 2 * 1024 * 1024

local function digest(value)
  local alg = luajava.bindClass("java.security.MessageDigest").getInstance("SHA-256")
  local input = luajava.newInstance("java.lang.String", value).getBytes("UTF-8")
  local bytes = alg.digest(input)
  local hex = {}
  for i = 0, 31 do hex[i + 1] = ("%02x"):format(bytes[i] % 256) end
  return table.concat(hex)
end

local function readText(file)
  if not file.exists() then return nil end
  local handle = io.open(tostring(file.getPath()), "rb")
  if not handle then return nil, "read_failed" end
  local ok, text = pcall(handle.read, handle, LIMIT + 1)
  handle:close()
  if not ok or type(text) ~= "string" or #text > LIMIT then return nil, "read_failed" end
  return text
end

local function validSession(session)
  return type(session) == "table" and type(session.version) == "string" and type(session.text) == "string"
end

function M.open(context, path, ticket)
  local File = luajava.bindClass "java.io.File"
  local engine = luajava.kotlinObject "com.nekolaska.io.LuaFileUtil"
  local json = require "json"
  local canonical = tostring(File(path).getCanonicalPath())
  if type(ticket) ~= "string" or ticket == "" then
    ticket = tostring(luajava.bindClass("java.util.UUID").randomUUID())
  end
  local directory = File(File(context.getFilesDir(), "layout-workspaces"), digest(canonical))
  local file = File(directory, digest(ticket) .. ".json")
  local reads = setmetatable({}, { __mode = "k" })
  local store = {}

  local function readRecord(target)
    local text, reason = readText(target)
    if not text then return nil, reason end
    local decoded, record = pcall(json.decode, text)
    if not decoded or type(record) ~= "table" or record.schema ~= 2 or record.path ~= canonical
        or type(record.ticket) ~= "string" or digest(record.ticket) .. ".json" ~= tostring(target.getName())
        or not validSession(record.session) then
      return nil, "invalid_draft"
    end
    reads[record] = { file = target, text = text }
    return record
  end

  --- An editor receiving a result may only use the record for that exact ticket.
  function store.read(exact)
    local record, reason = readRecord(file)
    if record or reason or exact or not directory.exists() then return record, reason end
    local children = directory.listFiles()
    if not children then return nil, "read_failed" end
    local drafts = {}
    for index = 0, #children - 1 do
      local child = children[index]
      local name = tostring(child.getName())
      if name:match("^%x+%.json$") and child.isFile() then
        drafts[#drafts + 1] = { file = child, name = name, modified = child.lastModified() }
      end
    end
    table.sort(drafts, function(a, b)
      if a.modified == b.modified then return a.name < b.name end
      return a.modified > b.modified
    end)
    for _, draft in ipairs(drafts) do
      local previous, err = readRecord(draft.file)
      if previous then return previous end
      reason = reason or err
    end
    return nil, reason
  end

  function store.write(session, ui)
    if not validSession(session) then return false end
    local record = { schema = 2, path = canonical, ticket = ticket, session = session, ui = ui }
    local ok, text = pcall(json.encode, record)
    if not ok or type(text) ~= "string" then return false end
    if #text > LIMIT then
      -- Prefer the current edits and the unapplied field to older undo entries.
      if type(session.history) ~= "table" or not session.history[session.cursor] then return false end
      local reduced = {}
      for k, v in pairs(session) do reduced[k] = v end
      reduced.history, reduced.cursor = { session.history[session.cursor] }, 1
      if type(session.diagnostics) == "table" then reduced.diagnostics = { session.diagnostics[session.cursor] } end
      record.session = reduced
      ok, text = pcall(json.encode, record)
      if not ok or type(text) ~= "string" or #text > LIMIT then return false end
    end
    return engine.replaceText(tostring(file.getPath()), text) == true
  end

  --- Callbacks run on the UI thread. Validate the selected record immediately before deletion.
  function store.clear(record)
    if not record then
      local reason
      record, reason = readRecord(file)
      if not record then return reason == nil, reason end
    end
    local expected = reads[record]
    if not expected then return false, "draft_changed" end
    local text, reason = readText(expected.file)
    if not text then return reason == nil, reason end
    if text ~= expected.text then return false, "draft_changed" end
    return expected.file.delete() == true
  end

  return store
end

return M
