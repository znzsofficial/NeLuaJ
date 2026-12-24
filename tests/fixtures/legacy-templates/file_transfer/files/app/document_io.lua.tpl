local JsonPreview = require "app.json_preview"
local bindClass = luajava.bindClass
local Array = bindClass "java.lang.reflect.Array"
local Arrays = bindClass "java.util.Arrays"
local Byte = bindClass "java.lang.Byte"
local BytesOut = bindClass "java.io.ByteArrayOutputStream"
local FileInputStream = bindClass "java.io.FileInputStream"
local JavaString = bindClass "java.lang.String"

local MAX_BYTES = 256 * 1024
local BUFFER_SIZE = 8192
local M = {}

local function withStream(open, use, failure)
  local opened, stream = pcall(open)
  if not opened or stream == nil then return nil, failure end

  local ok, result, reason = pcall(use, stream)
  local closed = pcall(function() stream.close() end)
  if not ok or not closed then return nil, failure end
  return result, reason
end

local function readBytes(stream)
  local buffer = Array.newInstance(Byte.TYPE, BUFFER_SIZE)
  local output = BytesOut()
  local total = 0
  while true do
    -- Read at most one extra byte to tell an exact-limit file from a larger one.
    local count = stream.read(buffer, 0, math.min(BUFFER_SIZE, MAX_BYTES - total + 1))
    if count == -1 then return output.toByteArray() end
    assert(count > 0, "Input stream made no progress")
    total = total + count
    if total > MAX_BYTES then return nil, "too_large" end
    output.write(buffer, 0, count)
  end
end

local function readValidated(open, failure)
  local bytes, problem = withStream(open, readBytes, failure)
  if not bytes then return nil, problem end

  -- A Java String replaces malformed UTF-8. Round-trip the bytes to detect it.
  local decoded = JavaString(bytes, "UTF-8")
  if not Arrays.equals(bytes, decoded.getBytes("UTF-8")) then return nil, "invalid_encoding" end
  local text = decoded.toString()
  local document, invalid = JsonPreview.inspect(text)
  if not document then return nil, invalid end

  -- Keep the validated bytes for export; the excerpt is only for display.
  document.bytes = bytes
  document.size = #bytes
  return document
end

-- All three operations belong on xTask's IO dispatcher.
function M.read(uri)
  return readValidated(function()
    return activity.getContentResolver().openInputStream(uri)
  end, "read_failed")
end

function M.readSample()
  return readValidated(function()
    return FileInputStream(assert(res.raw.sample))
  end, "sample_failed")
end

function M.write(uri, document)
  return withStream(function()
    return activity.getContentResolver().openOutputStream(uri, "wt")
  end, function(stream)
    stream.write(document.bytes)
    stream.flush()
    return true
  end, "write_failed")
end

return M
