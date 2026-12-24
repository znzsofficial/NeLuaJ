--- Checkpoint evidence is local to a conversation; only summary/through and
--- separately verified, relative file facts belong in an outgoing context.
local _M = { VERSION = 1 }
local maxSummaryBytes = 16384
local maxFileCandidates = 8
local uuidClass, digestClass
local fallbackId = tostring({})
local fallbackSequence = 0

function _M.newRevision()
  local ok, value = pcall(function()
    uuidClass = uuidClass or luajava.bindClass("java.util.UUID")
    local uuid = uuidClass.randomUUID()
    return uuid and tostring(uuid)
  end)
  if ok and value then return value end
  -- Plain Lua hosts may exercise the store without the Java bridge.
  fallbackSequence = fallbackSequence + 1
  return tostring(os.time()) .. ":" .. fallbackId .. ":" .. fallbackSequence
end

local function isRevision(value)
  return type(value) == "string" and value ~= "" and #value <= 128
end

local function isVersion(value)
  return type(value) == "string" and #value == 64 and value:match("^[0-9a-f]+$") ~= nil
end

local function isIndex(value)
  return type(value) == "number" and value >= 1 and value % 1 == 0
end

function _M.isCandidate(candidate)
  return type(candidate) == "table" and isIndex(candidate.through)
    and type(candidate.summary) == "string" and #candidate.summary <= maxSummaryBytes
    and candidate.summary:find("%S") ~= nil
end

local function requestErrorField(key)
  return key == "request_error" or key == "request_error_kind"
end

--- Request error cards are independent of historical evidence.
local function sameValue(a, b, message)
  if a == b then return true end
  if type(a) ~= "table" or type(b) ~= "table" then return false end
  for key, value in pairs(a) do
    if not (message and requestErrorField(key)) and not sameValue(value, b[key]) then return false end
  end
  for key in pairs(b) do
    if not (message and requestErrorField(key)) and a[key] == nil then return false end
  end
  return true
end

function _M.commonPrefix(a, b, limit)
  if type(a) ~= "table" or type(b) ~= "table" then return 0 end
  local count = math.min(#a, #b, limit or math.huge)
  for index = 1, count do
    if type(a[index]) ~= "table" or not sameValue(a[index], b[index], true) then return index - 1 end
  end
  return count
end

--- A covered prefix has no orphan, duplicate or unpaired tool result. Its
--- suffix starts at a real user turn, so the newest real user stays outside.
function _M.validCoverage(history, through)
  if not isIndex(through) or type(history) ~= "table" or through >= #history then return false end
  local nextMessage = history[through + 1]
  if type(nextMessage) ~= "table" or nextMessage.role ~= "user" or nextMessage.compressed_summary then return false end
  local pending, remaining, legacyCall = {}, 0, nil
  for index = 1, through do
    local message = history[index]
    if type(message) ~= "table" then return false end
    if message.role == "tool" then
      local id = message.tool_call_id
      if not pending[id] then return false end
      pending[id] = false
      remaining = remaining - 1
    elseif message.role == "function" then
      if not legacyCall or message.name ~= legacyCall then return false end
      legacyCall = nil
    else
      if remaining ~= 0 or legacyCall then return false end
      pending = {}
      if message.role == "assistant" and message.tool_calls ~= nil then
        if type(message.tool_calls) ~= "table" or message.function_call ~= nil then return false end
        for slot, call in pairs(message.tool_calls) do
          local id = type(call) == "table" and call.id or nil
          if not isIndex(slot) or slot > #message.tool_calls
              or type(id) ~= "string" or id == "" or pending[id] ~= nil then return false end
          pending[id] = true
          remaining = remaining + 1
        end
        if remaining ~= #message.tool_calls then return false end
      elseif message.role == "assistant" and message.function_call ~= nil then
        local call = message.function_call
        if type(call) ~= "table" or type(call.name) ~= "string" or call.name == "" then return false end
        legacyCall = call.name
      elseif message.role ~= "assistant" and message.role ~= "user" and message.role ~= "system" then
        return false
      end
    end
  end
  return remaining == 0 and legacyCall == nil
end

local function encodeValue(out, value, active, message)
  local kind = type(value)
  if kind == "boolean" then
    out[#out + 1] = value and "t" or "f"
  elseif kind == "string" or kind == "number" then
    local text = value
    if kind == "number" then
      if value ~= value or math.abs(value) == math.huge then error("invalid evidence number") end
      text = value == 0 and "0" or string.format("%.17g", value)
    end
    out[#out + 1] = kind:sub(1, 1) .. #text .. ":" .. text
  elseif kind == "table" and not active[value] then
    local keys = {}
    for key in pairs(value) do
      if not (message and requestErrorField(key)) then
        if type(key) ~= "string" and type(key) ~= "number" then error("invalid evidence key") end
        keys[#keys + 1] = key
      end
    end
    table.sort(keys, function(a, b)
      if type(a) == type(b) then return a < b end
      return type(a) == "number"
    end)
    active[value] = true
    out[#out + 1] = "{" .. #keys .. ":"
    for _, key in ipairs(keys) do
      encodeValue(out, key, active)
      encodeValue(out, value[key], active)
    end
    out[#out + 1] = "}"
    active[value] = nil
  else
    error("unsupported checkpoint evidence")
  end
end

function _M.fingerprint(history, through)
  local ok, digest = pcall(function()
    local out = { "compaction-v1:" .. through .. ":" }
    for index = 1, through do encodeValue(out, history[index], {}, true) end
    local encoded = table.concat(out)
    local javaText = luajava.newInstance("java.lang.String", encoded)
    -- Reject byte sequences the host cannot round-trip rather than hashing a
    -- replacement character and using it as evidence for different bytes.
    if tostring(javaText) ~= encoded then return nil end
    digestClass = digestClass or luajava.bindClass("java.security.MessageDigest")
    local bytes = digestClass.getInstance("SHA-256").digest(javaText.getBytes("UTF-8"))
    local hex = {}
    for index = 0, 31 do hex[index + 1] = string.format("%02x", bytes[index] % 256) end
    return table.concat(hex)
  end)
  return ok and digest or nil
end

--- A cut changes the revision of every prefix reaching that index. Appends
--- leave earlier revisions alone; deleting and later restoring bytes does not
--- revive the old revision. Keep only cuts that still describe the source.
function _M.source(record)
  local source = record.checkpointSource
  if source == nil then return { scope = "legacy", cuts = {} } end
  if type(source) ~= "table" or not isRevision(source.scope) or type(source.cuts) ~= "table"
      or (source.published ~= nil and not isRevision(source.published)) then return nil end
  local previous, count = 0, 0
  for index in pairs(source.cuts) do
    if not isIndex(index) or index > #source.cuts then return nil end
    count = count + 1
  end
  if count ~= #source.cuts then return nil end
  for _, cut in ipairs(source.cuts) do
    if type(cut) ~= "table" or not isIndex(cut.from) or cut.from <= previous
        or not isRevision(cut.revision) then return nil end
    previous = cut.from
  end
  return source
end

function _M.sourceRevision(source, through)
  for index = #source.cuts, 1, -1 do
    local cut = source.cuts[index]
    if cut.from <= through then return cut.revision end
  end
  return source.scope
end

function _M.validRevision(checkpoint, record, source)
  return _M.isCandidate(checkpoint) and checkpoint.version == _M.VERSION
    and checkpoint.id == record.id and checkpoint.projectPath == record.projectPath
    and isRevision(checkpoint.revision) and checkpoint.revision == source.published
    and checkpoint.scope == source.scope
    and checkpoint.sourceRevision == _M.sourceRevision(source, checkpoint.through)
    and isVersion(checkpoint.fingerprint)
end

function _M.matchesPrefix(checkpoint, id, path, messages)
  return _M.isCandidate(checkpoint) and checkpoint.version == _M.VERSION
    and checkpoint.id == id and checkpoint.projectPath == path and isRevision(checkpoint.revision)
    and isVersion(checkpoint.fingerprint) and type(messages) == "table" and checkpoint.through <= #messages
    and checkpoint.fingerprint == _M.fingerprint(messages, checkpoint.through)
end

function _M.verified(record)
  local source = _M.source(record)
  local checkpoint = record.checkpoint
  if source and _M.validRevision(checkpoint, record, source)
      and _M.validCoverage(record.messages, checkpoint.through)
      and _M.matchesPrefix(checkpoint, record.id, record.projectPath, record.messages) then
    return {
      version = checkpoint.version, id = checkpoint.id, projectPath = checkpoint.projectPath,
      scope = checkpoint.scope, revision = checkpoint.revision, sourceRevision = checkpoint.sourceRevision,
      fingerprint = checkpoint.fingerprint, summary = checkpoint.summary, through = checkpoint.through,
      facts = _M.confirmedFacts(record.messages, checkpoint.through, record.projectPath, checkpoint.facts),
    }
  end
end

local function relativePath(path, root)
  if type(path) ~= "string" or path:find("[%c\\:]") then return nil end
  if type(root) ~= "string" or root:sub(1, 1) ~= "/" then return nil end
  local prefix = root == "/" and root or root .. "/"
  if path:sub(1, #prefix) ~= prefix then return nil end
  local relative = path:sub(#prefix + 1)
  if relative == "" or relative:sub(1, 1) == "/" or relative:sub(-1) == "/"
      or relative:find("//", 1, true) then return nil end
  for part in relative:gmatch("[^/]+") do
    if part == "." or part == ".." then return nil end
  end
  return relative
end

--- Only historical candidates. Recheck the current project, transaction state
--- and on-disk version before including any of them in a model request.
function _M.fileCandidates(history, through, projectPath)
  if not _M.validCoverage(history, through) then return {} end
  local latest, sequence = {}, 0
  local function remember(path, version, state)
    local relative = relativePath(path, projectPath)
    if relative and isVersion(version) and (state == "file" or state == "missing") then
      sequence = sequence + 1
      latest[relative] = { path = relative, version = version, state = state, order = sequence }
    end
  end
  local function committed(result)
    if type(result) ~= "table" or result.scopeId ~= projectPath or result.outcome ~= "committed"
        or result.commitState ~= "COMMITTED" or type(result.changes) ~= "table" then return end
    for _, change in ipairs(result.changes) do
      if type(change) == "table" then remember(change.path, change.afterVersion, change.afterKind) end
    end
  end
  local readCalls = {}
  for index = 1, through do
    local message = history[index]
    if message.role ~= "tool" and message.role ~= "function" then
      readCalls = {}
      for _, call in ipairs(message.role == "assistant" and message.tool_calls or {}) do
        local fn = call["function"]
        if type(fn) == "table" and fn.name == "read_file" then readCalls[call.id] = true end
      end
    else
      committed(message.file_result)
      for _, child in ipairs(type(message.child_file_results) == "table" and message.child_file_results or {}) do
        if type(child) == "table" then committed(child.file_result) end
      end
      local read = message.file_read
      local wasRead = readCalls[message.tool_call_id] or (message.role == "function" and message.name == "read_file")
      if wasRead and message.tool_ok == true and type(read) == "table"
          and read.scopeId == projectPath and read.kind == "file" then
        remember(read.path, read.version, read.kind)
      end
    end
  end
  local ordered, candidates = {}, {}
  for _, item in pairs(latest) do ordered[#ordered + 1] = item end
  table.sort(ordered, function(a, b) return a.order > b.order end)
  for index = 1, math.min(#ordered, maxFileCandidates) do
    local item = ordered[index]
    candidates[#candidates + 1] = { path = item.path, version = item.version, state = item.state }
  end
  return candidates
end

--- Retain only a bounded subset of the historical candidates that the caller
--- verified. The returned values are projected from history, not caller data.
function _M.confirmedFacts(history, through, projectPath, verified)
  if type(verified) ~= "table" or #verified == 0 then return nil end
  local candidates, facts = {}, {}
  for _, item in ipairs(_M.fileCandidates(history, through, projectPath)) do candidates[item.path] = item end
  for index = 1, math.min(#verified, maxFileCandidates) do
    local observed = verified[index]
    local known = type(observed) == "table" and type(observed.path) == "string" and candidates[observed.path]
    if known and known.version == observed.version and known.state == observed.state then
      facts[#facts + 1] = known
      candidates[known.path] = nil
    end
  end
  return #facts > 0 and facts or nil
end

--- The observer must withhold results when project/transaction state is not
--- safe, and use the same version algorithm as the historical result.
function _M.fileFacts(history, through, projectPath, observe)
  local facts = {}
  if type(observe) ~= "function" then return facts end
  for _, item in ipairs(_M.fileCandidates(history, through, projectPath)) do
    local ok, current = pcall(observe, item.path)
    if ok and type(current) == "table" and current.version == item.version and current.kind == item.state then
      facts[#facts + 1] = item
    end
  end
  return facts
end

return _M
