-- Check the syntax of already-decoded UTF-8 without parsing JSON into Lua values.
local MAX_DEPTH = 64
local PREVIEW_BYTES = 640
local M = {}

local function invalid()
  error("invalid_json", 0)
end

local function check(text)
  local pos = text:sub(1, 3) == "\239\187\191" and 4 or 1 -- optional UTF-8 BOM

  local function skipSpace()
    local _, last = text:find("^[ \t\r\n]*", pos)
    pos = last + 1
  end

  local function peek()
    return text:sub(pos, pos)
  end

  local function consume(char)
    if peek() ~= char then invalid() end
    pos = pos + 1
  end

  local function quoted()
    consume('"')
    while true do
      local mark = text:find('["\\%z\1-\31]', pos)
      if not mark then invalid() end
      pos = mark + 1
      local char = text:sub(mark, mark)
      if char == '"' then return end
      if char ~= '\\' then invalid() end
      local escape = peek()
      if escape == "u" then
        if not text:sub(pos + 1, pos + 4):match("^%x%x%x%x$") then invalid() end
        pos = pos + 5
      else
        if not escape:match('^["\\/bfnrt]$') then invalid() end
        pos = pos + 1
      end
    end
  end

  local function number()
    local whole = text:match("^%-?[1-9]%d*", pos) or text:match("^%-?0", pos)
    if not whole then invalid() end
    pos = pos + #whole
    if peek() == "." then
      local fraction = text:match("^%.%d+", pos)
      if not fraction then invalid() end
      pos = pos + #fraction
    end
    if peek():match("[eE]") then
      local exponent = text:match("^[eE][+%-]?%d+", pos)
      if not exponent then invalid() end
      pos = pos + #exponent
    end
  end

  local value
  local function container(isObject, depth)
    if depth > MAX_DEPTH then error("too_deep", 0) end
    local close = isObject and "}" or "]"
    pos = pos + 1
    skipSpace()
    if peek() ~= close then
      while true do
        if isObject then
          quoted()
          skipSpace()
          consume(":")
        end
        value(depth)
        skipSpace()
        if peek() ~= "," then break end
        pos = pos + 1
        skipSpace()
      end
    end
    consume(close)
  end

  local literals = { t = "true", f = "false", n = "null" }
  function value(depth)
    skipSpace()
    local char = peek()
    if char == "{" or char == "[" then
      container(char == "{", depth + 1)
      return char == "{" and "type_object" or "type_array"
    elseif char == '"' then
      quoted()
      return "type_string"
    elseif char == "-" or char:match("%d") then
      number()
      return "type_number"
    end

    local literal = literals[char]
    if not literal or text:sub(pos, pos + #literal - 1) ~= literal then invalid() end
    pos = pos + #literal
    return char == "n" and "type_null" or "type_boolean"
  end

  skipSpace()
  local first = pos
  local kind = value(0)
  local last = pos - 1
  skipSpace()
  if pos <= #text then invalid() end
  return kind, first, last
end

function M.inspect(text)
  local ok, kind, first, last = pcall(check, text)
  if not ok then return nil, kind == "too_deep" and kind or "invalid_json" end

  local stop = math.min(last, first + PREVIEW_BYTES - 1)
  -- Move the cut back if it falls in the middle of a UTF-8 character.
  while stop < last do
    local following = text:byte(stop + 1)
    if following < 128 or following >= 192 then break end
    stop = stop - 1
  end
  local excerpt = text:sub(first, stop):gsub("\r\n", "\n"):gsub("\r", "\n")
  if stop < last then excerpt = excerpt .. "…" end
  return { kind = kind, excerpt = excerpt }
end

return M
