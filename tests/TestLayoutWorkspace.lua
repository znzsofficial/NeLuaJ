local assets = ASSETS or "legacy/app/src/main/assets/"
local path, project, ticket = "/workspace/layout.lua", "/workspace", "layout-ticket"
local function noop() end

local function launch(memory, version, options)
  options = options or {}
  local launchTicket = not options.standalone and (options.ticket or ticket) or nil
  local storeTicket = launchTicket or "standalone-ticket"
  memory.records = memory.records or {}
  local records = memory.records
  local preview, messages = {}, {}
  local appRes = { string = setmetatable({}, { __index = function(_, key) return key end }) }
  local initial = { editing = false, dirty = false, canEdit = not options.previewOnly,
    nodes = { { path = "root" }, { path = "root/2" } }, properties = {}, selected = { path = "root" } }
  local overflowTheme = 42
  local env = setmetatable({ res = appRes, package = { path = "assets/?.lua", loaded = { res = appRes } },
    R = { style = { ThemeOverlay_NeLuaJ_LayoutHelper_Overflow = overflowTheme } },
    android = { R = { id = { content = 1 }, string = { cancel = "cancel" } } } }, { __index = _G })
  env._G = env
  local pending
  local dynamicColorApplied, overflowThemeApplied
  local colors = { getColorBackground = function() return 0 end, getColorPrimary = function() return 0 end }
  local bar = { setSubtitle = noop }
  for _, name in ipairs({ "setElevation", "setBackgroundDrawable", "setDisplayHomeAsUpEnabled" }) do
    bar[name] = function() return bar end
  end
  env.activity = {
    resources = { configuration = { orientation = 1 } },
    getWindow = function() return {} end,
    getTheme = function()
      return { applyStyle = function(style, force)
        assert(dynamicColorApplied and style == overflowTheme and force == true)
        overflowThemeApplied = true
      end }
    end,
    getSupportActionBar = function()
      assert(overflowThemeApplied, "the native overflow must inherit dynamic colors before the ActionBar is created")
      return bar
    end,
    setTitle = function() return env.activity end,
    isFinishing = function() return preview.finished == true end,
    finish = function() preview.finished = true end,
    findViewById = function() return {} end,
    getSystemService = function() return { setPrimaryClip = function(value) preview.copied = value end } end,
  }
  env.this = { dynamicColor = function() dynamicColorApplied = true end, themeUtil = colors,
    delay = function(_, fn) pending = fn end,
    addOnBackPressedCallback = function(callback) preview.back = callback end,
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
        preview.resource = { project = root, language = "zh-rTW" }
        return preview.resource
      end }
    elseif name == "com.nekolaska.layout.LayoutStringSource" then
      return { locate = function(root, language, key, displayed)
        assert(root == project and language == "zh-rTW" and key == "submit" and displayed == "送出")
        return not options.stringMissing and {} or nil
      end }
    end
    assert(name == "com.google.android.material.dialog.MaterialAlertDialogBuilder")
    return function()
      local d = {}
      d.setTitle = function(title) d.title = title; return d end
      d.setMessage = function(text) d.message = text; return d end
      d.setItems = function(items, select) d.items, d.choose = items, select; return d end
      d.setPositiveButton = function(label, action) d.positive, d.submit = label, action; return d end
      d.setNegativeButton = function(label) d.negative = label; return d end
      d.show = function()
        preview.dialog, preview.prompt, preview.items, preview.choose = d, d.title, d.items, d.choose
      end
      return d
    end
  end }
  local ui = {}
  local modules = {
    ["activities.layouthelper.LayoutHelperStrings"] = assert(loadfile(assets .. "activities/layouthelper/LayoutHelperStrings.lua", "t", env))(),
    ["mods.utils.SystemBars"] = { apply = noop },
    ["mods.utils.ActivityUtil"] = { open = function(name, file, root)
      assert(name == "layouthelper_legacy" and file == path and root == project)
      preview.legacyOpens = (preview.legacyOpens or 0) + 1
      return true
    end },
    ["activities.layouthelper.LayoutHelperActivity$screen"] = { new = function(handlers)
      preview.handlers = handlers
      return {
        setCanvas = function(view) preview.canvas = view end,
        update = function(state) preview.state = state end,
        ensureMounted = noop,
        showDynamicPreview = function(detail, confirm, retry)
          preview.detail, preview.confirm, preview.retry = detail, confirm, retry
        end,
        setDraftIssue = function(detail) preview.draftIssue = detail end,
        error = function(detail)
          if not options.captureErrors then error("Unexpected preview error: " .. tostring(detail)) end
          preview.error = detail
        end,
        getDraft = function() return { field = ui.field, treeOpen = ui.treeOpen } end,
         hasUnsavedChanges = function() return initial.dirty or ui.field ~= nil end,
        review = function(changes) preview.review = changes end,
        restoreDraft = function(record)
          if record.field then
            assert(preview.state.editing and preview.state.selected.path == record.field.path)
            preview.restoredField = record.field
            if options.pauseDuringRestore then env.onPause() end
            if options.fieldRejected then return false end
          end
          ui.field, ui.treeOpen = record.field, record.treeOpen
          return true
        end,
      }
    end },
    ["activities.layouthelper.LayoutDraftStore"] = { open = function(_, file, launchId)
      assert(file == path and launchId == launchTicket)
      return { read = function()
          if records[storeTicket] then return records[storeTicket] end
          local _, previous = next(records)
          return previous
        end,
        write = function(session, state)
          memory.writes = (memory.writes or 0) + 1
          if memory.failWrite then return false end
          records[storeTicket] = { ticket = storeTicket, session = session, ui = state }
          return true
        end,
        clear = function(record)
          if record then
            memory.comparedRecord, memory.closedWhenCompared = record, preview.finished
            memory.replacementWhenCompared = records[storeTicket]
            local current = records[record.ticket]
            if not current then return true end
            if current ~= record then return false, "draft_changed" end
            if memory.failRecordClear then return false, "read_failed" end
            records[record.ticket] = nil
          else
            if memory.failCurrentClear then return false end
            records[storeTicket] = nil
          end
          return true
        end }
    end },
    ["activities.layouthelper.LayoutEditSession"] = {
      prepare = function(file)
        assert(file == path and not preview.resource)
        preview.prepares = (preview.prepares or 0) + 1
        return { version = version, notice = options.notice }
      end,
      open = function(_, confirmed, scope)
        assert(confirmed)
        preview.opens = (preview.opens or 0) + 1
        return scope(function()
          assert(env.res == preview.resource and env.package.loaded.res == preview.resource)
          assert(env.package.path:find(project, 1, true))
          env.onPause = function() error("Project callback replaced the host") end
          if options.failFirstPreview and preview.opens == 1 then return nil, "preview failed" end
          local canvas = {}
          return {
             state = function() return initial end, getView = function() return canvas end,
             setOnSelectionChanged = noop,
             setCanvasActions = noop,
            stringResource = function(name)
              if name == "text" then return "submit", "送出", version end
            end,
            startEditing = function()
              preview.autoEdits = (preview.autoEdits or 0) + 1
              if not initial.canEdit then return false end
              initial.editing = true
              return true
            end,
            setEditing = function(value) initial.editing = value; return true end,
            select = function(value)
              if options.missingFieldNode and value == "root/2" then return false, "missing node" end
              initial.selected = { path = value }
              return true
            end,
            change = function() error("Locked workspaces must not reach the session's mutation method") end,
            getReview = function()
              return { version = version, text = "approved candidate", changes = initial.dirty and {
                { label = "TextView", name = "text", before = "before", after = "after" },
              } or {} }
            end,
            getDraft = function()
              return { version = version, cursor = 1, history = { {} }, editing = initial.editing,
                selected = initial.selected.path, text = "approved candidate", dirty = initial.dirty }
            end,
            restoreDraft = function(saved, restoreUi)
              if saved.version ~= version then return false, "source_changed" end
              if options.historyRejected then return false, "invalid draft history" end
              local editing, dirty, selected = initial.editing, initial.dirty, initial.selected
              initial.editing, initial.dirty = saved.editing == true, saved.dirty == true
              initial.selected = { path = saved.selected or "root" }
              local ok, restored = pcall(restoreUi)
              if not ok or not restored then
                if options.rollbackFailed then return false, "draft_ui_unavailable", true end
                initial.editing, initial.dirty, initial.selected = editing, dirty, selected
                return false, "draft_ui_unavailable"
              end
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
    if not options.waitForConsent then preview.confirm() end
  end
  return env, preview, initial, ui, messages
end

local waitingMemory = {}
local waitingEnv, waiting = launch(waitingMemory, "before", { waitForConsent = true })
assert(waiting.prepares == 1 and not waiting.opens and not waiting.state)
assert(not waiting.handlers.mode(true), "edit cannot start a preview implicitly")
waitingEnv.onPause()
assert(not waiting.resource and not waiting.canvas and not waiting.opens and not waitingMemory.writes)
local function askForCompatibility(screen)
  screen.handlers.legacy()
  local confirmation = screen.dialog
  assert(confirmation.title == "layout_helper_legacy"
    and confirmation.message == "layout_helper_dynamic_warning\n\nlayout_helper_legacy_hint")
  assert(confirmation.positive == "layout_helper_run_dynamic" and confirmation.negative == "cancel")
  return confirmation
end
askForCompatibility(waiting)
assert(not waiting.legacyOpens and not waiting.opens)
waiting.confirm()
assert(waiting.opens == 1 and waiting.autoEdits == 1 and waiting.canvas and waiting.state.editing)
local compatibility = askForCompatibility(waiting)
assert(not waiting.legacyOpens, "modern preview consent must not authorize running the current file in compatibility mode")
compatibility.submit()
assert(waiting.legacyOpens == 1 and waiting.opens == 1)
local firstCanvas = waiting.canvas
waiting.confirm()
assert(waiting.handlers.mode(false) and not waiting.state.editing)
assert(waiting.handlers.mode(true) and waiting.state.editing and waiting.canvas == firstCanvas)
assert(waiting.opens == 1 and waiting.autoEdits == 1)
local _, previewOnly = launch({}, "before", { previewOnly = true })
assert(previewOnly.canvas and not previewOnly.state.editing and #previewOnly.state.nodes == 2)
assert(previewOnly.handlers.mode(true) and previewOnly.handlers.select("root/2"))
assert(previewOnly.state.editing and previewOnly.state.selected.path == "root/2" and previewOnly.opens == 1)
print("PASS the host waits for consent and keeps read-only layouts in preview until the user opens the inspector")

local memory = {}
local env, preview, state, ui = launch(memory, "before")
assert(preview.canvas and preview.resource and state.editing)
assert(preview.handlers.select("root/3"))
state.dirty = true
ui.field = { path = "root/2", name = "text", text = "Typing…", original = "Old" }
env.onPause()
assert(memory.writes == 1 and memory.records[ticket].session.version == "before" and memory.records[ticket].ui.field == ui.field)
local _, recreated, _, _, messages = launch(memory, "before")
assert(recreated.restoredField.text == "Typing…" and messages[#messages] == "layout_helper_draft_restored")
assert(recreated.state.editing and recreated.state.selected.path == "root/2" and not recreated.autoEdits)

local previewDraft = { records = { [ticket] = { ticket = ticket, session = { version = "before", text = "kept candidate",
  dirty = true, editing = false, selected = "root/3" }, ui = { treeOpen = true } } } }
local _, resumedPreview, _, restoredUi = launch(previewDraft, "before")
assert(resumedPreview.state.dirty and not resumedPreview.state.editing and not resumedPreview.autoEdits)
assert(resumedPreview.state.selected.path == "root/3" and restoredUi.treeOpen)

local newerEnv, newer = launch(memory, "newer", { waitForConsent = true, notice = "unrecognized layout" })
assert(not newer.canvas and not newer.resource and newer.confirm and newer.detail == "unrecognized layout")
assert(newer.prompt == "layout_helper_draft_source_changed" and newer.items[1] == "layout_helper_copy_candidate")
newer.choose(nil, 1)
assert(newer.copied == "Typing…")
newerEnv.onPause()
assert(memory.writes == 1)
newer.confirm()
assert(newer.canvas and newer.resource and not newer.restoredField and not newer.state.editing and not newer.autoEdits)
assert(not newer.handlers.change("text", "replacement"))
newerEnv.onPause()
assert(memory.writes == 1 and memory.records[ticket].session.version == "before")
assert(newerEnv.res ~= newer.resource and newerEnv.package.loaded.res ~= newer.resource)
print("PASS actual workspace host preserves pending input, offers a copy for stale drafts and gates the project resource scope")

do
  local files = { ["/minimal/res/string/init.lua"] = 'title = "Minimal"' }
  local env = setmetatable({
    LayoutHelperActivity = { data = { this_project_lua_dir = "/minimal" } },
    activity = { resources = { configuration = { orientation = 1 } } },
    table = { const = function(value) return value end },
    old_res = { drawable = { fallback = "packaged" } },
    luajava = { bindClass = function(name)
      if name == "java.io.File" then
        return function(path) return { isFile = function() return files[path] ~= nil end } end
      end
      if name == "java.util.Locale" then return { ["default"] = { language = "en" } } end
      return {}
    end },
    io = { open = function(path)
      local content = assert(files[path], "unexpected open: " .. path)
      return { read = function() return content end, close = function() end }
    end },
  }, { __index = _G })
  local function resources()
    return assert(loadfile(assets .. "activities/layouthelper/LayoutHelperActivity$res.lua", "t", env))()
  end
  local minimal = resources()
  assert(minimal.string.title == "Minimal" and next(minimal.dimen) == nil)
  assert(minimal.drawable.fallback == "packaged")
  files["/minimal/res/string/init.lua"] = nil
  env.activity.resources.configuration.orientation = 0
  assert(next(resources().string) == nil)
  files["/minimal/res/string/init.lua"] = "title = ("
  assert(not pcall(resources), "a present but broken module must still report its syntax error")
end
print("PASS legacy preview skips absent optional resources without hiding invalid project Lua")

local directMemory = {}
local directEnv, direct, directState = launch(directMemory, "disk-version")
assert(direct.handlers.canSave)
direct.handlers.save()
assert(not direct.result, "clean layouts must not dispatch a write")
directState.dirty = true
directEnv.onPause()
assert(directMemory.records[ticket])
direct.handlers.save()
assert(not direct.review and direct.saves == 1 and directMemory.records[ticket], "Save must retain the candidate pending publication")
assert(direct.result[1] == "apply_layout_edit" and direct.result[2] == path and direct.result[3] == ticket)
assert(direct.result[4] == "disk-version" and direct.result[5] == "approved candidate")
direct.handlers.save()
assert(direct.saves == 1, "an overlapping tap must not hand off a second write")

local _, reviewed, reviewState = launch({}, "before")
reviewState.dirty = true
reviewed.handlers.review()
assert(not reviewed.result and reviewed.review[1].name == "text")
reviewed.handlers.save()
assert(reviewed.saves == 1 and reviewed.result[4] == "before")

local _, standalone, standaloneState = launch({}, "before", { standalone = true })
standaloneState.dirty = true
assert(not standalone.handlers.canSave)
standalone.handlers.save()
assert(not standalone.result and not standalone.copied)
standalone.handlers.copy()
assert(not standalone.result and standalone.copied == "approved candidate")
local clearedMemory = {}
local clearedEnv, _, clearedState = launch(clearedMemory, "before")
clearedState.dirty = true
clearedEnv.onPause()
assert(clearedMemory.records[ticket])
clearedState.dirty = false
clearedEnv.onPause()
assert(not clearedMemory.records[ticket], "reverting everything must clear the preexisting dirty draft")
local record = { ticket = ticket, session = { version = "before", text = "kept candidate",
  dirty = true, editing = true, selected = "root/3" }, ui = { field = { path = "root/2", name = "text", text = "kept field" } } }
for _, options in ipairs({
  { fieldRejected = true, pauseDuringRestore = true },
  { fieldRejected = true, pauseDuringRestore = true, ticket = "new-ticket" },
  { missingFieldNode = true },
  { historyRejected = true },
  { fieldRejected = true, rollbackFailed = true },
  { fieldRejected = true, rollbackFailed = true, ticket = "new-ticket" },
}) do
  local locked = { records = { [ticket] = record } }
  local lockedEnv, lockedScreen = launch(locked, "before", options)
  assert(lockedScreen.prompt == "layout_helper_draft_unavailable" and not lockedScreen.autoEdits)
  assert(not lockedScreen.state.editing and not lockedScreen.state.dirty and lockedScreen.opens == 1)
  if options.rollbackFailed then
    assert(not lockedScreen.canvas and not lockedScreen.confirm and not lockedScreen.handlers.mode(true))
  else
    assert(lockedScreen.canvas and lockedScreen.state.selected.path == "root")
  end
  assert(lockedScreen.items[1] == "layout_helper_copy_candidate" and lockedScreen.items[2] == "layout_helper_copy_field")
  lockedScreen.choose(nil, 0)
  assert(lockedScreen.copied == "kept candidate")
  lockedScreen.choose(nil, 1)
  assert(lockedScreen.copied == "kept field")
  lockedScreen.handlers.save()
  lockedEnv.onPause()
  assert(not lockedScreen.result and not locked.writes and locked.records[ticket] == record)
  assert(lockedScreen.items[3] == "layout_helper_draft_discard")
  lockedScreen.choose(nil, 2)
  lockedScreen.handlers.save()
  lockedScreen.handlers.review()
  lockedEnv.onPause()
  assert(not locked.records[ticket] and not locked.writes and not lockedScreen.result and not lockedScreen.review,
    "discarding the original record must not expose the rejected candidate to publication or re-create it on pause")
end
print("PASS failed restoration never writes the candidate, with either ticket or after explicit discard")
local _, missing = launch({ records = { [ticket] = record } }, "before", { missing = true })
assert(missing.prompt == "layout_helper_draft_unavailable" and missing.items[1] == "layout_helper_copy_candidate")
missing.choose(nil, 0)
assert(missing.copied == "kept candidate", "a deleted layout may still have a retained draft")

do
  for _, discard in ipairs({ false, true }) do
    local memory = { records = { [ticket] = record } }
    local env, failed = launch(memory, "before", { failFirstPreview = true, captureErrors = true })
    assert(failed.opens == 1 and not failed.canvas and not failed.error and failed.confirm and failed.retry
      and failed.detail == "preview failed")
    assert(failed.prompt == "layout_helper_draft_unavailable" and failed.items[1] == "layout_helper_copy_candidate"
      and failed.items[2] == "layout_helper_copy_field" and failed.items[3] == "layout_helper_draft_discard")
    failed.choose(nil, 0)
    assert(failed.copied == "kept candidate")
    failed.choose(nil, 1)
    assert(failed.copied == "kept field")
    env.onPause()
    assert(not memory.writes and memory.records[ticket] == record)
    if discard then
      failed.choose(nil, 2)
      assert(not memory.records[ticket])
    end
    failed.confirm()
    assert(failed.opens == 2 and failed.canvas)
    if discard then
      assert(not failed.state.dirty and not failed.restoredField and failed.autoEdits == 1)
    else
      assert(failed.state.dirty and failed.restoredField.text == "kept field")
    end
  end
end
print("PASS a failed initial preview offers same-version draft recovery and keeps the run button available")

do
  local replacement = "new-ticket"
  local memory = { records = { [ticket] = record }, failWrite = true }
  local adoptedEnv, adopted = launch(memory, "before", { ticket = replacement, captureErrors = true })
  assert(adopted.state.dirty and adopted.restoredField.text == "kept field")
  assert(memory.records[ticket] == record and not memory.writes and not memory.comparedRecord)
  adopted.handlers.save()
  assert(adopted.error == "layout_helper_draft_write_failed" and not adopted.result)
  assert(memory.records[ticket] == record and not memory.records[replacement] and not memory.comparedRecord)
  memory.failWrite, memory.failRecordClear = false, true
  adopted.handlers.save()
  assert(memory.comparedRecord == record and memory.records[replacement] == memory.replacementWhenCompared)
  assert(memory.records[ticket] == record and memory.records[replacement].ui.field.text == "kept field")
  assert(adopted.result[3] == replacement and adopted.result[4] == "before"
    and adopted.result[5] == memory.records[replacement].session.text)
  adoptedEnv.onPause()
  assert(memory.writes == 2, "leaving must not replace the record the parent will use")

  local concurrent = { ticket = ticket, session = { version = "before", text = "updated by another editor" } }
  local collision = { records = { [ticket] = record } }
  local collisionEnv = launch(collision, "before", { ticket = replacement })
  collision.records[ticket] = concurrent
  collisionEnv.onPause()
  assert(collision.comparedRecord == record and collision.records[ticket] == concurrent and collision.records[replacement])
  collisionEnv.onPause()
  assert(collision.records[ticket] == concurrent and collision.records[replacement])

  local kept = { records = { [ticket] = record }, failRecordClear = true }
  local keptEnv = launch(kept, "before", { ticket = replacement })
  keptEnv.onPause()
  assert(kept.comparedRecord == record and kept.records[ticket] == record and kept.records[replacement])
  kept.failRecordClear = false
  keptEnv.onPause()
  assert(not kept.records[ticket] and kept.records[replacement])
end
print("PASS adopted drafts are cleaned only after replacement, using the adopted record so concurrent edits survive")

do
  local replacement = "new-ticket"
  local memory, options = { records = { [ticket] = record } }, { ticket = replacement, captureErrors = true }
  local _, adopted = launch(memory, "before", options)
  adopted.back()
  assert(adopted.dialog.message == "layout_helper_discard_unsaved" and not adopted.finished and not memory.comparedRecord)
  memory.failCurrentClear = true
  adopted.dialog.submit()
  assert(not adopted.finished and adopted.error == "layout_helper_draft_write_failed" and memory.records[ticket] == record)
  assert(not memory.comparedRecord and not memory.writes)
  memory.failCurrentClear = false
  adopted.back()
  adopted.dialog.submit()
  assert(adopted.finished and memory.closedWhenCompared and memory.comparedRecord == record and not memory.records[ticket])

  local clean = { records = { [ticket] = record } }
  local cleanEnv, cleanScreen, cleanState, cleanUi = launch(clean, "before", options)
  cleanState.dirty, cleanUi.field = false, nil
  cleanEnv.onPause()
  cleanScreen.back()
  assert(cleanScreen.finished and clean.records[ticket] == record and not clean.comparedRecord and not clean.writes)

  local failed = { records = { [ticket] = record }, failRecordClear = true }
  local _, failedScreen = launch(failed, "before", options)
  failedScreen.back()
  failedScreen.dialog.submit()
  assert(failedScreen.finished and failed.closedWhenCompared and failed.records[ticket] == record)
end
print("PASS explicit discard only cleans the adopted draft after closing; a cleanup error keeps its bytes")
print("PASS direct save hands off the exact versioned source once; review is optional and standalone launches only copy")

do
  local memory = {}
  local _, opened, state = launch(memory, "version")
  state.dirty = true
  assert(opened.handlers.openString("text"))
  assert(memory.records[ticket].session.text == "approved candidate", "Jumping away preserves the layout draft")
  assert(table.concat(opened.result, "|") == "layout_string_location|/workspace/layout.lua|layout-ticket|version|submit|zh-rTW|送出")

  local _, missing = launch({}, "version", { stringMissing = true, captureErrors = true })
  assert(not missing.handlers.openString("text") and not missing.result and missing.error == "layout_helper_string_missing")
end

-- Exercise the actual screen's visible controls and their wiring with a lightweight View host.
do
  local function identity(value) return value end
  local function widget()
    return setmetatable({}, { __index = function() return noop end })
  end
  local strings = setmetatable({}, { __index = function(_, key) return key end })
  local colors = setmetatable({}, { __index = function() return function() return 1 end end })
  local width, height, workspaceHeight, keyboardVisible = 400, 720, 600, false
  local ratioWrites, storedRatio, treeAdapter = 0, nil, nil
  local motion = { ACTION_DOWN = 0, ACTION_UP = 1, ACTION_MOVE = 2, ACTION_CANCEL = 3, ACTION_POINTER_DOWN = 5 }
  local classes = {
    ["android.widget.LinearLayout"] = { VERTICAL = 1, HORIZONTAL = 0, LayoutParams = function(w, h, weight)
      return { width = w, height = h, weight = weight }
    end },
    ["android.text.TextWatcher"] = identity,
    ["android.graphics.drawable.GradientDrawable"] = widget,
    ["android.content.res.ColorStateList"] = { valueOf = identity },
    ["android.view.MotionEvent"] = motion,
    ["android.view.ViewConfiguration"] = { get = function() return { getScaledTouchSlop = function() return 5 end } end },
    ["android.view.WindowManager$LayoutParams"] = { SOFT_INPUT_ADJUST_RESIZE = 16 },
    ["androidx.core.view.WindowInsetsCompat$Type"] = { ime = function() return 8 end },
    ["androidx.core.view.ViewCompat"] = { setAccessibilityHeading = noop,
      getRootWindowInsets = function() return { isVisible = function() return keyboardVisible end } end },
    ["androidx.recyclerview.widget.LinearLayoutManager"] = widget,
    ["com.androlua.adapter.LuaRecyclerAdapter"] = function(_, data, layout)
      treeAdapter = widget()
      treeAdapter.data, treeAdapter.layout = data, layout
      treeAdapter.setDataBinder = function(bindRow) treeAdapter.bind = bindRow end
      return treeAdapter
    end,
    ["com.google.android.material.textfield.TextInputLayout"] = { END_ICON_CLEAR_TEXT = 2 },
    ["com.google.android.material.R"] = { style = {} },
  }
  local env = setmetatable({
    res = { string = strings, layout = {}, drawable = identity }, this = { themeUtil = colors, dpToPx = identity,
       getSharedData = function(_, fallback) return storedRatio or fallback end,
      setSharedData = function(key, value)
        assert(key == "layout_helper_canvas_ratio")
        ratioWrites, storedRatio = ratioWrites + 1, value
      end },
    activity = { getResources = function() return {
        getDisplayMetrics = function() return { density = 1 } end,
        getConfiguration = function() return { fontScale = 1.5 } end,
      } end,
      getSystemService = noop, getWindow = widget, setContentView = noop },
    luajava = { bindClass = function(name) return classes[name] or name end,
      createProxy = function(_, callback) return callback end },
  }, { __index = _G })
  local function loadModule(path) return assert(loadfile(assets .. path, "t", env))() end
  local modules = { ["activities.layouthelper.LayoutDocument"] = { widgetClasses = {} } }
  env.require = function(name)
    if not modules[name] then modules[name] = loadModule(name:gsub("%.", "/") .. ".lua") end
    return modules[name]
  end
  env.res.layout.layouthelper_layout = loadModule("res/layout/layouthelper_layout.lua")
  local views, inputField
  env.loadlayout = function(layout, binding)
    local function build(node)
      local view = widget()
      view.id, view.text, view.children, view.visibility = node.id, node.text, {}, node.visibility or 0
      view.getWidth = function() return width end
      view.getHeight = function()
        if node.id == "paneBar" then return 56 end
        return node.id == "workspace" and workspaceHeight or height
      end
      view.getTop = function() return 0 end
      view.getEditText, view.hasFocus = function() return view end, function() return false end
      view.getParent, view.post = function() return view.parent end, function(fn) fn() end
      view.setVisibility = function(value) view.visibility = value end
      view.setText = function(value) view.text = value end
      view.getText = function() return view.text end
      view.getScrollY = function() return 0 end
      view.getLayoutDirection = function() return 0 end
      view.setOnClickListener = function(callback) view.onClick = callback end
      view.setSelected = function(value) view.selected = value end
      view.isSelected = function() return view.selected == true end
      view.setIcon = function(value) view.icon = value end
      view.setEnabled = function(value) view.enabled = value end
      if node.id == "input" then
        inputField = view
        view.getSelectionStart, view.getSelectionEnd = function() return -1 end, function() return -1 end
        view.inputType = node.inputType
        view.setMinLines = function(value) view.minLines = value end
        view.setMaxLines = function(value) view.maxLines = value end
      end
      view.setLayoutParams = function(value) view.params = value end
      view.setOrientation = function(value) view.orientation = value end
      view.setOnTouchListener = function(callback) view.touch = callback end
      view.addOnLayoutChangeListener = function(callback) view.layoutChanged = callback.onLayoutChange end
      view.removeAllViews = function()
        for _, child in ipairs(view.children) do child.parent = nil end
        view.children = {}
      end
      view.addView = function(child)
        view.children[#view.children + 1] = child
        child.parent = view
      end
      if node.id then binding[node.id] = view end
      for _, child in ipairs(node) do if type(child) == "table" then view.addView(build(child)) end end
      return view
    end
    if layout == env.res.layout.layouthelper_layout then views = binding end
    return build(layout)
  end
  local host = loadModule("activities/layouthelper/LayoutHelperActivity$screen.lua")
  local opened, reviewed, saved, copied, undone, reset, resource = 0, 0, 0, 0, 0, nil, nil
  local screen, nextState
  local node = { path = "root", label = "TextView", editable = true, canEdit = true, id = "title" }
  local other = { path = "root/2", label = "ImageView", depth = 1, canCopy = true }
  local properties = {
    { name = "layout_width", kind = "size", value = "match", enabled = true },
    { name = "text", kind = "text", value = "送出", enabled = false, stringResource = "submit" },
    { name = "maxLines", kind = "integer", value = 3, enabled = true },
    { name = "hint", kind = "text", value = "Editable hint", enabled = true },
  }
  local function update(key, value)
    local current = {}
    for k, v in pairs(nextState) do current[k] = v end
    current[key] = value
    nextState = current
    screen.update(current)
  end
  local handlers = {
    canSave = true, legacy = noop, recoverDraft = noop,
    review = function() reviewed = reviewed + 1 end, reset = function(name) reset = name end,
    openString = function(name) resource = name end,
    save = function() saved = saved + 1 end,
    copy = function() copied = copied + 1 end,
    undo = function() undone = undone + 1 end,
    mode = function(editing) update("editing", editing) end,
    select = function(path) update("selected", path == node.path and node or other) end,
    change = function(name, value)
      assert(name == "layout_width" and nextState.selected == node)
      if value ~= "24dp" then screen.error("Invalid dimension"); return false end
      update("dirty", true)
      return true
    end,
  }
  screen = host.new(handlers)
  local items = {}
  screen.addMenu({ add = function(label)
    local item = {}
    item.setVisible = function(value) item.visible = value end
    items[label] = item
    return item
  end })
  local reviewItem = items.layout_helper_review
  screen.showDynamicPreview(nil, function() opened = opened + 1 end)
  assert(views.dynamicPreview.visibility == 0 and views.modeBar.visibility == 8 and views.actions.visibility == 8)
  assert(not reviewItem.visible and items.layout_helper_legacy)
  views.runDynamic.onClick()
  assert(opened == 1)
  screen.showDynamicPreview("load failed", function() opened = opened + 1 end, true)
  assert(views.runDynamic.text == "layout_helper_retry_preview" and views.dynamicDetail.text == "load failed" and opened == 1)
  screen.setDraftIssue("source changed")
  assert(views.sourceStatus.text == "source changed" and items.layout_helper_recover_draft.visible)
  screen.setDraftIssue(nil)

  local canvas = widget()
  screen.setCanvas(canvas)
  nextState = { editing = true, dirty = false, canUndo = true, nodes = { node, other }, selected = node, properties = properties }
  screen.update(nextState)
  assert(views.modeBar.visibility == 0 and views.dynamicPreview.visibility == 8 and views.inspector.visibility == 0)
  assert(views.edit.text == "layout_helper_mode_pick" and views.edit.selected and views.edit.icon == "check")
  assert(views.propertiesTab.selected == true and rawget(views.propertiesTab, "icon") == nil,
    "large text needs the full pane label width")
  assert(views.preview.text == "layout_helper_mode_test" and not views.preview.selected)
  assert(views.actions.visibility == 0 and views.save.visibility == 8 and not reviewItem.visible)
  assert(views.splitter.visibility == 0 and views.canvas.params.height == 353)

  local function touch(action, y)
    assert(views.splitter.touch(views.splitter, { getActionMasked = function() return action end, getRawY = function() return y end }))
  end
  touch(motion.ACTION_DOWN, 200)
  touch(motion.ACTION_MOVE, 20)
  assert(views.canvas.params.height == 173 and ratioWrites == 0)
  touch(motion.ACTION_CANCEL, 20)
  assert(views.canvas.params.height == 353 and ratioWrites == 0)
  touch(motion.ACTION_DOWN, 200)
  touch(motion.ACTION_UP, 400)
  assert(views.canvas.params.height == 384 and ratioWrites == 1)
  assert(math.abs(tonumber(storedRatio) - 384 / 552) < 0.00001)
  keyboardVisible, workspaceHeight = true, 440
  views.workspace.layoutChanged()
  assert(views.splitter.visibility == 8 and views.canvas.params.height == 154)
  keyboardVisible, workspaceHeight = false, 220
  views.workspace.layoutChanged()
  assert(views.canvas.visibility == 0 and views.canvas.params.height == 116 and views.inspector.visibility == 0)
  local originalPaneHeight = views.paneBar.getHeight
  views.paneBar.getHeight = function() return 84 end
  views.workspace.layoutChanged()
  assert(views.canvas.params.height == 88, "larger pane labels must leave a full property row reachable")
  views.paneBar.getHeight = originalPaneHeight
  width, workspaceHeight = 760, 600
  views.workspace.layoutChanged()
  assert(views.workspace.orientation == 0 and views.splitter.visibility == 8 and views.wideDivider.visibility == 0
    and views.inspector.params.width == 342)
  width = 400
  views.workspace.layoutChanged()
  assert(views.splitter.visibility == 0 and views.wideDivider.visibility == 8 and views.canvas.params.height == 384 and ratioWrites == 1)
  assert(views.canvas.children[2] == canvas and opened == 1, "Resizing reuses the live preview")
  local function find(view, key)
    if view.text == key then return view end
    for _, child in ipairs(view.children) do
      local found = find(child, key)
      if found then return found end
    end
  end
  local inspector = views.properties
  assert(find(inspector, "layout_helper_capability_write") and find(inspector, "layout_helper_group_content")
    and find(inspector, "layout_helper_group_sizing"))
  assert(find(inspector, "layout_helper_prop_width") and find(inspector, "layout_helper_size_fill"))
  assert(not find(inspector, "maxLines"))
  find(inspector, "layout_helper_advanced").onClick()
  assert(find(inspector, "maxLines") and screen.getDraft().extraProperties)
  local function propertyAction(view, label)
    if view.id == "editValue" and find(view, label) then return view end
    for _, child in ipairs(view.children) do
      local match = propertyAction(child, label)
      if match then return match end
    end
  end
  find(propertyAction(inspector, "layout_helper_prop_width").getParent(), "layout_helper_reset").onClick()
  assert(reset == "layout_width", "localized labels never change the source property key")
  assert(propertyAction(inspector, "layout_helper_open_string")).onClick()
  assert(resource == "text")
  assert(propertyAction(inspector, "Editable hint")).onClick()
  assert(inputField.inputType == 0x20001 and inputField.minLines == 2 and inputField.maxLines == 5)
  find(inspector, "layout_helper_cancel_value").onClick()

  assert(propertyAction(inspector, "layout_helper_prop_width")).onClick()
  inputField.setText("broken")
  local row = {}
  env.loadlayout(treeAdapter.layout, row)
  treeAdapter.bind(row, treeAdapter.data[2])
  assert(not screen.selectWidget(other.path))
  views.treeTab.onClick()
  row.row.onClick()
  views.preview.onClick()
  views.undo.onClick()
  assert(not screen.canTransformCanvas())
  assert(nextState.selected == node and nextState.editing and undone == 0 and not screen.getDraft().treeOpen
    and screen.getDraft().field.text == "broken" and find(inspector, "layout_helper_resolve_input"))
  assert(not nextState.dirty and views.save.visibility == 8 and not reviewItem.visible)
  find(inspector, "layout_helper_apply_preview").onClick()
  local fieldDraft = screen.getDraft()
  assert(fieldDraft.field.error == "Invalid dimension" and find(inspector, "Invalid dimension").visibility == 0)
  assert(screen.restoreDraft(fieldDraft) and not screen.selectWidget(other.path))
  assert(find(inspector, "Invalid dimension").visibility == 0 and screen.getDraft().field.text == "broken")
  inputField.setText("24dp")
  find(inspector, "layout_helper_apply_preview").onClick()
  assert(nextState.dirty and not screen.getDraft().field)
  assert(propertyAction(inspector, "layout_helper_prop_width")).onClick()
  inputField.setText("32dp")
  views.save.onClick()
  assert(saved == 0 and screen.getDraft().field.text == "32dp", "Save cannot publish an older preview while a value is pending")
  find(inspector, "layout_helper_cancel_value").onClick()
  assert(screen.selectWidget(other.path))
  assert(find(inspector, "layout_helper_capability_inspect_copy") and find(inspector, "layout_helper_no_id"))
  views.preview.onClick()
  assert(not nextState.editing and views.preview.selected and not views.edit.selected)
  assert(views.save.visibility == 0 and views.copySource.visibility == 8 and views.sourceStatus.text == "layout_helper_source_pending")
  reviewItem.onMenuItemClick()
  assert(reviewed == 1 and saved == 0)
  views.save.onClick()
  assert(saved == 1)

  handlers.canSave = false
  update("editing", true)
  assert(views.save.visibility == 8 and views.copySource.visibility == 0 and views.sourceStatus.text == "layout_helper_copy_pending")
  views.copySource.onClick()
  assert(copied == 1 and saved == 1)
end
print("PASS the screen prioritizes the canvas and retains unresolved input across selection, mode, history and draft restore")
print("ALL-PASS")
