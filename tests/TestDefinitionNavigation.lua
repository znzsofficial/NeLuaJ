local assets = ASSETS or 'legacy/app/src/main/assets/'
local session = assert(loadfile(assets .. 'mods/editor/EditorSession.lua'))()
local nav = assert(loadfile(assets .. 'mods/editor/DefinitionNavigation.lua'))()
local a, b = '/project/main.lua', '/project/tasks.lua'
local text, caret, complete, blocked, message = 'Tasks.run()', 7
local exists = true
local results, choose, valid, shown
session.setCurrent(a)
local adapter = assert(loadfile(assets .. 'mods/editor/EditorAdapter.lua'))()
local anchor
local view = {
  getText = function()
    return {toString = function() return text end, length = function() return 80 end}
  end,
  getCaretPosition = function() return caret end,
  getSelectionStart = function() return anchor or caret end,
  getSelectionEnd = function() return caret end,
  setSelection = function(value) caret, anchor = value, nil end,
}
local editor = adapter.luaEditor(view, session)
local controller = nav.new {
  editor = function() return editor end, current = session.current, root = function() return '/project' end,
  message = function(value) message = value end,
  run = function(work, done) complete = function() done(work()) end end,
  valid = function() return exists end,
  locate = function() return {path = b, offset = 22, version = 'expected'} end,
  outline = function(buffer, filter)
    assert(buffer == text and filter == 'run')
    return {{offset = 4, label = 'run()'}}
  end,
  showOutline = function(list, select) choose = select end,
  references = function(_, path, buffer, position)
    assert(path == a and text == buffer and caret == position)
    return results
  end,
  confirm = function(list, hit) return valid and list == results and hit == results[2] end,
  diagnose = function(root, path, buffer)
    assert(root == '/project' and path == a and buffer == text)
    return results
  end,
  validIssue = function(root, path, hit) return valid and path == a and hit == results[1] end,
  show = function(list, select)
    shown, choose = list, select
  end,
  load = function(path, version)
    if blocked then return false, 'save_failed' end
    if path == b then assert(version == 'expected') end
    session.setCurrent(path)
    return true
  end,
}
controller.outline('run')
complete()
session.invalidateBuffer()
choose(1)
assert(caret == 7)
controller.outline('run')
complete()
choose(1)
assert(caret == 4)
controller.jump(true)
complete()
assert(caret == 7)
controller.jump(false)
anchor = 1
complete()
assert(session.current() == a and caret == 7 and anchor == 1, "a changed selection cancels a pending jump")
anchor = nil
controller.jump(false)
session.invalidateBuffer()
complete()
assert(session.current() == a, "restoring text before callback cannot restore an old request")
controller.jump(false)
session.setCurrent(b)
session.setCurrent(a)
complete()
assert(session.current() == a and caret == 7)
controller.jump(false)
text = 'Tasks.other()'
complete()
assert(session.current() == a)
controller.jump(false)
caret = 8
complete()
assert(session.current() == a)
controller.jump(true)
assert(message == 'definition_no_history')
controller.jump(false)
complete()
assert(session.current() == b and caret == 22)
blocked = true
controller.jump(true)
complete()
assert(message == 'save_fail' and session.current() == b)
blocked = false
controller.jump(true)
complete()
assert(session.current() == a and caret == 8)
controller.jump(false)
local older = complete
controller.jump(false)
older()
assert(session.current() == a)
complete()
assert(session.current() == b)
exists = false
controller.jump(true)
complete()
assert(session.current() == b and message == 'navigation_file_missing')
controller.jump(true)
assert(message == 'definition_no_history')
session.setCurrent(a)
controller.jump(false)
controller.dispose()
complete()
assert(session.current() == a)
caret = 8
controller.references()
complete()
assert(message == 'definition_missing' and not shown)
results = {}
controller.references()
complete()
assert(message == 'references_empty' and not shown)
results.partial = true
controller.references()
complete()
assert(message == 'references_partial' and not shown)
results = {{path = a, offset = 4}, {path = b, offset = 44, version = 'expected'}, partial = true}
controller.references()
complete()
assert(shown == results and session.current() == a)
local stale = choose
controller.jump(true)
stale(2)
assert(message == 'definition_no_history' and session.current() == a)
controller.references()
complete()
text = 'edited with dialog open'
choose(2)
assert(session.current() == a)
controller.references()
complete()
choose(2)
complete()
assert(message == 'navigation_file_failed' and session.current() == a)
valid, blocked = true, true
controller.references()
complete()
choose(2)
complete()
assert(message == 'save_fail' and session.current() == a)
blocked = false
controller.jump(true)
assert(message == 'definition_no_history')
controller.references()
complete()
choose(2)
complete()
assert(session.current() == b and caret == 44)
exists = true
controller.jump(true)
complete()
assert(session.current() == a and caret == 8)
results = {{path = a, offset = 12, symbol = 'loda'}}
controller.diagnose()
complete()
assert(shown == results)
valid = false
choose(1)
complete()
assert(caret == 8 and message == 'navigation_file_failed')
valid = true
controller.diagnose()
complete()
choose(1)
complete()
assert(caret == 12 and session.current() == a)
controller.jump(true)
complete()
assert(caret == 8)
results = {checked = 1}
controller.diagnose()
complete()
assert(message == 'module_calls_empty')
results.checked = 0
controller.diagnose()
complete()
assert(message == 'module_calls_none')
results.partial = true
controller.diagnose()
complete()
assert(message == 'module_calls_partial')
-- The optional Sora renderer shares the list and validates each distinct
-- import on the worker. Every display still needs the original editor binding.
local painted, checks, opened = nil, 0, 0
function editor.moduleDiagnostics(source, items, titleFormat, messageFormat)
  if items then
    assert(source == text and titleFormat == 'title' and messageFormat == 'message')
  end
  painted = items
end
local issue = {offset=6, symbol='loda', spec='app.tasks', ['module']=b, version='old'}
local issues = {issue, {offset=19, symbol='bad', spec='app.tasks', ['module']=b, version='old'}, partial=true}
local validVersion = true
local inline = nav.new {
  editor = function() return editor end, current = session.current, root = function() return '/project' end,
  message = function(key) message = key end,
  issueTitle = 'title', issueMessage = 'message',
  run = function(work, done) complete = function() done(work()) end end,
  diagnose = function() return issues end,
  validIssue = function(_, _, hit)
    checks = checks + 1
    return validVersion and hit.version == 'old'
  end,
  show = function(list, select, isCheck)
    assert(list == issues and isCheck and painted == list)
    opened, choose = opened + 1, select
  end,
}
text, caret = 'Tasks.loda() Tasks.bad()', 0
inline.diagnose()
complete()
assert(painted == issues and checks == 1 and opened == 1)
validVersion = false
choose(1)
complete()
assert(not painted and caret == 0 and message == 'navigation_file_failed')
inline.diagnose()
complete()
assert(not painted and opened == 1 and message == 'navigation_file_failed')
validVersion = true
inline.diagnose()
session.invalidateBuffer()
complete()
assert(not painted and opened == 1)
inline.diagnose()
local pending = complete
inline.clearDiagnostics()
pending()
assert(not painted and opened == 1)
inline.diagnose()
complete()
assert(painted == issues and opened == 2)
inline.diagnose()
assert(not painted)
issues = {checked=1}
complete()
assert(not painted and opened == 2 and message == 'module_calls_empty')
print('ALL-PASS: definition navigation and versioned module diagnostics')
