local bindClass = luajava.bindClass
local TextWatcher = bindClass "android.text.TextWatcher"
local View = bindClass "android.view.View"
local ViewCompat = bindClass "androidx.core.view.ViewCompat"
local Screen = require "app.screen"
local Repository = require "app.repository"
local rowLayout = require "res.layout.record_row"
local strings = res.string
local views = Screen.show(require "res.layout.main")
local context = activity.getApplicationContext()
ViewCompat.setAccessibilityHeading(views.editorTitle, true)
ViewCompat.setAccessibilityHeading(views.collectionTitle, true)

local destroyed, ready = false, false
local operation
local query = ""
local editing

local function trim(value)
  return value:match("^%s*(.-)%s*$")
end

local function readEditor()
  return {
    title = tostring(views.title.getText()),
    category = tostring(views.category.getText()),
    notes = tostring(views.notes.getText()),
  }
end

local function editorMessage(message)
  views.editorStatus.setText(message or "")
  views.editorStatus.setVisibility(message and View.VISIBLE or View.GONE)
end

local function resultsMessage(message, canRetry)
  views.resultsStatus.setText(message or "")
  views.resultsStatus.setVisibility(message and View.VISIBLE or View.GONE)
  views.retry.setVisibility(canRetry and View.VISIBLE or View.GONE)
end

local function setEditor(record)
  editing = record
  views.editorTitle.setText(record and strings.edit_heading or strings.add_heading)
  views.save.setText(record and strings.save_action or strings.add_action)
  views.cancel.setText(record and strings.cancel_action or strings.clear_action)
  views.title.setText(record and record.title or "")
  views.category.setText(record and record.category or "")
  views.notes.setText(record and record.notes or "")
  views.titleBox.setError(nil)
  views.categoryBox.setError(nil)
  views.notesBox.setError(nil)
  editorMessage(nil)
end

local function editRecord(record)
  if destroyed or operation or not ready then return end
  if not editing or editing.id ~= record.id then
    local draft = readEditor()
    if draft.title ~= (editing and editing.title or "")
        or draft.category ~= (editing and editing.category or "")
        or draft.notes ~= (editing and editing.notes or "") then
      editorMessage(strings.finish_draft)
    else
      setEditor(record)
    end
  end
  views.title.requestFocus()
  views.page.scrollTo(0, 0)
end

local function renderRecords(records, searched)
  views.rows.removeAllViews()
  for _, record in ipairs(records) do
    local row = {}
    local root = loadlayout(rowLayout, row)
    row.recordTitle.setText(record.title)
    row.recordCategory.setText(record.category)
    row.recordCategory.setVisibility(record.category == "" and View.GONE or View.VISIBLE)
    row.recordNotes.setText(record.notes)
    row.recordNotes.setVisibility(record.notes == "" and View.GONE or View.VISIBLE)
    row.edit.setContentDescription(strings.edit_record:format(record.title))
    row.edit.setOnClickListener(function() editRecord(record) end)
    views.rows.addView(root)
  end
  views.rows.setVisibility(View.VISIBLE)
  if #records == 0 then
    resultsMessage(searched == "" and strings.empty_collection or strings.no_matches)
  else
    resultsMessage(nil)
  end
end

local function updateControls()
  local saving = operation == "save"
  views.save.setEnabled(ready and operation == nil)
  views.cancel.setEnabled(not saving)
  views.titleBox.setEnabled(not saving)
  views.categoryBox.setEnabled(not saving)
  views.notesBox.setEnabled(not saving)
end

local function runStorage(work, complete)
  xTask {
    dispatcher = "io",
    task = function()
      -- Expected storage failures are shown inline, with the current draft kept.
      local ok, result = pcall(work)
      if ok then return result end
    end,
    callback = function(result)
      if not destroyed then complete(result) end
    end,
  }
end

local function loadRecords()
  if destroyed or operation then return end
  operation = "search"
  local searched = query
  updateControls()
  views.rows.setVisibility(View.GONE)
  resultsMessage(strings.loading)
  runStorage(function() return Repository.search(context, searched) end, function(result)
    operation = nil
    -- Coalesce text changes while one query is in flight and ignore its stale result.
    if searched ~= query then return loadRecords() end
    ready = result ~= nil and result.records ~= nil
    if ready then
      renderRecords(result.records, searched)
    elseif result and result.error == "unsupported_database" then
      resultsMessage(strings.unsupported_database)
    else
      resultsMessage(strings.load_failed, true)
    end
    updateControls()
  end)
end

local function validate(record)
  local titleError
  if record.title == "" then
    titleError = strings.title_required
  elseif utf8.len(record.title) > 120 then
    titleError = strings.title_too_long
  end
  local categoryError = utf8.len(record.category) > 80 and strings.category_too_long or nil
  local notesError = utf8.len(record.notes) > 4000 and strings.notes_too_long or nil
  views.titleBox.setError(titleError)
  views.categoryBox.setError(categoryError)
  views.notesBox.setError(notesError)
  local invalid = titleError and views.title or categoryError and views.category or notesError and views.notes
  if invalid then invalid.requestFocus() end
  return not invalid
end

views.save.setOnClickListener(function()
  if destroyed or operation or not ready then return end
  local record = readEditor()
  record.id = editing and editing.id
  record.title = trim(record.title)
  record.category = trim(record.category)
  editorMessage(nil)
  if not validate(record) then return end

  operation = "save"
  updateControls()
  editorMessage(strings.saving)
  views.rows.setVisibility(View.GONE)
  runStorage(function() return Repository.save(context, record) end, function(result)
    operation = nil
    if result and result.saved then
      setEditor(nil)
      editorMessage(strings.saved)
    else
      -- Leave the draft and edit target intact until a save is confirmed.
      local reason = result and result.error
      editorMessage(reason and strings[reason] or strings.save_failed)
    end
    loadRecords()
  end)
end)

views.cancel.setOnClickListener(function()
  if not destroyed and operation ~= "save" then setEditor(nil) end
end)
views.retry.setOnClickListener(loadRecords)
views.search.addTextChangedListener(TextWatcher {
  afterTextChanged = function(value)
    local nextQuery = trim(tostring(value or ""))
    if nextQuery == query then return end
    query = nextQuery
    loadRecords()
  end,
})

function onDestroy()
  -- xTask is lifecycle-scoped. Blocking work can finish closing its handles.
  destroyed = true
end

loadRecords()
