local Screen = require "app.screen"
local Preferences = require "app.preferences"
local views = Screen.show(require "res.layout.main")
local ready = false

local function updatePreview()
  if not ready then return end
  views.status.setText("")
  local friendly = views.friendly.isChecked()
  views.preview.setText(friendly and res.string.friendly_greeting or res.string.formal_greeting)
  views.preview.setTextSize(views.large.isChecked() and 24 or 16)
end

local function loadSettings()
  local settings = Preferences.load()
  for _, control in ipairs({ views.friendly, views.standard, views.large }) do
    control.setEnabled(settings ~= nil)
  end
  views.save.setText(settings and res.string.save_settings or res.string.retry_load)
  if not settings then
    views.status.setText(res.string.load_failed)
    return
  end
  views.friendly.setChecked(settings.friendly)
  views.standard.setChecked(not settings.large)
  views.large.setChecked(settings.large)
  ready = true
  updatePreview()
end

views.friendly.setOnCheckedChangeListener(updatePreview)
views.sizes.setOnCheckedChangeListener(updatePreview)
views.save.setOnClickListener(function()
  if not ready then loadSettings(); return end
  local saved = Preferences.save({
    friendly = views.friendly.isChecked(),
    large = views.large.isChecked(),
  })
  views.status.setText(saved and res.string.saved or res.string.save_failed)
end)
loadSettings()
