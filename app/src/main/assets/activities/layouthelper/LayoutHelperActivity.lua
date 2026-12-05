local layoutPath, projectDir, ticket = ...
local bind = luajava.bindClass
bindClass = bind
local File = bind "java.io.File"
local MaterialAlertDialogBuilder = bind "com.google.android.material.dialog.MaterialAlertDialogBuilder"
local ColorDrawable = bind "android.graphics.drawable.ColorDrawable"
local Snackbar = bind "com.google.android.material.snackbar.Snackbar"

this.dynamicColor()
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
local session, screen, mounted, prepared, drafts, pendingDraft
local projectResources, projectPackages, failedSave, leaving
local offerDraft

local function draftLocked()
  return pendingDraft and canSave and pendingDraft.ticket == ticket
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
  local pause, resume, option = onPause, onResume, onOptionsItemSelected
  res, loaded.res, pkg.path = projectResources or original, projectResources or originalLoaded, projectPackages
  local result = table.pack(pcall(fn, ...))
  projectPackages = pkg.path
  res, package, loaded.res, pkg.path = original, pkg, originalLoaded, originalPath
  onPause, onResume, onOptionsItemSelected = pause, resume, option
  if not result[1] then error(result[2], 0) end
  return table.unpack(result, 2, result.n)
end

local function update()
  local view = session.getView()
  if view ~= mounted then
    screen.setCanvas(view)
    mounted = view
  end
  local state = session.state()
  if state.selected and not canSave then state.selected.line = nil end
  screen.update(state)
end

local function run(name, ...)
  if not session then return false end
  if draftLocked() and name ~= "select" and name ~= "setEditing" then
    offerDraft(pendingDraft, S.layout_helper_draft_unavailable)
    return false
  end
  local ok, changed, detail = pcall(session[name], ...)
  if not ok or (not changed and detail) then
    screen.error(tostring(ok and detail or changed))
    return false
  end
  if changed then update() end
  return true
end

local function openCompatibility()
  local function launch()
    local ok, opened = pcall(ActivityUtil.open, "layouthelper_legacy", layoutPath, projectDir)
    if not ok or not opened then screen.error(S.layout_helper_wrong_format) end
  end
  if session then
    launch()
  else
    MaterialAlertDialogBuilder(activity).setTitle(S.layout_helper_legacy)
      .setMessage(S.layout_helper_dynamic_warning)
      .setPositiveButton(S.layout_helper_run_dynamic, launch)
      .setNegativeButton(android.R.string.cancel, nil).show()
  end
end

local function clearDraft(record)
  if not drafts then return true end
  local ok, cleared = pcall(drafts.clear, record)
  return ok and cleared
end

offerDraft = function(record, reason, fieldOnly)
  local choices, actions = {}, {}
  local function add(label, callback)
    choices[#choices + 1], actions[#actions + 1] = label, callback
  end
  local saved = record.session
  local field = type(record.ui) == "table" and record.ui.field
  if not fieldOnly and saved.dirty and type(saved.text) == "string" then
    add(S.layout_helper_copy_candidate, function() copy(saved.text) end)
  end
  if type(field) == "table" and type(field.text) == "string" then
    add(S.layout_helper_copy_draft, function() copy(field.text) end)
  end
  add(S.layout_helper_draft_discard, function()
    if clearDraft(record) then pendingDraft = nil else message(S.layout_helper_draft_write_failed) end
  end)
  MaterialAlertDialogBuilder(activity).setTitle(reason)
    .setItems(choices, function(_, position) actions[position + 1]() end)
    .setNegativeButton(android.R.string.cancel, nil).show()
end

local function writeDraft(draft, ui)
  if draftLocked() then return false, "pending_draft" end
  if not session or not drafts then return false end
  local ok, written = pcall(drafts.write, draft, ui)
  return ok and written
end

local function persistBeforeLeaving()
  local written, reason = writeDraft(session.getDraft(), screen.getDraft())
  if written then return true end
  if reason == "pending_draft" then offerDraft(pendingDraft, S.layout_helper_draft_unavailable)
  else screen.error(S.layout_helper_draft_write_failed) end
  return false
end

local function pendingEdit()
  if not session or leaving then return nil end
  local candidate = session.getReview()
  if #candidate.changes > 0 then return candidate end
end

local function save(candidate)
  if not candidate or leaving then return end
  if not canSave then copy(candidate.text); return end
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
  if candidate then screen.review(candidate.changes, function() save(candidate) end) end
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
  if screen.hasUnappliedChanges() and not persistBeforeLeaving() then return false end
  leaving = true
  local delivered, reason = pcall(function()
    this.result({ "layout_source_location", layoutPath, ticket, version, tostring(detail) })
  end)
  if not delivered then leaving = false; screen.error(tostring(reason)) end
  return delivered
end

screen = Screen.new({
  mode = function(editing) return run("setEditing", editing) end,
  select = function(path) return run("select", path) end,
  change = function(name, value) return run("change", name, value) end,
  reset = function(name) return run("reset", name) end,
  undo = function() return run("undo") end,
  redo = function() return run("redo") end,
  saveText = canSave and S.layout_helper_save_source or S.layout_helper_copy_candidate,
  save = function() save(pendingEdit()) end,
  review = reviewChanges,
  structure = structure,
  transform = function(mode) return run("setTransform", mode) end,
  legacy = openCompatibility,
})

local function close()
  local function finish()
    leaving = true
    local cleared = pendingDraft and pendingDraft.ticket == ticket or clearDraft()
    if not cleared then
      leaving = false
      screen.error(S.layout_helper_draft_write_failed)
      return
    end
    activity.finish()
  end
  if not screen.hasUnappliedChanges() then finish(); return end
  MaterialAlertDialogBuilder(activity)
    .setTitle(S.layout_helper)
    .setMessage(S.layout_helper_discard_message)
    .setPositiveButton(S.layout_helper_discard, finish)
    .setNegativeButton(S.layout_helper_keep_editing, nil)
    .show()
end

this.addOnBackPressedCallback(close)

function onOptionsItemSelected(item)
  if item.getItemId() == android.R.id.home then
    close()
    return true
  end
end

local function restoreDraft()
  if not pendingDraft then return end
  local restored, reason = session.restoreDraft(pendingDraft.session)
  local ui = pendingDraft.ui
  if restored and type(ui) == "table" and type(ui.field) == "table" and type(ui.field.path) == "string" then
    session.setEditing(true)
    session.select(ui.field.path)
  end
  update()
  if not restored then
    offerDraft(pendingDraft, reason == "source_changed" and S.layout_helper_draft_source_changed
      or S.layout_helper_draft_unavailable)
    return
  end
  if ui and not screen.restoreDraft(ui) then
    offerDraft(pendingDraft, S.layout_helper_draft_unavailable, true)
  else
    message(S.layout_helper_draft_restored)
    pendingDraft = nil
  end
end

local function startPreview(allowDynamic)
  if session or activity.isFinishing() then return end
  local ok, opened, detail = pcall(function()
    if not projectResources then
      projectResources = projectScope(bind("org.luaj.android.res").forProject, activity, projectDir)
      projectResources.env = _G
      projectResources.orientation = activity.resources.configuration.orientation
    end
    return Session.open(prepared, allowDynamic, projectScope)
  end)
  screen.ensureMounted()
  if not ok or not opened then
    screen.error(tostring(ok and detail or opened))
    return
  end
  session = opened
  session.setOnSelectionChanged(update)
  if pendingDraft then restoreDraft() else update() end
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
  activity.getSupportActionBar().setSubtitle(file.getName())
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
  if not screen.hasUnappliedChanges() then ui.field = nil end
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
  screen.showDynamicPreview(prepared.notice, function() startPreview(true) end)
  if pendingDraft and pendingDraft.session.version ~= prepared.version then
    offerDraft(pendingDraft, S.layout_helper_draft_source_changed)
  end
end)
