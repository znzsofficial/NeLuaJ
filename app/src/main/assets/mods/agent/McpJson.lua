--- Strict JSON decoding for MCP. Keep JSON number tokens for exact header
--- mirroring, and keep null and array/object distinct while checking a response.
local M = {}
local array, number, null = {}, {}, {}
M.null = null
M.ARGUMENT_LIMIT = 1024 * 1024

function M.isObject(value)
  return type(value) == "table" and value ~= null and getmetatable(value) == nil
end

function M.isArray(value)
  return type(value) == "table" and getmetatable(value) == array
end

local escapes = { ['"'] = '"', ['\\'] = '\\', ['/'] = '/', b = '\b', f = '\f', n = '\n', r = '\r', t = '\t' }

local function utf8(code)
  if code <= 0x7f then return string.char(code) end
  if code <= 0x7ff then return string.char(0xc0 + math.floor(code / 64), 0x80 + code % 64) end
  if code <= 0xffff then
    return string.char(0xe0 + math.floor(code / 4096), 0x80 + math.floor(code / 64) % 64, 0x80 + code % 64)
  end
  return string.char(0xf0 + math.floor(code / 262144), 0x80 + math.floor(code / 4096) % 64,
    0x80 + math.floor(code / 64) % 64, 0x80 + code % 64)
end

local function invalid() error("MCP_INVALID_JSON", 0) end

local function checkUtf8(text)
  local index = 1
  while true do
    local start = text:find("[\128-\255]", index)
    if not start then return end
    local first, second = text:byte(start, start + 1)
    local count = first < 0xe0 and 2 or (first < 0xf0 and 3 or 4)
    if first < 0xc2 or first > 0xf4 or not second
        or (first == 0xe0 and second < 0xa0) or (first == 0xed and second > 0x9f)
        or (first == 0xf0 and second < 0x90) or (first == 0xf4 and second > 0x8f) then invalid() end
    for offset = 1, count - 1 do
      local byte = text:byte(start + offset)
      if not byte or byte < 0x80 or byte > 0xbf then invalid() end
    end
    index = start + count
  end
end

local function parse(text, keepNumbers)
  checkUtf8(text)
  local pos = 1
  local function skipSpace()
    local _, last = text:find("^[ \r\n\t]*", pos)
    pos = last + 1
  end
  local function unicode()
    local digits = text:sub(pos, pos + 3)
    if not digits:match("^%x%x%x%x$") then invalid() end
    pos = pos + 4
    return tonumber(digits, 16)
  end
  local function quoted()
    local parts = {}
    pos = pos + 1
    while true do
      local mark = text:find('["\\%z\1-\31]', pos)
      if not mark then invalid() end
      parts[#parts + 1] = text:sub(pos, mark - 1)
      local char = text:sub(mark, mark)
      pos = mark + 1
      if char == '"' then return table.concat(parts) end
      if char ~= '\\' then invalid() end
      local escape = text:sub(pos, pos)
      pos = pos + 1
      if escape == 'u' then
        local code = unicode()
        if code >= 0xd800 and code <= 0xdbff then
          if text:sub(pos, pos + 1) ~= '\\u' then invalid() end
          pos = pos + 2
          local low = unicode()
          if low < 0xdc00 or low > 0xdfff then invalid() end
          code = 0x10000 + (code - 0xd800) * 1024 + low - 0xdc00
        elseif code >= 0xdc00 and code <= 0xdfff then invalid() end
        parts[#parts + 1] = utf8(code)
      elseif escapes[escape] then
        parts[#parts + 1] = escapes[escape]
      else invalid() end
    end
  end
  local function numeric()
    local first = pos
    if text:sub(pos, pos) == '-' then pos = pos + 1 end
    local whole = text:match("^[1-9]%d*", pos) or text:match("^0", pos)
    if not whole then invalid() end
    pos = pos + #whole
    if text:sub(pos, pos) == '.' then
      local fraction = text:match("^%.%d+", pos)
      if not fraction then invalid() end
      pos = pos + #fraction
    end
    if text:sub(pos, pos):match("[eE]") then
      local exponent = text:match("^[eE][+%-]?%d+", pos)
      if not exponent then invalid() end
      pos = pos + #exponent
    end
    local token = text:sub(first, pos - 1)
    if keepNumbers then return setmetatable({ token = token }, number) end
    local value = tonumber(token)
    if not value or value == math.huge or value == -math.huge then invalid() end
    return value
  end
  local value
  local function container(isArray, depth)
    local out = isArray and setmetatable({}, array) or {}
    local close = isArray and ']' or '}'
    pos = pos + 1
    skipSpace()
    if text:sub(pos, pos) == close then pos = pos + 1; return out end
    while true do
      if isArray then
        out[#out + 1] = value(depth + 1)
      else
        if text:sub(pos, pos) ~= '"' then invalid() end
        local key = quoted()
        skipSpace()
        if text:sub(pos, pos) ~= ':' or out[key] ~= nil then invalid() end
        pos = pos + 1
        out[key] = value(depth + 1)
      end
      skipSpace()
      local separator = text:sub(pos, pos)
      pos = pos + 1
      if separator == close then return out end
      if separator ~= ',' then invalid() end
      skipSpace()
    end
  end
  function value(depth)
    if depth > 64 then invalid() end
    skipSpace()
    local char = text:sub(pos, pos)
    if char == '{' or char == '[' then return container(char == '[', depth) end
    if char == '"' then return quoted() end
    if char == '-' or char:match("%d") then return numeric() end
    if text:sub(pos, pos + 3) == 'null' then pos = pos + 4; return null end
    if text:sub(pos, pos + 3) == 'true' then pos = pos + 4; return true end
    if text:sub(pos, pos + 4) == 'false' then pos = pos + 5; return false end
    invalid()
  end
  local decoded = value(0)
  skipSpace()
  if pos <= #text then invalid() end
  return decoded
end

function M.decode(text, limit, keepNumbers)
  if type(text) ~= "string" or #text > limit then return nil end
  local ok, value = pcall(parse, text, keepNumbers)
  if ok then return value end
end

-- A comparison key only: retain exact number tokens and JSON types, sort
-- object members at every depth, and leave array order and the wire JSON alone.
function M.argumentKey(text)
  local root = M.decode(text, M.ARGUMENT_LIMIT, true)
  if not M.isObject(root) then return nil end
  local parts = {}
  local function addToken(tag, token)
    parts[#parts + 1] = tag .. #token .. ":" .. token
  end
  local function append(value)
    if value == null then
      parts[#parts + 1] = "n"
    elseif type(value) == "boolean" then
      parts[#parts + 1] = value and "t" or "f"
    elseif type(value) == "string" then
      addToken("s", value)
    elseif getmetatable(value) == number then
      addToken("d", value.token)
    elseif M.isArray(value) then
      parts[#parts + 1] = "["
      for _, item in ipairs(value) do append(item) end
      parts[#parts + 1] = "]"
    else
      local keys = {}
      for key in pairs(value) do keys[#keys + 1] = key end
      table.sort(keys)
      parts[#parts + 1] = "{"
      for _, key in ipairs(keys) do
        addToken("s", key)
        append(value[key])
      end
      parts[#parts + 1] = "}"
    end
  end
  append(root)
  return table.concat(parts)
end

function M.safeInteger(value)
  if type(value) == "number" then
    if value >= -9007199254740991 and value <= 9007199254740991 and value == math.floor(value) then
      return string.format("%.0f", value == 0 and 0 or value)
    end
    return nil
  end
  if getmetatable(value) ~= number then return nil end
  local sign, whole, fraction, exponent = value.token:match("^(%-?)(%d+)%.?(%d*)[eE]?(.*)$")
  local digits = (whole .. fraction):gsub("^0+", "")
  if digits == "" then return "0" end
  local shift = (tonumber(exponent) or 0) - #fraction
  local length = #digits + shift
  if length < 1 or length > 16 then return nil end
  if shift < 0 then
    if digits:sub(length + 1):find("[^0]") then return nil end
    digits = digits:sub(1, length)
  else
    digits = digits .. string.rep("0", shift)
  end
  if length == 16 and digits > "9007199254740991" then return nil end
  return sign .. digits
end

-- The app encoder takes Lua tables. Preserve its existing conversion for
-- published schemas and result text; raw tool arguments bypass it entirely.
function M.toLua(value)
  if value == null then return nil end
  if type(value) ~= "table" then return value end
  local out = {}
  for key, item in pairs(value) do out[key] = M.toLua(item) end
  return out
end

return M
