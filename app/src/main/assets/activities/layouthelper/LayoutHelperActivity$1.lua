-- 一些方法（
local _M={}
local bindClass = luajava.bindClass
local instanceof = luajava.instanceof
local tostring = tostring
local type = type
local insert = table.insert
local concat = table.concat
local sort = table.sort
local ipairs = ipairs

local LuaDrawable = bindClass "com.androlua.LuaDrawable"
local Paint = bindClass "android.graphics.Paint"
local MaterialAlertDialogBuilder = bindClass "com.google.android.material.dialog.MaterialAlertDialogBuilder"
local View = bindClass "android.view.View"
local JavaClass = bindClass "java.lang.Class"
local Double = bindClass "java.lang.Double"

local ColorError = ColorUtil.getColorError()

local selectForegroundDrawable = LuaDrawable(function(c,p)
  p.style = Paint.Style.STROKE
  p.setStrokeWidth(20)
  p.setStrokeJoin(Paint.Join.ROUND)
  p.color = ColorPrimary --边框
  c.drawRect(0,0,c.width,c.height,p)
  p.setTextSize(40)
  p.color = ColorPrimary--字体
  p.setStyle(Paint.Style.FILL)
  c.drawText(LayoutHelperActivity.data.current_view.class.getSimpleName(),20,50,p) --左上控件名称
  p.setTextSize(30)
  c.drawText(old_res.string.edit_quality, 20,85,p)
end)

local cancelSelectForegroundDrawable = LuaDrawable(function(c,p)
  p.style = Paint.Style.STROKE
  p.setStrokeWidth(20)
  p.setStrokeJoin(Paint.Join.ROUND)
  p.color = ColorError --边框
  c.drawRect(0,0,c.width,c.height,p)
  p.setTextSize(40)
  p.color = ColorError--字体
  p.setStyle(Paint.Style.FILL)
  c.drawText(LayoutHelperActivity.data.current_view.class.getSimpleName(),20,50,p) --左上控件名称
  p.setTextSize(30)
  c.drawText(old_res.string.cancel_select, 20,85,p)
end)

_M.setSelectForeground = function(view)
  view.setForeground(selectForegroundDrawable)
  return _M
end

_M.setCancelSelectForeground = function(view)
  view.setForeground(cancelSelectForegroundDrawable)
  return _M
end

local edit_view_dialog = MaterialAlertDialogBuilder(activity)

_M.showEditViewDialog = function(view)

  local view_name = view.class.getSimpleName()
  local labels, keys = LayoutHelperActivity.method.getViewMethods(view)

  edit_view_dialog.setTitle(view_name)
  .setItems(labels,function(_,position)
    LayoutHelperActivity.event[keys[position+1]]()
  end)
  .show()

end

local function exportError(path, detail)
  error("Cannot export layout at " .. path .. ": " .. detail, 0)
end

local escapes = {
  ['"'] = '\\"', ["\\"] = "\\\\", ["\r"] = "\\r", ["\n"] = "\\n", ["\t"] = "\\t",
}

local function quote(value)
  value = tostring(value)
  -- The clipboard passes through a Java string, so encode non-UTF-8 bytes too.
  local pattern = value == tostring(string.toutf8(value)) and '[%c"\\]' or '[%c"\\\128-\255]'
  local escaped = value:gsub(pattern, function(char)
    -- Pad to three ASCII digits without the host locale's number formatter.
    return escapes[char] or "\\" .. tostring(1000 + char:byte()):sub(2)
  end)
  return '"' .. escaped .. '"'
end

local function scalarLiteral(value, path)
  local kind = type(value)
  if kind == "string" then return quote(value) end
  if kind == "boolean" then return tostring(value) end
  if kind == "number" then
    if value ~= value or value == math.huge or value == -math.huge then
      exportError(path, "non-finite number")
    end
    -- Preserve integer precision and use locale-independent decimals for floats.
    local text, integer = tostring(value), tointeger(value)
    if value == integer and text == tostring(integer) then
      return text == "-9223372036854775808" and "0x8000000000000000" or text
    end
    return Double.toString(value)
  end
  exportError(path, "unsupported " .. kind .. " value")
end

local function isJavaClass(value)
  if type(value) ~= "userdata" then return false end
  local ok, result = pcall(instanceof, value, JavaClass)
  return ok and result
end

local function classLiteral(value, path)
  if not isJavaClass(value) then
    exportError(path, "expected a Java View class, got " .. type(value))
  end
  if not View.isAssignableFrom(value) then exportError(path, "Java class is not a View") end
  if getmetatable(value) ~= nil then
    exportError(path, "View class has a runtime metatable")
  end
  -- A View's own getName method may shadow Class.getName in the Java bridge.
  local name = tostring(value):match("^class (.+)$")
  if not name then exportError(path, "cannot read the View class name") end
  local ok, resolved = pcall(bindClass, name)
  if not ok or not rawequal(resolved, value) then
    exportError(path, "cannot rebind View class " .. name)
  end
  return "luajava.bindClass(" .. quote(name) .. ")"
end

local function compareFields(a, b)
  local left, right = type(a.key), type(b.key)
  if left ~= right then return left < right end
  if left == "number" then return a.key < b.key end
  return a.label < b.label
end

_M.dumpLayouttable = function(layout)
  if type(layout) ~= "table" then exportError("layout", "expected a layout table") end
  local ret, visiting = {}, {}

  local function writeTable(t, path, indent, isLayout)
    if visiting[t] then exportError(path, "cyclic table") end
    if getmetatable(t) ~= nil then exportError(path, "table metatable or inheritance cannot be exported") end
    visiting[t] = true

    local first = rawget(t, 1)
    -- Attribute tables can themselves contain layouts (for example, pager pages).
    isLayout = isLayout or isJavaClass(first)
    if isLayout and first == nil then exportError(path .. "[1]", "missing View class") end

    local fields = {}
    for key, value in next, t do
      local label = "[" .. scalarLiteral(key, path .. " (key)") .. "]"
      insert(fields, { key = key, value = value, label = label })
    end
    sort(fields, compareFields)

    insert(ret, "{\n")
    local itemIndent = indent .. "  "
    local nextIndex = 1
    for _, field in ipairs(fields) do
      local key, value = field.key, field.value
      local itemPath = path .. field.label
      local index = isLayout and tonumber(key)
      local isChild = index and index > 1
      insert(ret, itemIndent)
      if key == nextIndex then
        nextIndex = nextIndex + 1
      else
        insert(ret, field.label .. " = ")
      end
      if key == 1 and isLayout then
        insert(ret, classLiteral(value, itemPath))
      elseif type(value) == "table" then
        writeTable(value, itemPath, itemIndent, isChild)
      elseif isChild and type(value) ~= "string" then
        exportError(itemPath, "expected a child layout table or module name, got " .. type(value))
      else
        insert(ret, scalarLiteral(value, itemPath))
      end
      insert(ret, ";\n")
    end
    insert(ret, indent .. "}")
    visiting[t] = nil
  end

  writeTable(layout, "layout", "", true)
  return concat(ret) .. ";\n"
end

return _M
