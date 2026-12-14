-- Local-only editor comparison. The sample is data, never a Lua module.
local Session = require "EditorSession"
local Adapter = require "EditorAdapter"
local ProbeFile = require "ProbeFile"
local json = require "json"
local bind = luajava.bindClass
local Linear = bind "android.widget.LinearLayout"
local Params = bind "android.widget.LinearLayout$LayoutParams"
local Label = bind "android.widget.TextView"
local Button = bind "android.widget.Button"
local Legacy = bind "com.androlua.EnhancedLuaEditor"
local engine = luajava.kotlinObject("com.nekolaska.io.FileMutationEngine")
local prefs = activity.getSharedPreferences("editor-probe", 0)
local path = tostring(activity.getNoBackupFilesDir().getCanonicalPath()) .. "/sample.lua"

local storage = {}
function storage.observe()
  return json.decode(tostring(engine.observe(path)))
end
function storage.save(_, text, version)
  return json.decode(tostring(engine.saveText("", path, text, version)))
end
function storage.readDraft()
  local raw = tostring(prefs.getString("draft", ""))
  if raw ~= "" then return json.decode(raw) end
end
function storage.writeDraft(record)
  local edit = prefs.edit()
  if record then edit.putString("draft", json.encode(record)) else edit.remove("draft") end
  return edit.commit()
end

local file = ProbeFile.new(path, Session, storage)
local messages = {
  opened = "已打开", saved = "已保存", unchanged = "与磁盘一致",
  reloaded = "已重载磁盘", restored = "已恢复草稿，尚未保存", recovered = "已找回未保存内容",
  conflict = "磁盘已变化，先重载再恢复草稿", no_draft = "没有可恢复的草稿",
  partial = "写入结果待核实，请重载", save_first = "请先保存当前修改",
  save_failed = "保存失败", draft_failed = "草稿不可用", read_failed = "读取失败",
  external = "已改写磁盘，编辑区未变", draft = "草稿已保留"
}

local M = {}
function M.start(Pane, description)
  local root = Linear(activity)
  root.setOrientation(1)
  local title, status = Label(activity), Label(activity)
  title.setTextSize(18)
  title.setPadding(24, 16, 24, 0)
  status.setPadding(24, 4, 24, 8)
  root.addView(title, Params(-1, -2))
  root.addView(status, Params(-1, -2))
  local host = Linear(activity)
  root.addView(host, Params(-1, 0, 1))
  local editor, useSora, toggle
  local function report(key)
    status.setText((messages[key] or key) .. (file.hasDraft() and " · 有草稿" or ""))
  end
  local function show(text, caret, state)
    if not text then report(state); return end
    editor.loadText(text)
    editor.setSelection(caret)
    report(state)
  end
  local function mount(nextMode)
    local text, caret, state = file.open()
    if not text then report(state); return end
    if editor then editor.dispose(); host.removeAllViews() end
    useSora = nextMode
    local view = useSora and Pane(activity) or Legacy(activity)
    editor = (useSora and Adapter.sora or Adapter.luaEditor)(view, Session)
    editor.listen()
    host.addView(view, Params(-1, -1))
    title.setText((useSora and "Sora 0.24.7" or "LuaEditor") .. "   /   sample.lua")
    toggle.setText(useSora and "LuaEditor" or "Sora")
    show(text, caret, state)
  end
  local function save()
    local ok, state = file.save(editor.text(), editor.caret())
    report(state)
    return ok
  end
  local function row()
    local bar = Linear(activity)
    root.addView(bar, Params(-1, -2))
    return function(label, callback)
      local button = Button(activity)
      button.setAllCaps(false)
      button.setText(label)
      button.setOnClickListener(function()
        if editor then callback() end
      end)
      bar.addView(button, Params(0, -2, 1))
      return button
    end
  end
  local add = row()
  add("撤销", function() editor.undo() end)
  add("重做", function() editor.redo() end)
  add("保存", save)
  toggle = add("切换", function()
    if save() then
      mount(not useSora)
      prefs.edit().putBoolean("sora", useSora).apply()
    end
  end)
  add = row()
  add("重载磁盘", function() show(file.reload(editor.text(), editor.caret())) end)
  add("恢复草稿", function() show(file.restore(editor.text())) end)
  add("模拟改写", function()
    -- Snapshot the buffer before simulating a competing writer on the private fixture.
    local ok, state = file.pause(editor.text(), editor.caret())
    if not ok then report(state); return end
    local disk = storage.observe()
    if not disk.text then report("read_failed"); return end
    local result = storage.save(path, disk.text .. "\n-- external", disk.version)
    report(result.outcome == "committed" and "external" or "save_failed")
  end)
  local note = Label(activity)
  note.setTextSize(11)
  note.setGravity(17)
  note.setText("私有样本 · Sora Editor LGPL 2.1+ · " .. tostring(description):match("[^\n]+$"))
  root.addView(note, Params(-1, -2))
  activity.setContentView(root)
  local disk = storage.observe()
  if disk.kind == "missing" then
    storage.save(path, '-- 40\n-- 中文 😀\nlocal Tasks = require "app.tasks"\nTasks.load()\n', disk.version)
  end
  mount(prefs.getBoolean("sora", true))
  function onPause()
    if editor then
      local ok, state = file.pause(editor.text(), editor.caret())
      if not ok then report(state) end
    end
  end
  function onDestroy()
    if editor then editor.dispose(); editor = nil end
    Session.setCurrent(nil)
  end
end
return M
