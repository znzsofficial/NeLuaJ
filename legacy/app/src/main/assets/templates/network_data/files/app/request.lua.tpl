local bindClass = luajava.bindClass
local ClientBuilder = bindClass "okhttp3.OkHttpClient$Builder"
local RequestBuilder = bindClass "okhttp3.Request$Builder"
local TimeUnit = bindClass "java.util.concurrent.TimeUnit"

local MAX_BODY_BYTES = 128 * 1024
local MAX_URL_BYTES = 4096
local CALL_TIMEOUT_SECONDS = 12
local client
local M = {}

-- Validate what was entered before it can become the source used by Retry.
function M.prepare(url)
  if #url > MAX_URL_BYTES or url:sub(1, 8):lower() ~= "https://" or url:find("[%s%c\\]") then
    return nil
  end
  local authority = url:sub(9):match("^([^/?#]+)")
  if not authority or authority:find("@", 1, true) then return nil end

  local ok, request = pcall(function()
    return RequestBuilder().url(url).header("Accept", "application/json").build()
  end)
  if ok then return request end
end

-- Construct a fresh Call for each attempt. Only execute it on the IO worker.
function M.newCall(request)
  if not client then
    client = ClientBuilder()
      .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
      .followSslRedirects(false)
      .build()
  end
  return client.newCall(request)
end

function M.readRemote(call)
  local response, peek
  local ok, body, problem, code = pcall(function()
    response = call.execute()
    if not response.isSuccessful() then return nil, "http_error", response.code() end
    if response.body().contentLength() > MAX_BODY_BYTES then return nil, "body_too_large" end

    -- Content-Length can be absent or describe compressed bytes. Read at most
    -- one extra byte so an oversized body can never be accepted as valid JSON.
    peek = response.peekBody(MAX_BODY_BYTES + 1)
    if peek.contentLength() > MAX_BODY_BYTES then return nil, "body_too_large" end
    return peek.string()
  end)
  if problem == "body_too_large" then pcall(function() call.cancel() end) end
  if peek then pcall(function() peek.close() end) end
  if response then pcall(function() response.close() end) end
  if not ok then return nil, "request_failed" end
  return body, problem, code
end

function M.readExample(path)
  local file
  local ok, body = pcall(function()
    file = assert(io.open(path, "rb"))
    local data, readError = file:read(MAX_BODY_BYTES + 1)
    assert(not readError, readError)
    return data or ""
  end)
  if file then pcall(function() file:close() end) end
  if not ok then return nil, "example_failed" end
  if #body > MAX_BODY_BYTES then return nil, "body_too_large" end
  return body
end

return M
