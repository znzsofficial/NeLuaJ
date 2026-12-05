local assets = ASSETS or "app/src/main/assets/"
local path, project, ticket = "/workspace/layout.lua", "/workspace", "layout-ticket"
local function noop() end

local function launch(memory, version, dynamic, standalone, options)
  options = options or {}
  local launchTicket = not standalone and ticket or nil
  local preview, messages = {}, {}
  local appRes = { string = setmetatable({}, { __index = function(_, key) return key end }) }
  local initial = { editing = false, dirty = false, nodes = {}, properties = {}, selected = { path = "root" } }
  local env = setmetatable({ res = appRes, package = { path = "assets/?.lua", loaded = { res = appRes } },
    android = { R = { id = { content = 1 }, string = { cancel = "cancel" } } } }, { __index = _G })
  env._G = env
  local pending
  local colors = { getColorBackground = function() return 0 end, getColorPrimary = function() return 0 end }
  local bar = { setSubtitle = noop }
  for _, name in ipairs({ "setElevation", "setBackgroundDrawable", "setDisplayHomeAsUpEnabled" }) do
    bar[name] = function() return bar end
  end
  env.activity = {
    resources = { configuration = { orientation = 1 } },
    getWindow = function() return {} end,
    getSupportActionBar = function() return bar end,
    setTitle = function() return env.activity end,
    isFinishing = function() return false end,
    findViewById = function() return {} end,
    getSystemService = function() return { setPrimaryClip = function(value) preview.copied = value end } end,
  }
  env.this = { dynamicColor = noop, themeUtil = colors,
    delay = function(_, fn) pending = fn end, addOnBackPressedCallback = noop,
    result = function(args)
      preview.saves = (preview.saves or 0) + 1
      preview.result = args
    end }
  env.luajava = { bindClass = function(name)
    if name == "java.io.File" then
      return function()
        return { isFile = function() return not options.missing end, getName = function() return "layout.lua" end }
      end
    elseif name == "android.graphics.drawable.ColorDrawable" then
      return noop
    elseif name == "com.google.android.material.snackbar.Snackbar" then
      return { make = function(_, text) messages[#messages + 1] = text; return { show = noop } end }
    elseif name == "android.content.ClipData" then
      return { newPlainText = function(_, text) return text end }
    elseif name == "org.luaj.android.res" then
      return { forProject = function(_, root)
        assert(root == project and env.res == appRes)
        preview.resource = { project = root }
        return preview.resource
      end }
    end
    assert(name == "com.google.android.material.dialog.MaterialAlertDialogBuilder")
    return function()
      local d = {}
      d.setTitle = function(title) preview.prompt = title; return d end
      d.setItems = function(items, select) preview.items, preview.choose = items, select; return d end
      d.setNegativeButton = function() return d end
      d.show = noop
      return d
    end
  end }
  local ui = {}
  local modules = {
    ["mods.utils.SystemBars"] = { apply = noop }, ["mods.utils.ActivityUtil"] = {},
    ["activities.layouthelper.LayoutHelperActivity$screen"] = { new = function(handlers)
      preview.handlers = handlers
      return {
        setCanvas = function(view) preview.canvas = view end,
        update = function(state) preview.state = state end,
        ensureMounted = noop,
        showDynamicPreview = function(detail, confirm) preview.detail, preview.confirm = detail, confirm end,
        error = function(detail) error("Unexpected preview error: " .. tostring(detail)) end,
        getDraft = function() return ui end,
        hasUnappliedChanges = function() return initial.dirty or ui.field ~= nil end,
        review = function(changes, confirm) preview.review = { changes = changes, confirm = confirm } end,
        restoreDraft = function(record)
          assert(preview.state.editing and preview.state.selected.path == "root/2")
          preview.restoredField = record.field
          return not options.fieldRejected
        end,
      }
    end },
    ["activities.layouthelper.LayoutDraftStore"] = { open = function(_, file, launchId)
      assert(file == path and launchId == launchTicket)
      return { read = function() return memory.record end,
        write = function(session, state)
          memory.writes = (memory.writes or 0) + 1
          memory.record = { session = session, ui = state }
          return true
        end,
        clear = function() memory.record = nil; return true end }
    end },
    ["activities.layouthelper.LayoutEditSession"] = {
      prepare = function(file)
        assert(file == path and not preview.resource)
        return { requiresConfirmation = dynamic, version = version, notice = dynamic and "unrecognized layout" or nil }
      end,
      open = function(_, confirmed, scope)
        assert(confirmed)
        return scope(function()
          assert(env.res == preview.resource and env.package.loaded.res == preview.resource)
          assert(env.package.path:find(project, 1, true))
          env.onPause = function() error("Project callback replaced the host") end
          return {
            state = function() return initial end, getView = function() return {} end,
            setOnSelectionChanged = noop,
            setEditing = function(value) initial.editing = value; return true end,
            select = function(value) initial.selected = { path = value }; return true end,
            getReview = function()
              return { version = version, text = "approved candidate", changes = initial.dirty and {
                { label = "TextView", name = "text", before = "before", after = "after" },
              } or {} }
            end,
            getDraft = function()
              return { version = version, cursor = 1, history = { {} }, editing = initial.editing,
                text = "approved candidate", dirty = initial.dirty }
            end,
            restoreDraft = function(saved)
              if saved.version ~= version then return false, "source_changed" end
              initial.editing, initial.dirty, initial.selected = true, true, { path = "root/2" }
              return true
            end,
          }
        end)
      end,
    },
  }
  env.require = function(name) return assert(modules[name], name) end
  assert(loadfile(assets .. "activities/layouthelper/LayoutHelperActivity.lua", "t", env))(path, project, launchTicket)
  assert(pending)()
  assert(env.res == appRes and env.package.loaded.res == appRes and env.package.path == "assets/?.lua")
  assert(not preview.canvas and not preview.resource, "the layout waits before loading resources")
  if not options.missing then
    assert(preview.confirm)
    if not dynamic then preview.confirm() end
  end
  return env, preview, initial, ui, messages
end

local memory = {}
local env, preview, state, ui = launch(memory, "before")
assert(preview.canvas and preview.resource)
state.editing, state.dirty = true, true
ui.field = { path = "root/2", name = "text", text = "Typing…", original = "Old" }
env.onPause()
assert(memory.writes == 1 and memory.record.session.version == "before" and memory.record.ui.field == ui.field)
local _, recreated, _, _, messages = launch(memory, "before")
assert(recreated.restoredField.text == "Typing…" and messages[#messages] == "layout_helper_draft_restored")

local newerEnv, newer = launch(memory, "newer", true)
assert(not newer.canvas and not newer.resource and newer.confirm and newer.detail == "unrecognized layout")
assert(newer.prompt == "layout_helper_draft_source_changed" and newer.items[1] == "layout_helper_copy_candidate")
newer.choose(nil, 1)
assert(newer.copied == "Typing…")
newerEnv.onPause()
assert(memory.writes == 1)
newer.confirm()
assert(newer.canvas and newer.resource and not newer.restoredField)
assert(newerEnv.res ~= newer.resource and newerEnv.package.loaded.res ~= newer.resource)
print("PASS actual workspace host preserves pending input, offers a copy for stale drafts and gates the project resource scope")

local directMemory = {}
local directEnv, direct, directState = launch(directMemory, "disk-version")
assert(direct.handlers.saveText == "layout_helper_save_source")
direct.handlers.save()
assert(not direct.result, "clean layouts must not dispatch a write")
directState.dirty = true
directEnv.onPause()
assert(directMemory.record)
direct.handlers.save()
assert(not direct.review and direct.saves == 1 and directMemory.record, "Save must retain the candidate pending publication")
assert(direct.result[1] == "apply_layout_edit" and direct.result[2] == path and direct.result[3] == ticket)
assert(direct.result[4] == "disk-version" and direct.result[5] == "approved candidate")
direct.handlers.save()
assert(direct.saves == 1, "an overlapping tap must not hand off a second write")

local _, reviewed, reviewState = launch({}, "before")
reviewState.dirty = true
reviewed.handlers.review()
assert(not reviewed.result and reviewed.review.changes[1].name == "text")
reviewed.review.confirm()
assert(reviewed.saves == 1 and reviewed.result[4] == "before")

local _, standalone, standaloneState = launch({}, "before", false, true)
standaloneState.dirty = true
assert(standalone.handlers.saveText == "layout_helper_copy_candidate")
standalone.handlers.save()
assert(not standalone.result and standalone.copied == "approved candidate")
local clearedMemory = {}
local clearedEnv, _, clearedState = launch(clearedMemory, "before")
clearedState.dirty = true
clearedEnv.onPause()
assert(clearedMemory.record)
clearedState.dirty = false
clearedEnv.onPause()
assert(not clearedMemory.record, "reverting everything must clear the preexisting dirty draft")
local locked = { record = { ticket = ticket, session = { version = "before", text = "kept candidate", dirty = true },
  ui = { field = { path = "root/2", name = "text", text = "kept field" } } } }
local record = locked.record
local lockedEnv, lockedScreen = launch(locked, "before", false, false, { fieldRejected = true })
assert(lockedScreen.prompt == "layout_helper_draft_unavailable")
lockedScreen.handlers.save()
lockedEnv.onPause()
assert(not lockedScreen.result and locked.record == record, "unresolved input must not be replaced by a later handoff")
local _, missing = launch(locked, "before", false, false, { missing = true })
assert(missing.prompt == "layout_helper_draft_unavailable" and missing.items[1] == "layout_helper_copy_candidate")
missing.choose(nil, 0)
assert(missing.copied == "kept candidate", "a deleted layout may still have a retained draft")
print("PASS direct save hands off the exact versioned source once; review is optional and standalone launches only copy")
print("ALL-PASS")
