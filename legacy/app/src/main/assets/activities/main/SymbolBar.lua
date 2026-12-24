--- 底部符号栏
import "android.widget.LinearLayout"
import "android.widget.TextView"

local BarTextSize = require "mods.utils.EditorBarTextSize"
local loadlayout = loadlayout
local rippleRes = activity.obtainStyledAttributes({ android.R.attr.selectableItemBackground }).getResourceId(0, 0)

local ORIENTATION_HORIZONTAL = 0
local ORIENTATION_VERTICAL = 1

local DEFAULT_SYMBOL_BAR = {
  "fun", "(", ")", "[", "]", "{", "}",
  "\"", "=", ":", ".", ",", ";", "_",
  "+", "-", "*", "/", "\\", "%",
  "#", "^", "$", "?", "&", "|",
  "<", ">", "~", "'"
}

local function isSharedTruthy(value)
  return value == true or value == "true" or value == 1
end

local function parseSymbolBar(raw)
  if type(raw) ~= "string" or raw == "" then
    return nil
  end
  local symbols = {}
  for line in (raw .. "\n"):gmatch("(.-)\n") do
    local symbol = line:match("^%s*(.-)%s*$")
    if symbol ~= "" then
      symbols[#symbols + 1] = symbol
    end
  end
  return #symbols > 0 and symbols or nil
end

local function pasteSymbol(symbol)
  local EditorUtil = package.loaded["mods.utils.EditorUtil"]
  local shown = EditorUtil and EditorUtil.currentFile and EditorUtil.currentFile() or ""
  if shown == "" or not mLuaEditor then return end
  if symbol == "fun" then
    mLuaEditor.paste("function()")
  else
    mLuaEditor.paste(symbol)
  end
end

local function createSymbolButton(symbol, textSize)
  return loadlayout {
    TextView,
    layout_width = "wrap",
    layout_height = "wrap",
    minWidth = "40dp",
    minHeight = "36dp",
    paddingLeft = "8dp",
    paddingRight = "8dp",
    gravity = "center",
    singleLine = true,
    clickable = true,
    focusable = true,
    textSize = textSize .. "sp",
    backgroundResource = rippleRes,
    text = symbol,
    onClick = function() pasteSymbol(symbol) end,
  }
end

local function createSymbolRow()
  return loadlayout {
    LinearLayout,
    orientation = "horizontal",
    layout_width = "wrap",
    layout_height = "wrap",
  }
end

local function fillSymbolRow(row, symbols, fromIndex, toIndex, textSize)
  for i = fromIndex, toIndex do
    row.addView(createSymbolButton(symbols[i], textSize))
  end
  return row
end

local _M = {}

-- Preserve the controller's original edits and module identities. The view
-- receives only display data and reports a one-based index after selection.
local function popupRows(list)
  -- Native member rows are already formatted on the worker.
  if list.popupRows then return list end
  local rows = {}
  for i, item in ipairs(list) do
    if type(item) == "table" and item.kind == "local" then
      local roles = {D=res.string.ref_declare, R=res.string.ref_read,
        W=res.string.ref_write, ["R/W"]=res.string.ref_read_write}
      rows[i] = {
        kind="local", label=item.label, valueType=item.type, source=item.source,
        origin=res.string.symbol_origin, action=item.rename and res.string.rename or nil,
        detail=(roles[item.role] or "") .. "  ·  " .. res.string.symbol_line:format(item.line),
      }
    elseif type(item) == "table" then
      rows[i] = {
        label = item.label, detail = item.detail, active = item.active, index = item.index,
        selectable = item.insert ~= nil,
        kind = item.kind or (not item.insert and "signature" or item.label:find("(", 1, true) and "method" or "field"),
      }
    else
      rows[i] = {label = item, selectable = true, kind = list.vocabulary and "word" or "module"}
    end
  end
  return rows
end

function _M.showMembers(list, choose)
  member_choices.removeAllViews()
  local pane = mLuaEditor
  if pane and pane.caretOffset then
    member_scroll.setVisibility(8)
    if not list or #list == 0 then
      pane.hideCompletionRows()
      return
    end
    local rows = popupRows(list)
    pane.showCompletionRows(rows, function(i)
      if pane == mLuaEditor and rows[i] and (rows[i].selectable or rows[i].action) then choose(list[i]) end
    end)
    return
  end
  if not list or #list == 0 then
    member_scroll.setVisibility(8)
    return
  end
  local size = BarTextSize.read("symbol_bar_text_size")
  local primary = activity.themeUtil.getColorPrimary()
  for _, item in ipairs(list) do
    member_choices.addView(loadlayout {
      TextView, singleLine = true, text = item, textColor = primary, textSize = size .. "sp",
      layout_width = "wrap", layout_height = "wrap",
      minHeight = "40dp", minWidth = "48dp",
      paddingLeft = "14dp", paddingRight = "14dp",
      gravity = "center", clickable = true, backgroundResource = rippleRes,
      onClick = function() choose(item) end,
    })
  end
  member_scroll.scrollTo(0, 0)
  member_scroll.setVisibility(0)
end

function _M.init(ps_bar)
  local symbols = parseSymbolBar(this.getSharedData("symbol_bar", nil)) or DEFAULT_SYMBOL_BAR
  local twoRows = isSharedTruthy(this.getSharedData("symbol_bar_two_rows", false))
  local textSize = BarTextSize.read("symbol_bar_text_size")
  local count = #symbols

  ps_bar.removeAllViews()

  if twoRows and count > 0 then
    ps_bar.orientation = ORIENTATION_VERTICAL
    local mid = math.ceil(count / 2)
    ps_bar.addView(fillSymbolRow(createSymbolRow(), symbols, 1, mid, textSize))
    if mid < count then
      ps_bar.addView(fillSymbolRow(createSymbolRow(), symbols, mid + 1, count, textSize))
    end
  else
    ps_bar.orientation = ORIENTATION_HORIZONTAL
    fillSymbolRow(ps_bar, symbols, 1, count, textSize)
  end
end

return _M
