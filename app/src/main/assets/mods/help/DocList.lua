--- One searchable, recycled catalog for Home and the standalone Help route.
local M = {}
local catalog = require "mods.help.DocCatalog"
local ActivityUtil = require "mods.utils.ActivityUtil"
local Style = require "activities.home.HomeStyle"
local Rows = require "activities.home.HomeRows"
local UI = require "mods.ui.Components"

local LinearLayout = luajava.bindClass("android.widget.LinearLayout")
local HorizontalScrollView = luajava.bindClass("android.widget.HorizontalScrollView")
local EditText = luajava.bindClass("androidx.appcompat.widget.AppCompatEditText")
local ImageView = luajava.bindClass("androidx.appcompat.widget.AppCompatImageView")
local RecyclerView = luajava.bindClass("androidx.recyclerview.widget.RecyclerView")
local LinearLayoutManager = luajava.bindClass("androidx.recyclerview.widget.LinearLayoutManager")
local LuaRecyclerAdapter = luajava.bindClass("com.androlua.adapter.LuaRecyclerAdapter")
local TextView = luajava.bindClass("com.google.android.material.textview.MaterialTextView")
local Card = luajava.bindClass("com.google.android.material.card.MaterialCardView")
local ChipGroup = luajava.bindClass("com.google.android.material.chip.ChipGroup")
local TextWatcher = luajava.bindClass("android.text.TextWatcher")
local EditorInfo = luajava.bindClass("android.view.inputmethod.EditorInfo")

local categoryId = 0x00d2f010
local searchText = {}

local function isMatch(item, group, query)
  if query == "" then return true end
  if not searchText[item] then
    searchText[item] = table.concat({ item.title, item.desc or "", item.file,
      item.tags or "", item.titleAlias or "", group.title, group.tags or "" }, " "):lower()
  end
  return searchText[item]:find(query, 1, true) ~= nil
end

local function filteredRows(query, category)
  query = query:lower():match("^%s*(.-)%s*$")
  local rows = {}
  for index, group in ipairs(catalog) do
    if category == 0 or category == index then
      local heading = category == 0 and group.title or nil
      for _, item in ipairs(group.items) do
        if isMatch(item, group, query) then
          rows[#rows + 1] = { item = item, heading = heading }
          heading = nil
        end
      end
    end
  end
  return rows
end

function M.build(title, state)
  state = state or {}
  local query, category = state.query or "", state.category or 0
  local colors, S = this.themeUtil, res.string
  local onSurface, secondary = colors.getColorOnSurface(), colors.getColorOnSurfaceVariant()
  local cardColor = colors.getColorSurfaceContainer()
  local attrs = activity.obtainStyledAttributes({ android.R.attr.selectableItemBackground })
  local ripple = attrs.getResourceId(0, 0)
  attrs.recycle()
  local hint = S.help_search_hint or catalog.localize("搜索帮助文档", "Search help docs")
  local allTopics = S.help_category_all or catalog.localize("全部分类", "All topics")
  local header = { LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "wrap",
    paddingLeft = "20dp", paddingRight = "20dp", paddingTop = title and 0 or "8dp" }
  if title then header[#header + 1] = Style.header(title) end
  header[#header + 1] = { Card, radius = "16dp", cardElevation = 0, strokeWidth = 0,
    CardBackgroundColor = cardColor, layout_width = "match", layout_height = "wrap",
    { LinearLayout, orientation = "horizontal", gravity = "center_vertical",
      layout_width = "match", layout_height = "wrap", paddingStart = "16dp", paddingEnd = "4dp",
      { ImageView, src = res.drawable("search", secondary), layout_width = "20dp", layout_height = "20dp",
        importantForAccessibility = 2 },
      { EditText, id = "docSearch", hint = hint, text = query, textSize = "14sp", singleLine = true,
        textColor = onSurface, hintTextColor = secondary, backgroundColor = 0, imeOptions = "actionSearch",
        minHeight = "56dp", paddingStart = "12dp", paddingEnd = "8dp",
        layout_width = "0dp", layout_weight = 1, layout_height = "wrap" },
      UI.iconButton { id = "clearSearch", icon = res.drawable("close"), description = S.clear,
        props = { iconTint = secondary, visibility = 8 } },
    },
  }
  header[#header + 1] = { HorizontalScrollView, id = "categoryStrip", layout_width = "match", layout_height = "wrap",
    horizontalScrollBarEnabled = true, overScrollMode = 2,
    { ChipGroup, id = "categories", layout_width = "wrap", layout_height = "wrap",
      singleLine = true, singleSelection = true, selectionRequired = true, chipSpacingHorizontal = "8dp" },
  }
  header[#header + 1] = { TextView, id = "docResults", textSize = "14sp", textColor = secondary,
    accessibilityLiveRegion = 1, paddingTop = "8dp", paddingBottom = "8dp",
    layout_width = "match", layout_height = "wrap", visibility = 8 }
  header[#header + 1] = { TextView, id = "docEmpty", textSize = "14sp", textColor = secondary,
    text = S.help_no_results or catalog.localize("没有匹配的文档。请更换关键词或分类。",
      "No matching articles. Try a different search or category."),
    accessibilityLiveRegion = 1, paddingTop = "4dp", paddingBottom = "8dp",
    layout_width = "match", layout_height = "wrap", visibility = 8 }
  header[#header + 1] = UI.button { id = "resetCategory", text = allTopics, variant = "text",
    props = { visibility = 8 } }

  local views = {}
  local list = { RecyclerView, id = "docList", layout_width = "match", clipToPadding = false, paddingBottom = "24dp" }
  -- Home assigns saved-state slots in traversal order. Keep the list before the new scroller.
  local layout = Style.listPage(header, list)
  layout[2], layout[3] = layout[3], layout[2]
  layout.focusableInTouchMode = true
  local root = loadlayout(layout, views)
  views.pageHeader.setId(0x00d2f002)
  views.docList.setId(0x00d2f003) -- Home assigns its own stable RecyclerView ID.
  views.docSearch.setId(0x00d2f001)
  views.categoryStrip.setId(0x00d2f004) -- Standalone Help restores the horizontal scroll position.
  views.docSearch.setFreezesText(true)
  for index = 0, #catalog do
    local label = index == 0 and allTopics or catalog[index].title
    local chip = loadlayout(UI.choiceChip { text = label }, {})
    -- ChipGroup records the ID when the chip is added. Stable IDs let Android restore checks.
    chip.setId(categoryId + index)
    views.categories.addView(chip)
  end
  views.categories.check(categoryId + category)

  local function dismissKeyboard()
    if views.docSearch.hasFocus() then
      local keyboard = activity.getSystemService("input_method")
      if keyboard then keyboard.hideSoftInputFromWindow(views.docSearch.getWindowToken(), 0) end
      root.requestFocus()
    end
  end

  local rowLayout = { LinearLayout, orientation = "vertical", layout_width = "match", layout_height = "wrap",
    { TextView, id = "section", textSize = "14sp", textStyle = "bold", textColor = secondary,
      layout_width = "match", layout_height = "wrap", paddingTop = "16dp", paddingBottom = "4dp", visibility = 8 },
    { LinearLayout, id = "docRow", orientation = "vertical", gravity = "center_vertical",
      layout_width = "match", layout_height = "wrap", backgroundResource = ripple, padding = "8dp",
      minHeight = "64dp", clickable = true, focusable = true,
      { TextView, id = "title", textSize = "16sp", textColor = onSurface,
        layout_width = "match", layout_height = "wrap", maxLines = 2, ellipsize = "end" },
      { TextView, id = "description", textSize = "13sp", textColor = secondary,
        layout_width = "match", layout_height = "wrap", maxLines = 2, ellipsize = "end", layout_marginTop = "4dp" },
    },
  }
  local data = {}
  local adapter = LuaRecyclerAdapter(activity, data, rowLayout)
  local updates = Rows.new(data, adapter, function(row) return row.item.file end,
    function(before, after) return before.item == after.item and before.heading == after.heading end,
    function(row)
      local item = row.item
      return {
        section = { text = row.heading or "", visibility = row.heading and 0 or 8 },
        title = item.title, description = item.desc or "",
        docRow = { contentDescription = item.title .. "\n" .. (item.desc or ""), onClick = function()
          dismissKeyboard()
          ActivityUtil.open("help", item.file)
        end },
      }
    end)
  views.docList.setLayoutManager(LinearLayoutManager(activity))
  views.docList.setAdapter(adapter)

  local function render()
    local changed = updates.submit(filteredRows(query, category))
    views.clearSearch.setVisibility(query == "" and 8 or 0)
    local filtering = category ~= 0 or query:find("%S") ~= nil
    local topic = category ~= 0 and catalog[category].title or allTopics
    views.docResults.setVisibility(filtering and 0 or 8)
    views.docResults.setText(filtering and S.help_result_count:format(topic, #data) or "")
    views.docEmpty.setVisibility(#data == 0 and 0 or 8)
    views.resetCategory.setVisibility(#data == 0 and category ~= 0 and 0 or 8)
    -- Hierarchy restoration applies the saved LayoutManager state after the first render.
    if changed and views.docList.getHeight() > 0 then
      if #data > 0 then views.docList.scrollToPosition(0) end
      views.pageHeader.setExpanded(true, false)
    end
  end
  render()

  local watcher = TextWatcher {
    beforeTextChanged = function() end,
    onTextChanged = function() end,
    afterTextChanged = function(text)
      query = tostring(text or "")
      state.query = query
      render()
    end,
  }
  views.docSearch.addTextChangedListener(watcher)
  views.docSearch.setOnEditorActionListener(function(_, action)
    if action ~= EditorInfo.IME_ACTION_SEARCH then return false end
    dismissKeyboard()
    return true
  end)
  views.clearSearch.onClick = function() views.docSearch.setText("") end
  views.resetCategory.onClick = function() views.categories.check(categoryId) end
  views.categories.setOnCheckedStateChangeListener(function(_, checked)
    if checked.size() == 0 then return end
    category = checked.get(0) - categoryId
    state.category = category
    render()
  end)

  return root, function()
    views.docSearch.removeTextChangedListener(watcher)
    views.docSearch.setOnEditorActionListener(nil)
    views.clearSearch.setOnClickListener(nil)
    views.resetCategory.setOnClickListener(nil)
    views.categories.setOnCheckedStateChangeListener(nil)
    views.docList.setAdapter(nil)
  end
end

return M
