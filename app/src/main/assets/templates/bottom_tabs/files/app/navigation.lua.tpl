local bindClass = luajava.bindClass
local NavigationBar = bindClass "com.google.android.material.navigation.NavigationBarView"
local ItemSelected = bindClass "com.google.android.material.navigation.NavigationBarView$OnItemSelectedListener"

local Navigation = { HOME = 1 }
local VISIBLE, GONE = 0, 8

function Navigation.bind(bottom, rail, destinations, selectedPage, onSelected)
  local bars = { bottom, rail }
  local currentPage

  local function selectPage(page)
    if not destinations[page] then return false end
    if page == currentPage then return true end

    currentPage = page
    for index, destination in ipairs(destinations) do
      destination.view.setVisibility(index == page and VISIBLE or GONE)
    end
    for _, bar in ipairs(bars) do
      if bar.getSelectedItemId() ~= page then bar.setSelectedItemId(page) end
    end
    onSelected(page)
    return true
  end

  for _, bar in ipairs(bars) do
    bar.setLabelVisibilityMode(NavigationBar.LABEL_VISIBILITY_LABELED)
    local menu = bar.getMenu()
    for page, destination in ipairs(destinations) do
      local item = menu.add(0, page, page, destination.label)
      item.setIcon(res.drawable(destination.icon))
    end
    bar.setOnItemSelectedListener(ItemSelected {
      onNavigationItemSelected = function(item) return selectPage(item.getItemId()) end,
    })
  end

  selectPage(destinations[selectedPage] and selectedPage or Navigation.HOME)
  return {
    selectPage = selectPage,
    currentPage = function() return currentPage end,
    updateWidth = function(widthDp)
      local expanded = widthDp >= 600
      rail.setVisibility(expanded and VISIBLE or GONE)
      bottom.setVisibility(expanded and GONE or VISIBLE)
    end,
  }
end

return Navigation
