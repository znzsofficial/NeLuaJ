local layoutPath, projectDir, ticket = ...
local bind = luajava.bindClass
bindClass = bind
local File = bind "java.io.File"
local MaterialAlertDialogBuilder = bind "com.google.android.material.dialog.MaterialAlertDialogBuilder"
local ColorDrawable = bind "android.graphics.drawable.ColorDrawable"
local Snackbar = bind "com.google.android.material.snackbar.Snackbar"

this.dynamicColor()
-- Configure the overflow before AppCompat creates the window ActionBar.
activity.getTheme().applyStyle(R.style.ThemeOverlay_NeLuaJ_LayoutHelper_Overflow, true)
local appResources = res
local S = appResources.string
local canSave = type(ticket) == "string" and ticket ~= ""
local colors = this.themeUtil
local barColor = colors.getColorBackground()
activity.setTitle(S.layout_helper)
  .getSupportActionBar()
  .setElevation(0)
  .setBackgroundDrawable(ColorDrawable(barColor))
  .setDisplayHomeAsUpEnabled(true)
require("mods.utils.SystemBars").apply(activity.getWindow(), barColor)

local ActivityUtil = require "mods.utils.ActivityUtil"
local Session = require "activities.layouthelper.LayoutEditSession"
local DraftStore = require "activities.layouthelper.LayoutDraftStore"
local Screen = require "activities.layouthelper.LayoutHelperActivity$screen"
local Copy = require "activities.layouthelper.LayoutHelperStrings"
local session, screen, mounted, prepared, drafts, pendingDraft, adoptedDraft
local projectResources, projectPackages, failedSave, leaving, draftRecoveryReason

local function draftLocked()
  return pendingDraft ~= nil and canSave and pendingDraft.ticket == ticket
end

local function message(text)
  local container = activity.findViewById(android.R.id.content)
  if container then Snackbar.make(container, text, Snackbar.LENGTH_LONG).show() end
end

local function copy(text)
  local ClipData = bind "android.content.ClipData"
  activity.getSystemService(this.CLIPBOARD_SERVICE).setPrimaryClip(ClipData.newPlainText(S.layout_helper, text))
  message(S.copy_success)
end

local function projectScope(fn, ...)
  local pkg, loaded = package, package.loaded
  local original, originalLoaded, originalPath = res, loaded.res, pkg.path
  local pause, resume, option, menu = onPause, onResume, onOptionsItemSelected, onCreateOptionsMenu
  res, loaded.res, pkg.path = projectResources or original, projectResources or originalLoaded, projectPackages
  local result = table.pack(pcall(fn, ...))
  projectPackages = pkg.path
  res, package, loaded.res, pkg.path = original, pkg, originalLoaded, originalPath
  onPause, onResume, onOptionsItemSelected, onCreateOptionsMenu = pause, resume, option, menu
  if not result[1] then error(result[2], 0) end
  return table.unpack(result, 2, result.n)
end

local function update(current)
  local view = current.getView()
  if view ~= mounted then
    screen.setCanvas(view)
    mounted = view
  end
  local state = current.state()
  if state.selected and not canSave then state.selected.line = nil end
  state.draftLocked = draftLocked()
  state.draftIssue = draftRecoveryReason
  screen.update(state)
end

local function clearDraft(record)
  if not drafts then return true end
  local ok, cleared, reason = pcall(drafts.clear, record)
  return ok and cleared, ok and reason
end

local function clearAdoptedDraft()
  if not adoptedDraft then return end
  local cleared, reason = clearDraft(adoptedDraft)
  -- Retry an I/O failure only with the same record. A changed draft belongs to its other editor.
  if cleared or reason == "draft_changed" then adoptedDraft = nil end
end

local function offerDraft(record, reason)
  draftRecoveryReason = reason
  local choices, actions = {}, {}
  local function add(label, callback)
    choices[#choices + 1], actions[#actions + 1] = label, callback
  end
  local saved = record.session
  local field = type(record.ui) == "table" and record.ui.field
  if saved.dirty and type(saved.text) == "string" then
    add(S.layout_helper_copy_candidate, function() copy(saved.text) end)
  end
  if type(field) == "table" and type(field.text) == "string" then
    add(Copy.copyField, function() copy(field.text) end)
  end
  add(S.layout_helper_draft_discard, function()
    if pendingDraft ~= record then return end
    if clearDraft(record) then
      pendingDraft, draftRecoveryReason = nil, nil
      if session then update(session) else screen.setDraftIssue(nil) end
    else
      message(S.layout_helper_draft_write_failed)
    end
  end)
  MaterialAlertDialogBuilder(activity).setTitle(reason)
    .setItems(choices, function(_, position) actions[position + 1]() end)
    .setNegativeButton(android.R.string.cancel, nil).show()
  if session then update(session) else screen.setDraftIssue(reason) end
end

local function run(name, ...)
  if not session or leaving then return false end
  if draftLocked() and name ~= "select" and name ~= "setEditing" then
    offerDraft(pendingDraft, draftRecoveryReason or S.layout_helper_draft_unavailable)
    return false
  end
  local ok, changed, detail = pcall(session[name], ...)
  if not ok or (not changed and detail) then
    screen.error(tostring(ok and detail or changed))
    return false
  end
  if changed then update(session) end
  return changed == true
end

local function openCompatibility()
  local function launch()
    local ok, opened = pcall(ActivityUtil.open, "layouthelper_legacy", layoutPath, projectDir)
    if not ok or not opened then screen.error(S.layout_helper_wrong_format) end
  end
  MaterialAlertDialogBuilder(activity).setTitle(S.layout_helper_legacy)
    .setMessage(S.layout_helper_dynamic_warning .. "\n\n" .. S.layout_helper_legacy_hint)
    .setPositiveButton(S.layout_helper_run_dynamic, launch)
    .setNegativeButton(android.R.string.cancel, nil).show()
end

local function writeDraft(draft, ui)
  if draftLocked() then return false, "pending_draft" end
  if not session or not drafts then return false end
  local ok, written = pcall(drafts.write, draft, ui)
  if not ok or not written then return false end
  clearAdoptedDraft()
  return true
end

local function persistBeforeLeaving()
  local written, reason = writeDraft(session.getDraft(), screen.getDraft())
  if written then return true end
  if reason == "pending_draft" then offerDraft(pendingDraft, draftRecoveryReason or S.layout_helper_draft_unavailable)
  else screen.error(S.layout_helper_draft_write_failed) end
  return false
end

local function pendingEdit()
  if not session or leaving or draftLocked() then return nil end
  local candidate = session.getReview()
  if #candidate.changes > 0 then return candidate end
end

local function save(candidate)
  if not canSave or not candidate or leaving then return end
  if not persistBeforeLeaving() then return end
  leaving = true
  local ok, detail = pcall(function()
    this.result({ "apply_layout_edit", layoutPath, ticket, candidate.version, candidate.text })
  end)
  -- The caller clears the matching draft only after observing publication.
  if not ok then leaving = false; screen.error(tostring(detail)) end
end

local function reviewChanges()
  local candidate = pendingEdit()
  if candidate then screen.review(candidate.changes) end
end

local function copyChanges()
  local candidate = pendingEdit()
  if candidate then copy(candidate.text) end
end

local function returnLocation(action, version, value, ...)
  if screen.hasUnsavedChanges() and not persistBeforeLeaving() then return false end
  leaving = true
  local delivered, reason = pcall(this.result, { action, layoutPath, ticket, version, value, ... })
  if not delivered then leaving = false; screen.error(tostring(reason)) end
  return delivered
end

local function structure(action, value)
  if not session or leaving then return false end
  if action ~= "copy" and action ~= "source" then return run("structure", action, value) end
  local called, ok, detail, version = pcall(session.structure, action)
  if not called or not ok then
    screen.error(tostring(called and detail or ok or S.layout_helper_structure_failed))
    return false
  end
  if action == "copy" then copy(detail); return true end
  if not canSave then screen.error(S.layout_helper_source_unavailable); return false end
  return returnLocation("layout_source_location", version, tostring(detail))
end

local function openString(name)
  if not session or not canSave or leaving or not projectResources then return false end
  local key, displayed, version = session.stringResource(name)
  local language = tostring(projectResources.language or "")
  if not key or #displayed > 16 * 1024
      or not bind("com.nekolaska.layout.LayoutStringSource").locate(projectDir, language, key, displayed) then
    screen.error(S.layout_helper_string_missing)
    return false
  end
  return returnLocation("layout_string_location", version, key, language, displayed)
end

screen = Screen.new({
  canSave = canSave,
  mode = function(editing) return run("setEditing", editing) end,
  select = function(path) return run("select", path) end,
  change = function(name, value) return run("change", name, value) end,
  reset = function(name) return run("reset", name) end,
  undo = function() return run("undo") end,
  redo = function() return run("redo") end,
  save = function() save(pendingEdit()) end,
  copy = copyChanges,
  review = reviewChanges,
  structure = structure,
  openString = canSave and openString or nil,
  transform = function(mode) return run("setTransform", mode) end,
  legacy = openCompatibility,
  recoverDraft = function()
    if pendingDraft and draftRecoveryReason then offerDraft(pendingDraft, draftRecoveryReason) end
  end,
})

local function close()
  if leaving then return end
  local function finish(discard)
    if leaving then return end
    leaving = true
    local cleared = pendingDraft and pendingDraft.ticket == ticket or clearDraft()
    if not cleared then
      leaving = false
      screen.error(S.layout_helper_draft_write_failed)
      return
    end
    local finished, detail = pcall(activity.finish)
    leaving = activity.isFinishing()
    if not finished then screen.error(tostring(detail))
    elseif discard and leaving then clearAdoptedDraft() end
  end
  if not screen.hasUnsavedChanges() then finish(false); return end
  MaterialAlertDialogBuilder(activity)
    .setTitle(S.layout_helper)
    .setMessage(Copy.discardChanges)
    .setPositiveButton(S.layout_helper_discard, function() finish(true) end)
    .setNegativeButton(S.layout_helper_keep_editing, nil)
    .show()
end

this.addOnBackPressedCallback(close)

function onCreateOptionsMenu(menu)
  screen.addMenu(menu)
end

function onOptionsItemSelected(item)
  if item.getItemId() == android.R.id.home then
    close()
    return true
  end
end

local function restoreDraft(opened, record)
  local ui = record.ui
  return opened.restoreDraft(record.session, function()
    if ui == nil then return true end
    local field = type(ui) == "table" and ui.field
    if type(field) == "table" and type(field.path) == "string" then
      if not opened.select(field.path) or not opened.setEditing(true) then return false end
    end
    update(opened)
    return screen.restoreDraft(ui)
  end)
end

local function startPreview()
  if not prepared or activity.isFinishing() then return end
  local snapshot = prepared
  prepared = nil
  local ok, opened, detail = pcall(function()
    if not projectResources then
      projectResources = projectScope(bind("org.luaj.android.res").forProject, activity, projectDir)
      projectResources.env = _G
      projectResources.orientation = activity.resources.configuration.orientation
    end
    return Session.open(snapshot, true, projectScope)
  end)
  screen.ensureMounted()
  if not ok or not opened then
    prepared = snapshot
    local failure = tostring(ok and detail or opened)
    screen.showDynamicPreview(failure, startPreview, true)
    if pendingDraft then
      offerDraft(pendingDraft, pendingDraft.session.version ~= snapshot.version and S.layout_helper_draft_source_changed
        or S.layout_helper_draft_unavailable)
    end
    return
  end

  local record = pendingDraft
  local restored, reason, rollbackFailed
  if record then
    -- Keep the tentative session out of lifecycle callbacks and write actions until recovery finishes.
    restored, reason, rollbackFailed = restoreDraft(opened, record)
    if restored then
      if record.ticket ~= ticket then adoptedDraft = record end
      pendingDraft, draftRecoveryReason = nil, nil
    end
  end
  if rollbackFailed then
    mounted = nil
    screen.setCanvas(nil)
    screen.showDynamicPreview(nil, nil)
    screen.update({ editing = false, nodes = {}, properties = {}, note = S.layout_helper_draft_unavailable })
  else
    if not record then
      local _, errorDetail = opened.startEditing()
      reason = errorDetail
    end
    update(opened)
    session = opened
    session.setCanvasActions(screen.selectWidget, screen.canTransformCanvas, screen.error)
    session.setOnSelectionChanged(function() update(opened) end)
  end

  if restored then
    message(S.layout_helper_draft_restored)
  elseif record then
    offerDraft(record, reason == "source_changed" and S.layout_helper_draft_source_changed or S.layout_helper_draft_unavailable)
  elseif reason then
    screen.error(tostring(reason))
  end
end

local function initialize()
  if type(layoutPath) ~= "string" or layoutPath == "" then return nil, S.layout_helper_wrong_format end
  local ready, store = pcall(DraftStore.open, activity, layoutPath, ticket)
  if ready then
    drafts = store
    local read, draft, reason = pcall(drafts.read)
    pendingDraft = read and draft or nil
    if not read or reason then message(S.layout_helper_draft_unavailable) end
  end
  local file = File(layoutPath)
  if not file.isFile() then return nil, S.layout_helper_wrong_format end
  if type(projectDir) ~= "string" or projectDir == "" then projectDir = tostring(file.getParent()) end
  local config = activity.resources.configuration
  if (tonumber(config.fontScale) or 1) >= 1.3 then
    activity.setTitle(file.getName())
  else
    activity.getSupportActionBar().setSubtitle(file.getName())
  end
  projectPackages = package.path .. ";" .. projectDir .. "/?.lua"
  ColorUtil, ColorPrimary = colors, colors.getColorPrimary()
  local snapshot, reason = Session.prepare(layoutPath)
  if snapshot then snapshot.projectRoot = projectDir end
  return snapshot, reason
end

function onPause()
  if leaving or not session then return end
  if draftLocked() then return end
  local draft, ui = session.getDraft(), screen.getDraft()
  if not draft.dirty and not ui.field then
    failedSave = not clearDraft()
    return
  end
  failedSave = not writeDraft(draft, ui)
end

function onResume()
  if failedSave then
    failedSave = nil
    message(S.layout_helper_draft_write_failed)
  end
end

this.delay(1, function()
  if activity.isFinishing() then return end
  local ok, value, detail = pcall(initialize)
  if not ok or not value then
    local reason = ok and detail or value
    screen.update({ editing = false, nodes = {}, properties = {}, note = S.layout_helper_wrong_format })
    if pendingDraft then
      offerDraft(pendingDraft, S.layout_helper_draft_unavailable)
    elseif reason and reason ~= S.layout_helper_wrong_format then screen.error(tostring(reason)) end
    return
  end
  prepared = value
  -- Inspecting the source is inert. Creating project resources or inflating the
  -- layout can execute Lua even when the root was recognized as a literal table.
  screen.showDynamicPreview(value.notice, startPreview)
  if pendingDraft and pendingDraft.session.version ~= value.version then
    offerDraft(pendingDraft, S.layout_helper_draft_source_changed)
  end
end)
