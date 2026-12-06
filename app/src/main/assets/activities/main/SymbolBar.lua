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
