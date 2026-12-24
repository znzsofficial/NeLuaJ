local assets = ASSETS or "legacy/app/src/main/assets/"
package.path = assets .. "?.lua;" .. package.path
local Generator = require "mods.project.templates.Generator"

local generator = Generator.new({ fs = {
  checkRoot = function() return true end,
  exists = function() return false end,
} })

-- Explicit runtime fixtures are independent of the original generator choice.
-- Values match Android TypedValue booleans, including its numeric false (0).
local BOOLEAN = 18
local function boolean(value) return { type = BOOLEAN, data = value and 1 or 0 } end
local runtimeThemes = {
  { name = "M3 NoActionBar", material = true, attrs = { bar = boolean(false), m3 = boolean(true), mc = boolean(true) } },
  { name = "M3 system ActionBar", material = true, system = true, attrs = { bar = boolean(true), m3 = boolean(true), mc = boolean(true) } },
  { name = "Compat NoActionBar", attrs = { bar = boolean(false) } },
  { name = "Compat system ActionBar", system = true, attrs = { bar = boolean(true) } },
  { name = "MC NoActionBar", material = true, attrs = { bar = boolean(false), mc = boolean(true) } },
  { name = "MC system ActionBar", material = true, system = true, attrs = { bar = boolean(true), mc = boolean(true) } },
  { name = "Dynamic NoActionBar", material = true, attrs = { bar = boolean(false), m3 = boolean(true) } },
  { name = "Dynamic system ActionBar", material = true, system = true, attrs = { bar = boolean(true), m3 = boolean(true) } },
  { name = "Explicit false Material markers", attrs = { bar = boolean(false), mc = boolean(false), m3 = boolean(false) } },
  { name = "Nonboolean markers are not true", attrs = { bar = { type = 16, data = 1 }, mc = { type = 16, data = 1 } } },
}

local checks = 0
for _, generatedTheme in ipairs({ "Theme_NeLuaJ_Material3_NoActionBar_ActionOverlay", "Theme_NeLuaJ_Compat" }) do
  local preview = generator.preview({ templateId = "blank", appName = "Runtime theme",
    packageName = "com.example.runtime", rootPath = "/Projects", themeName = generatedTheme })
  assert(preview.ok, preview.error)
  local source
  for _, file in ipairs(preview.files) do
    if file.path == "app/screen.lua" then source = file.content end
  end
  assert(source, "test must execute the actual generated helper")

  local current, installed, events, barTitle, windowTitle
  local themeReads, typedValues, layoutModule, imports = 0, 0, nil, 0
  local bindings = {}
  local classes = {
    ["android.widget.LinearLayout"] = "LinearLayout",
    ["androidx.appcompat.widget.Toolbar"] = "CompatToolbar",
    ["com.google.android.material.appbar.MaterialToolbar"] = "MaterialToolbar",
    ["androidx.appcompat.R$attr"] = { windowActionBar = "bar" },
    ["com.google.android.material.R$attr"] = { isMaterialTheme = "mc", isMaterial3Theme = "m3" },
    ["android.util.TypedValue"] = setmetatable({ TYPE_INT_BOOLEAN = BOOLEAN }, {
      __call = function() typedValues = typedValues + 1; return {} end,
    }),
  }
  local activity = {
    getTheme = function()
      themeReads = themeReads + 1
      local attributes = current.attrs
      return { resolveAttribute = function(attribute, value, resolveRefs)
        assert(resolveRefs == true, "resource references must resolve to typed values")
        local entry = attributes[attribute]
        if not entry then return false end
        value.type, value.data = entry.type, entry.data
        return true
      end }
    end,
    setContentView = function() events[#events + 1] = "content" end,
    setSupportActionBar = function(toolbar)
      if toolbar then
        assert(not current.system, "cannot install Toolbar over a system ActionBar")
        assert(events[#events] == "content", "content must be installed first")
      else
        assert(installed, "only a previously installed Toolbar should be cleared")
      end
      installed = toolbar
      events[#events + 1] = toolbar and "toolbar" or "clear"
    end,
    getSupportActionBar = function()
      if current.system or installed then
        return { setTitle = function(title) barTitle = title end }
      end
      return nil
    end,
    getTitle = function() return windowTitle end,
    setTitle = function(title) windowTitle = title end,
  }
  local function inflate(layout, views)
    local widget, children = { class = layout[1] }, {}
    if layout.id then views[layout.id] = widget end
    for i = 2, #layout do children[#children + 1] = inflate(layout[i], views) end
    widget.getChildAt = function(index) return children[index + 1] end
    return widget
  end
  local function forbidden() error("configuration must not be read or executed again") end
  local env = setmetatable({
    activity = activity, io = { open = forbidden }, loadfile = forbidden, dofile = forbidden,
    res = { string = { app_title = "Localized title" } },
    require = function(name)
      assert(name == "res.layout.main" and layoutModule, "unexpected layout import: " .. name)
      imports = imports + 1
      return layoutModule
    end,
    luajava = { bindClass = function(name)
      assert(classes[name], "unexpected class " .. name)
      bindings[name] = (bindings[name] or 0) + 1
      return classes[name]
    end },
    loadlayout = inflate,
  }, { __index = _G })

  -- Re-execute the same generated module with a different initial theme, then
  -- mutate the active theme while retaining the helper to catch cached flags too.
  for _, initial in ipairs({ runtimeThemes[1], runtimeThemes[4] }) do
    current, bindings, installed = initial, {}, nil
    local screen = assert(load(source, "generated/app/screen.lua", "t", env))()
    for _, fixture in ipairs(runtimeThemes) do
      current = fixture
      for _, showToolbar in ipairs({ true, false }) do
        themeReads, typedValues = 0, 0
        local body = { "Body", { "PageToolbar", id = "toolbar" } }
        local layout = screen.wrap(body, showToolbar)
        assert(themeReads == 1 and typedValues == 1, "wrap takes one snapshot of the active theme")
        local expectedToolbar = not fixture.system and showToolbar
        assert(layout[#layout] == body)
        assert(#layout == (expectedToolbar and 3 or 2), fixture.name .. ": wrong toolbar count")
        assert((layout.BackgroundColor ~= nil) == (fixture.material == true), fixture.name .. ": wrong surface attribute")
        if expectedToolbar then
          local expected = fixture.material and "MaterialToolbar" or "CompatToolbar"
          assert(layout[2][1] == expected, fixture.name .. ": wrong toolbar class")
          assert(layout[2].id == nil, "shell must not reserve an ID in the page")
          local colors = screen.colors()
          assert(layout[2].titleTextColor == colors.text)
        end
        local hadToolbar = installed ~= nil
        events, barTitle, windowTitle = {}, nil, nil
        local readsBeforeShow = themeReads
        local views, toolbar = screen.show(layout, "Updated title")
        assert(themeReads == readsBeforeShow, "already-wrapped layouts must not be wrapped again")
        local expectedEvents = "content"
        if expectedToolbar then
          expectedEvents = "content,toolbar"
        elseif hadToolbar then
          expectedEvents = "clear,content"
        end
        assert(table.concat(events, ",") == expectedEvents)
        assert(windowTitle == "Updated title")
        assert((installed ~= nil) == expectedToolbar)
        assert(views.toolbar.class == "PageToolbar", "page ID should remain available in the view bindings")
        assert(toolbar == installed and toolbar ~= views.toolbar, "only the shell's toolbar may become the ActionBar")
        if toolbar then assert(toolbar.class == layout[2][1]) end
        assert((barTitle ~= nil) == (fixture.system == true or expectedToolbar))
        for name, count in pairs(bindings) do assert(count == 1, "rebound class " .. name) end
        checks = checks + 1
      end
    end
    current = runtimeThemes[1]
    layoutModule, imports = screen.wrap({ "Body" }), 0
    events, barTitle, windowTitle = {}, nil, nil
    local views, toolbar = screen.show("res.layout.main")
    assert(imports == 1 and views.toolbar == nil and toolbar == installed and toolbar.class == "MaterialToolbar")
    assert(barTitle == "Localized title" and windowTitle == "Localized title")

    -- The teaching templates pass just a page layout. Its default title comes
    -- from the runtime, even if the project also has a legacy app_title key.
    local page = { "Body", { "PageToolbar", id = "toolbar" } }
    events, barTitle, windowTitle, themeReads = {}, nil, "Renamed in init.lua", 0
    views, toolbar = screen.show(page)
    assert(themeReads == 1 and toolbar == installed and toolbar.class == "MaterialToolbar")
    assert(views.toolbar.class == "PageToolbar" and #page == 2)
    assert(barTitle == "Renamed in init.lua" and windowTitle == "Renamed in init.lua")

    -- Switch pages without recreating the Activity or dropping its ActionBar.
    events, barTitle = {}, nil
    views, toolbar = screen.show(page, nil, false)
    assert(table.concat(events, ",") == "clear,content" and activity.getSupportActionBar() == nil)
    assert(toolbar == nil and views.toolbar.class == "PageToolbar")
    assert(barTitle == nil and windowTitle == "Renamed in init.lua")

    current = runtimeThemes[2]
    events, barTitle, themeReads = {}, nil, 0
    views, toolbar = screen.show(page, "Explicit page title")
    assert(themeReads == 1 and toolbar == nil and installed == nil and views.toolbar.class == "PageToolbar")
    assert(barTitle == "Explicit page title" and windowTitle == "Explicit page title")
  end
end

print("ALL-PASS TestTemplateScreen (" .. checks .. " wrapped cases; raw page, runtime title and toolbar options)")
