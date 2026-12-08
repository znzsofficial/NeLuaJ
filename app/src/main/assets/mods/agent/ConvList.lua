--- 跨工程会话列表渲染；行为由宿主提供。
--- 行为差异（点击打开、长按菜单）由调用方经回调注入；
--- 本模块只负责行构建、排序与空态，不持有容器与数据。
local _M = {}

local MaterialTextView = luajava.bindClass("com.google.android.material.textview.MaterialTextView")
local MaterialCardView = luajava.bindClass("com.google.android.material.card.MaterialCardView")
local GradientDrawable = luajava.bindClass("android.graphics.drawable.GradientDrawable")
local LinearLayout = luajava.bindClass("android.widget.LinearLayout")
local TextUtil = require("mods.utils.TextUtil")

local S = res.string

function _M.shortProject(p)
  return tostring(p or ""):gsub("/+$", ""):gsub("^.*/", "")
end

--- projectName 非空时在元信息中追加工程名（跨工程场景）
function _M.buildRow(conv, projectName, onOpen, onLongPress, options)
  options = options or {}
  local ColorUtil = this.themeUtil
  local ColorPrimaryContainer = ColorUtil.primary.container
  local ColorOnPrimaryContainer = ColorUtil.primary.onContainer
  local ColorSurfaceContainerLow = ColorUtil.surface.containerLow
  local ColorOnSurface = ColorUtil.surface.on
  local ColorText = ColorUtil.surface.onVariant
  local ColorErrorContainer = ColorUtil.error.container
  local ColorOnErrorContainer = ColorUtil.error.onContainer
  local badgeText = options.badgeText or (conv.running and S.ai_conv_running)

  local name = tostring(conv.name or "")
  if name == "" then name = S.ai_unnamed_conv end
  local firstChar = name:match("[\0-\127\192-\255][\128-\191]*") or "?"

  -- loadIndex 轻量记录只有 messageCount；完整记录（编辑器内）仍有 messages
  local n = tonumber(conv.messageCount) or (type(conv.messages) == "table" and #conv.messages or 0)
  local metaParts = { S.ai_center_msg_count:format(n) }
  local usage = type(conv.usage) == "table" and conv.usage or nil
  if usage and tonumber(usage.tokens) and tonumber(usage.tokens) > 0 then
    metaParts[#metaParts + 1] = S.ai_row_usage:format(TextUtil.fmtTokens(usage.tokens))
  end
  if tostring(conv.updatedAt or "") ~= "" then
    metaParts[#metaParts + 1] = tostring(conv.updatedAt)
  end
  if projectName then
    metaParts[#metaParts + 1] = _M.shortProject(projectName)
  end

  local avatarBackground = GradientDrawable()
  avatarBackground.setShape(GradientDrawable.OVAL)
  avatarBackground.setColor(ColorPrimaryContainer)
  local badgeBackground
  if badgeText then
    badgeBackground = GradientDrawable()
    badgeBackground.setCornerRadius(this.dpToPx(8))
    badgeBackground.setColor(options.selected and ColorPrimaryContainer or ColorErrorContainer)
  end

  local card = loadlayout({
    MaterialCardView,
    radius = "16dp",
    cardElevation = 0,
    strokeWidth = "0dp",
    cardBackgroundColor = ColorSurfaceContainerLow,
    clickable = true,
    focusable = true,
    layout_width = "match",
    layout_height = "wrap",
    layout_marginBottom = "8dp",
    {
      LinearLayout,
      orientation = "horizontal",
      gravity = "center_vertical",
      layout_width = "match",
      layout_height = "wrap",
      padding = "14dp",
      paddingTop = "12dp",
      paddingBottom = "12dp",
      {
        MaterialTextView,
        text = firstChar:upper(),
        textSize = "13sp",
        textStyle = "bold",
        textColor = ColorOnPrimaryContainer,
        gravity = "center",
        background = avatarBackground,
        layout_width = "38dp",
        layout_height = "38dp",
      },
      {
        LinearLayout,
        orientation = "vertical",
        layout_width = "0dp",
        layout_weight = 1,
        layout_height = "wrap",
        layout_marginLeft = "12dp",
        layout_marginRight = "6dp",
        {
          MaterialTextView,
          text = name,
          textSize = "15sp",
          textStyle = "bold",
          textColor = ColorOnSurface,
          singleLine = true,
          ellipsize = "end",
        },
        {
          MaterialTextView,
          text = table.concat(metaParts, " · "),
          textSize = "12sp",
          textColor = ColorText,
          layout_width = "match",
          layout_height = "wrap",
          singleLine = false,
          layout_marginTop = "2dp",
        },
      },
      {
        MaterialTextView,
        text = badgeText,
        textSize = "11sp",
        textColor = options.selected and ColorOnPrimaryContainer or ColorOnErrorContainer,
        gravity = "center",
        background = badgeBackground,
        visibility = badgeText and 0 or 8,
        paddingLeft = "8dp",
        paddingRight = "8dp",
        paddingTop = "4dp",
        paddingBottom = "4dp",
        layout_width = "wrap",
        layout_height = "wrap",
      },
    },
  }, {}, LinearLayout.LayoutParams)

  card.setOnClickListener(function()
    if onOpen then onOpen(conv, projectName) end
  end)
  if onLongPress then
    card.setLongClickable(true)
    card.setOnLongClickListener(function()
      onLongPress(conv, projectName)
      return true
    end)
  end

  return card
end

--- 渲染整个列表到 container：rows = { { conv = 记录, projectName = 路径或 nil } }，
--- 按 updatedAt 降序排序；空列表显示占位提示。
function _M.renderList(container, rows, onOpen, onLongPress, options)
  options = options or {}
  container.removeAllViews()
  local sorted = {}
  for i, item in ipairs(rows) do
    local conv = item.conv
    local count = conv and conv.messageCount
    if count == nil and type(conv and conv.messages) == "table" then
      count = #conv.messages
    end
    count = tonumber(count) or 0
    local name = tostring(conv and conv.name or "")
    local placeholder = count == 0 and (
      name == "" or name == "新对话" or name == S.ai_new_conv or name == S.ai_unnamed_conv
    )
    if not placeholder then sorted[#sorted + 1] = item end
  end
  table.sort(sorted, function(a, b)
    if a.currentProject ~= b.currentProject then return a.currentProject == true end
    local left, right = tostring(a.conv.updatedAt or ""), tostring(b.conv.updatedAt or "")
    if left == right then return tostring(a.conv.id) < tostring(b.conv.id) end
    return left > right
  end)

  if #sorted == 0 then
    local empty = loadlayout({ MaterialTextView,
      textSize = "13sp", textColor = this.themeUtil.surface.onVariant,
      gravity = "center", layout_width = "match", layout_height = "wrap", paddingTop = "48dp", paddingBottom = "48dp",
    }, {})
    empty.setText(options.emptyText or S.ai_center_empty)
    container.addView(empty)
    return
  end

  for _, item in ipairs(sorted) do
    container.addView(_M.buildRow(item.conv, item.projectName, onOpen, onLongPress, item))
  end
end

return _M
