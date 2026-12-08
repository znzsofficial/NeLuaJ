local bindClass = luajava.bindClass
local JsonReader = bindClass "android.util.JsonReader"
local JsonToken = bindClass "android.util.JsonToken"
local StringReader = bindClass "java.io.StringReader"

local MAX_ITEMS = 40
local MAX_TITLE_BYTES = 480
local MAX_SUMMARY_BYTES = 1600
local M = {}

local function readText(reader, maxBytes)
  -- nextString alone also accepts numbers. Check the actual JSON token first.
  assert(reader.peek().equals(JsonToken.STRING), "Expected a JSON string")
  local value = reader.nextString()
  assert(#value <= maxBytes, "Feed text is too long")
  return value:match("^%s*(.-)%s*$")
end

local function readItem(reader)
  local item = {}
  reader.beginObject()
  while reader.hasNext() do
    local name = reader.nextName()
    if name == "title" and item.title == nil then
      item.title = readText(reader, MAX_TITLE_BYTES)
    elseif name == "summary" and item.summary == nil then
      item.summary = readText(reader, MAX_SUMMARY_BYTES)
    else
      error("Unexpected or repeated property in feed item")
    end
  end
  reader.endObject()
  assert(item.title and item.title ~= "", "Expected a non-empty item title")
  return item
end

-- Both sources use the same shape. Only ordinary Lua rows leave the decoder.
function M.decode(body)
  local input, reader
  local ok, items, problem = pcall(function()
    input = StringReader(body)
    reader = JsonReader(input)
    reader.beginObject()
    assert(reader.hasNext() and reader.nextName() == "items", "Expected an items array")
    reader.beginArray()
    local rows = {}
    while reader.hasNext() do
      if #rows == MAX_ITEMS then return nil, "too_many_items" end
      rows[#rows + 1] = readItem(reader)
    end
    reader.endArray()
    reader.endObject()
    assert(reader.peek().equals(JsonToken.END_DOCUMENT), "Unexpected text after the feed")
    return rows
  end)
  if reader then
    pcall(function() reader.close() end)
  elseif input then
    pcall(function() input.close() end)
  end
  if not ok then return nil, "invalid_payload" end
  return items, problem
end

return M
