local Screen = require "app.screen"
local DocumentIO = require "app.document_io"
local layout = require "res.layout.main"
local views = Screen.show(layout)
local strings = res.string
local JSON_MIME = "application/json"
local VISIBLE = 0

local current
local busy, destroyed = false, false

local function setBusy(value, message)
  busy = value
  views.open.setEnabled(not busy)
  views.sample.setEnabled(not busy)
  views.export.setEnabled(not busy and current ~= nil)
  views.status.setText(message)
end

local function requestDocument(launch, prompt, cancelled, onSelected)
  setBusy(true, prompt)
  local launched = pcall(launch, function(uri)
    if destroyed then return end
    if uri == nil then
      setBusy(false, cancelled)
    else
      onSelected(uri)
    end
  end)
  if not launched then setBusy(false, strings.picker_failed) end
end

local function runIO(status, task, done)
  setBusy(true, status)
  local started = pcall(xTask, task, function(result, problem)
    if not destroyed then done(result, problem) end
  end, "io")
  if not started then done() end
end

local function importDocument(task, fromSample)
  runIO(fromSample and strings.reading_sample or strings.reading, task, function(document, problem)
    if not document then
      local fallback = fromSample and strings.sample_failed or strings.read_failed
      local message = problem and strings[problem] or fallback
      if current then message = message .. "\n" .. strings.previous_preview end
      setBusy(false, message)
      return
    end

    current = document
    views.summary.setText(strings.preview_summary:format(strings[document.kind], document.size))
    views.preview.setText(document.excerpt)
    views.previewPanel.setVisibility(VISIBLE)
    setBusy(false, fromSample and strings.sample_loaded or strings.loaded)
  end)
end

views.open.setOnClickListener(function()
  if busy or destroyed then return end
  requestDocument(function(callback)
    saf.pickDocument(JSON_MIME, callback)
  end, strings.open_prompt, strings.open_cancelled, function(uri)
    importDocument(function() return DocumentIO.read(uri) end)
  end)
end)

views.sample.setOnClickListener(function()
  if busy or destroyed then return end
  importDocument(DocumentIO.readSample, true)
end)

views.export.setOnClickListener(function()
  local document = current
  if busy or destroyed or not document then return end
  requestDocument(function(callback)
    saf.createDocument("export.json", JSON_MIME, callback)
  end, strings.export_prompt, strings.export_cancelled, function(uri)
    runIO(strings.writing, function() return DocumentIO.write(uri, document) end, function(saved)
      setBusy(false, saved and strings.saved or strings.write_failed)
    end)
  end)
end)

function onDestroy()
  -- xTask belongs to the Activity lifecycle; ignore any late picker result too.
  destroyed = true
  current = nil
end

setBusy(false, strings.no_document)
