-- Give each project its own state, even when several projects run inside the IDE.
local preferences = activity.getSharedPreferences({{packageNameLua}} .. ".sections", 0)
local State = {}

function State.load(entries)
  local state = {
    page = preferences.getInt("page", 1),
    showNotes = preferences.getBoolean("show_notes", true),
    saved = {},
  }
  for _, entry in ipairs(entries) do
    state.saved[entry.key] = preferences.getBoolean("saved_" .. entry.key, false)
  end
  return state
end

function State.setPage(page)
  preferences.edit().putInt("page", page).apply()
end

function State.setSaved(key, saved)
  preferences.edit().putBoolean("saved_" .. key, saved).apply()
end

function State.setShowNotes(show)
  preferences.edit().putBoolean("show_notes", show).apply()
end

return State
