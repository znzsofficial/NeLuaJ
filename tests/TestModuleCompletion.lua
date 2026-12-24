local base = ASSETS or 'legacy/app/src/main/assets/'
local session = assert(loadfile(base .. 'mods/editor/EditorSession.lua'))()
local completion = assert(loadfile(base .. 'mods/editor/EditorCompletion.lua'))()
assert(completion.fieldHint("local user: User={"))
assert(completion.fieldHint("name='Neko',\n  ag"))
assert(not completion.fieldHint("local age=18"))
assert(completion.resourceHint("text='@"))
assert(completion.resourceHint('textColor="@color/pr'))
assert(completion.resourceHint('textColor="?color/pr'))
assert(not completion.resourceHint("text='@@string/"))
local path, source, caret, active = '/p/main.lua', 'Tasks.lo', 8, true
local pending, selectName, shown, valid, calls, edits = nil, nil, nil, true, 0, 0
session.setCurrent(path)
local reads = 0
local controller = completion.members {
  session = session,
  root = function() return '/p' end,
  peek = function() if active then return caret, source end end,
  text = function() reads = reads + 1; return source end,
  run = function(work, done)
    assert(not pending, 'only one background request at once')
    calls = calls + 1
    pending = function() pending = nil; done(work()) end
  end,
  query = function(root, file, text, at)
    assert(root == '/p' and file == path and text == 'Tasks.lo' and at == 8)
    return {'load', start=6, version='v1'}
  end,
  valid = function(root, file, item)
    return valid and root == '/p' and file == path and item.version == 'v1'
  end,
  show = function(list, choose) shown, selectName = list, choose end,
  replace = function(binding, text, from, length, name, after)
    assert(session.isBinding(binding) and text == source)
    assert(from == 6 and length == 2 and name == 'load' and after == 10)
    edits = edits + 1
    source, caret = 'Tasks.load', after
    return true
  end,
}
local function request()
  active = false
  controller.tick()
  active = true
  controller.tick()
  pending()
  assert(shown[1] == 'load')
end
controller.tick()
controller.tick()
assert(calls == 1)
session.setCurrent('/p/b.lua')
session.setCurrent(path)
pending()
assert(not shown)
request()
controller.tick()
assert(calls == 2)
local stale = selectName
active = false
controller.tick()
stale('load')
assert(not pending and not shown)
request()
selectName('load')
caret = 7
pending()
assert(edits == 0)
caret = 8
request()
valid = false
selectName('load')
pending()
assert(edits == 0)
valid = true
request()
selectName('load')
source = 'Other.lo'
pending()
assert(edits == 0)
source = 'Tasks.lo'
request()
selectName('load')
pending()
assert(edits == 1 and source == 'Tasks.load' and not shown)
source, caret = 'Tasks.lo', 8
request()
local oldChoice = selectName
session.invalidateBuffer() -- composition outside the prefix, with unchanged size and caret
oldChoice('load')
assert(not pending and edits == 1)
local previousReads = reads
controller.tick(source)
assert(reads == previousReads, 'reuse the snapshot already read for this input tick')
assert(pending and not shown, 'unchanged suffix must not suppress a new revision')
pending()
assert(shown[1] == 'load')
selectName('load')
controller.dispose()
pending()
controller.tick()
assert(edits == 1 and not pending and not shown)
-- A Sora insertion may offer a shared word outside a project. The same
-- strip arbitrates both sources and never validates words as module files.
local words, composing, plain = {}, false, true
source, caret = 'ret', 3
local before = edits
local member = false
local lookup = completion.members {
  session = session,
  root = function() assert(not plain); return '/p' end,
  peek = function()
    if not composing then return caret, source, words, plain end
  end,
  text = function() return source end,
  run = function(work, done)
    assert(not pending)
    pending = function() pending = nil; done(work()) end
  end,
  query = function(root, file, text, at)
    assert(not plain and root == '/p' and file == path and at == 7 and text == 'math.ra')
    if member then return {'raise', start=5, version='v2'} end
  end,
  valid = function(root, file, item)
    assert(member and item.version == 'v2')
    return true
  end,
  show = function(list, choose) shown, selectName = list, choose end,
  replace = function(binding, text, from, length, name, after)
    assert(session.isBinding(binding) and text == source)
    assert(after == from + #name and length == caret - from)
    source, caret = source:sub(1,from) .. name, after
    edits = edits + 1
  end,
}
function words.complete(text, at)
  assert(text == source and at == caret and not member)
  if plain then return {'return', start=0, vocabulary=true} end
  return {'random', start=5, vocabulary=true}
end
lookup.tick()
pending()
assert(shown[1] == 'return')
local oldWord = selectName
composing = true
oldWord('return')
lookup.tick()
assert(not pending and not shown and edits == before)
composing = false
lookup.tick()
pending()
session.rebind(source)
selectName('return')
assert(edits == before and not pending)
lookup.tick()
pending()
selectName('return')
assert(source == 'return' and edits == before + 1 and not shown and not pending)
plain, source, caret = false, 'math.ra', 7
lookup.tick()
pending()
assert(shown[1] == 'random')
local oldPackage = selectName
member = true
session.invalidateBuffer()
lookup.tick()
pending()
assert(shown[1] == 'raise')
oldPackage('random')
assert(not pending and source == 'math.ra')
selectName('raise')
pending()
assert(source == 'math.raise' and edits == before + 2)
lookup.dispose()

-- Java hints also work in a standalone Lua buffer without a dictionary.
source, caret = 'f.comp', 6
local java = completion.members {
  session = session,
  peek = function() return caret, source, nil, true, true end,
  text = function() return source end,
  run = function(work, done) done(work()) end,
  javaQuery = function(text, at)
    assert(text == source and at == caret)
    if text == 'f.comp' then
      return {java=true, start=2, {insert='compareTo()', caret=10}}
    end
    return {java=true, start=at, {label='compareTo(File)'}}
  end,
  show = function(list, choose) shown, selectName = list, choose end,
  replace = function(binding, text, from, length, name, after)
    assert(session.isBinding(binding) and text == source)
    assert(from == 2 and length == 4 and after == 12)
    source, caret = source:sub(1,from) .. name, after
    edits = edits + 1
  end,
}
java.tick()
local stale, choice = selectName, shown[1]
session.invalidateBuffer()
stale(choice)
assert(source == 'f.comp')
java.tick()
selectName(shown[1])
assert(source == 'f.compareTo()' and caret == 12 and not shown)
java.tick()
selectName(shown[1])
assert(shown and edits == before + 3)
java.dispose()

-- Multiple edits while a lookup runs should deliver the newest result without
-- waiting for the next timer tick or starting concurrent workers.
local latest = completion.members {
  session = session,
  peek = function() return caret, source, nil, true, true end,
  text = function() return source end,
  run = function(work, done)
    assert(not pending)
    pending = function() pending = nil; done(work()) end
  end,
  javaQuery = function(text) return {java=true, {label=text}} end,
  show = function(list) shown = list end,
}
for _, prefix in ipairs({'u.', 'u.n', 'u.na'}) do
  source, caret = prefix, #prefix
  session.invalidateBuffer()
  latest.tick()
end
pending()
assert(not shown and pending)
pending()
assert(shown[1].label == 'u.na' and not pending)
latest.dispose()

-- The keyword or callee can be outside the UI's short suffix. The worker
-- returns UTF-16 bounds excluding punctuation after the path.
for _, tail in ipairs {
  'import "android.widget.Te', 'import "android.widget.Te"', "import 'Date'",
  "bindClass 'Da", 'luajava.bindClass("java.io.F")', 'android.widget.', 'java.io.F',
  'widget.TextView")',
} do assert(completion.classHint(tail), tail) end
assert(not completion.classHint('local x = 42'))
local head, prefix, suffix = 'luajava.bindClass("', 'java.io.F', '")'
source = head .. prefix .. suffix
caret = #source
local index = {}
local count, classQueries = 0, 0
function index.completeClass(text, at)
  classQueries = classQueries + 1
  assert(text == source and at == caret)
  return {java=true, start=#head, finish=#head+#prefix,
    {kind='class', label='java.io.File', insert='java.io.File', caret=#'java.io.File'+#suffix}}
end
local classLookup = completion.members {
  session = session,
  peek = function() return caret, source, nil, true, false, index end,
  text = function() return source end,
  run = function(work, done) done(work()) end,
  show = function(list, choose) shown, selectName = list, choose end,
  replace = function(binding, text, from, length, name, after)
    assert(session.isBinding(binding) and text == source)
    assert(from == #head and length == #prefix and name == 'java.io.File')
    count = count + 1
    source, caret = text:sub(1, from) .. name .. text:sub(from + length + 1), after
    session.observeText(source)
    return true
  end,
}
classLookup.tick()
local chooseClass, row = selectName, shown[1]
session.invalidateBuffer()
chooseClass(row)
assert(count == 0)
classLookup.tick()
selectName(shown[1])
assert(source == 'luajava.bindClass("java.io.File")' and caret == #source and count == 1 and not shown)
local acceptedQueries = classQueries
classLookup.tick()
assert(classQueries == acceptedQueries and not shown)
source, caret = head .. prefix .. suffix, #head + #prefix + #suffix
session.invalidateBuffer()
classLookup.tick()
assert(classQueries == acceptedQueries + 1 and shown)
classLookup.dispose()
-- A tap uses the same stale-result checks as edits but never offers a replacement.
local tap, previews = 1, 0
source, caret = 'local x=1; return x', 19
session.invalidateBuffer()
local hints = completion.members {
  session = session,
  peek = function() return caret, tostring(tap), nil, true, true, nil, true, true end,
  javaQuery = function() error('no editable rows during composition') end,
  text = function() return source end,
  run = function(work, done) pending = function() pending = nil; done(work()) end end,
  inspect = function(text, at)
    assert(text == 'local x=1; return x' and at == 19)
    return {{kind='local', label='x', rename=true}}
  end,
  show = function(list, choose) shown, selectName = list, choose end,
  rename = function(binding, text, at, name)
    assert(session.isBinding(binding) and text == source and at == caret and name == 'x')
    previews = previews + 1
  end,
  replace = function() error('read-only hint inserted text') end,
}
hints.tick()
tap = 2
pending()
assert(not shown)
hints.tick()
session.invalidateBuffer()
pending()
assert(not shown)
hints.tick()
pending()
assert(shown[1].label == 'x')
selectName('x')
assert(not pending)
hints.tick()
assert(not pending)
local stalePreview, staleItem = selectName, shown[1]
session.invalidateBuffer()
stalePreview(staleItem)
assert(previews == 0)
hints.tick()
pending()
selectName(shown[1])
assert(previews == 1 and not shown)
hints.dispose()
assert(not shown)
print('ALL-PASS: scoped member completion and Sora vocabulary')
