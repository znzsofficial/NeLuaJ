--- 内置补全使用共享词表，工程成员只在当前编辑器显示。
local _M = {}

-- Only inspect the short UI suffix here. The worker checks the actual tokens
-- and scope, including calls whose start falls outside this window.
function _M.classHint(tail)
    return tail:match('[%w_]%.([%w_]*)$') or tail:match([[["'][%w_%.]+["']?%s*%)?$]])
        or tail:match([[^[%w_%.]+["']%s*%)?$]])
end

-- Shape, scope and duplicate checks belong to the background parser.
function _M.fieldHint(tail)
    return tail:match('[{,;]%s*[%w_]*$')
end

function _M.resourceHint(tail)
    return tail:match([[["'][?@][%w_]*/?[%w_]*$]])
end

-- At most one worker. Coalesce edits into a fresh peek when the worker returns.
function _M.members(env)
    local active, busy, disposed, refresh
    local controller = {}

    local function finished()
        busy = false
        if refresh and not disposed then
            refresh = false
            controller.tick()
            return true
        end
        return false
    end

    local function clear()
        if active then
            active = nil
            env.show(nil)
        end
    end

    function controller.dispose()
        disposed = true
        clear()
    end

    function controller.tick(changedText)
        if disposed then return end
        local path = env.session.current()
        if not path or not path:match('%.lua$') then return clear() end
        local caret, hint, words, plain, java, classes, inspect, composing = env.peek()
        if not caret then return clear() end
        if active and env.session.isBinding(active) and active.caret == caret and active.hint == hint
            and active.bufferRevision == env.session.identity().bufferRevision then return end
        clear()
        if busy then refresh = true return end
        local root
        if not plain then root = env.root(path) end
        if not inspect and not root and not words and not java and not classes then return end
        local text = changedText or env.text()
        local request = env.session.identity(text)
        request.caret, request.hint = caret, hint
        active, busy = request, true
        local function current()
            if request ~= active or not env.session.isBinding(request) then return false end
            local at, currentHint = env.peek()
            return at == caret and currentHint == hint and (plain or env.root(path) == root)
                and env.session.observeText(env.text()) == request.bufferRevision
        end
        -- A project binding wins. Never show two candidate strips for one prefix.
        env.run(function()
            local list = inspect and env.inspect(text, caret)
            if composing then return list end
            if not list and root then list = env.query(root, path, text, caret) end
            if not list and java then list = env.javaQuery(text, caret) end
            if not list and classes then list = classes.completeClass(text, caret) end
            if list then return list end
            if words then return words.complete(text, caret) end
        end, function(list)
            if finished() then return end
            if not list or not current() then return end
            if list[1] and type(list[1]) == "table" and list[1].kind == "local" then
                return env.show(list, function(item)
                    if item ~= list[1] or not item.rename or not current() then return end
                    clear()
                    env.rename(request, text, caret, item.label)
                end)
            end
            env.show(list, function(name)
                if busy or not current() then return end
                -- Signature rows only describe the call. A method edit can place
                -- the caret inside the inserted pair in the same undo operation.
                local offset, isClass
                if list.java then
                    if type(name) ~= 'table' or not name.insert then return end
                    isClass = name.kind == "class"
                    offset, name = name.caret, name.insert
                end
                local function applyChoice()
                    local after = list.start + (offset or #name)
                    local applied = env.replace(request, text, list.start, (list.finish or caret) - list.start,
                        name, after)
                    -- File is also a prefix of FileInputStream. Keep the accepted
                    -- snapshot quiet until the caret moves or the text changes.
                    if applied and isClass and not disposed and env.session.isBinding(request) then
                        local at, tail = env.peek()
                        if at == after then
                            active = env.session.identity()
                            active.caret, active.hint = at, tail
                        end
                    end
                end
                if list.vocabulary or list.java then
                    clear()
                    return applyChoice()
                end
                busy = true
                env.show(nil)
                env.run(function() return env.valid(root, path, list) end, function(valid)
                    if finished() then return end
                    if request ~= active then return end
                    local apply = valid and current()
                    active = nil
                    if apply then applyChoice() end
                end)
            end)
        end)
    end
    return controller
end

function _M.install(editor, dictionary)
    thread(function(target, bindClass, dictionary)
        if dictionary then
            -- Copy only built-ins. Never import TextWarrior's current buffer words.
            local language = bindClass("com.myopicmobile.textwarrior.common.LanguageLua").getInstance()
            target.addNames(language.getKeywords()).addNames(language.getNames())
        end
        local LuaActivity = bindClass "com.androlua.LuaActivity"
        local methods, seen = {}, {}
        for _, method in (LuaActivity.getMethods()) do
            local name = tostring(method.getName())
            if not name:find("%$") and not seen[name] then
                seen[name] = true
                methods[#methods + 1] = name .. "()"
            end
        end
        methods[#methods + 1] = "themeUtil"
        ClassesNames.ensure()
        if dictionary and ClassesNames.top_classes then target.addClasses(ClassesNames.top_classes) end
        local classes = ClassesNames.simple_top_classes
        local names = {
            "onKeyDown", "onKeyUp", "onKeyLongPress", "onKeyShortcut",
            "onCreate", "onStart", "onResume",
            "onPause", "onStop", "onDestroy", "onError", "onReceive",
            "onActivityResult", "onResult", "onNightModeChanged",
            "onContentChanged", "onConfigurationChanged",
            "onContextItemSelected", "onCreateContextMenu",
            "onCreateOptionsMenu", "onOptionsItemSelected", "onRequestPermissionsResult",
            "onClick", "onTouch", "onLongClick", "onPanelClosed",
            "onSupportActionModeStarted", "onSupportActionModeFinished",
            "onItemClick", "onItemLongClick", "onVersionChanged", "this", "android"
        }
        local base = #names
        if classes then
            for index = 0, #classes - 1 do
                names[base + index + 1] = classes[index]
            end
        end
        target.addNames(names)
            .addNames({ "byte", "boolean", "short", "int", "long", "float", "double", "char" })
            .addNames({ "R", "dump", "toutf8", "loadlayout", "printf", "thread", "xTask", "lazy" })
            .addPackage("activity", methods)
            .addPackage("this", methods)
            .addPackage("debug", { "debug", "gethook", "getinfo", "getlocal", "getmetatable", "getregistry", "getupvalue", "getuservalue", "sethook", "setlocal", "setmetatable", "setupvalue", "setuservalue", "traceback", "upvalueid", "upvaluejoin" })
            .addPackage("coroutine", { "create", "resume", "running", "status", "wrap", "yield" })
            .addPackage("math", { "abs", "acos", "asin", "atan", "atan2", "ceil", "cos", "cosh", "deg", "exp", "floor", "fmod", "frexp", "huge", "ldexp", "log", "max", "min", "modf", "pi", "pow", "rad", "random", "randomseed", "sin", "sinh", "sqrt", "tan", "tanh" })
            .addPackage("string", { "byte", "char", "dump", "find", "format", "gfind", "gmatch", "gsub", "len", "lower", "match", "pack", "rep", "reverse", "sub", "toutf8", "unpack", "upper" })
            .addPackage("utf8", { "byte", "char", "find", "format", "gfind", "gmatch", "gsub", "len", "lower", "match", "rep", "reverse", "sub", "upper" })
            .addPackage("bit32", { "arshift", "band", "bnot", "bor", "btest", "bxor", "extract", "lrotate", "lshift", "replace", "rrotate", "rshift" })
            .addPackage("table", { "add", "clear", "clone", "concat", "const", "copy", "dump", "find", "foreach", "foreachi", "gfind", "insert", "pack", "remove", "size", "sort", "sub", "unpack" })
            .addPackage("os", { "clock", "date", "difftime", "execute", "exit", "getenv", "remove", "rename", "setlocale", "time", "tmpname" })
            .addPackage("file", { "exists", "info", "list", "mkdir", "readall", "save", "type" })
            .addPackage("json", { "decode", "encode" })
            .addPackage("okHttp", { "get", "unsafe", "post", "postText", "postJson" })
            .addPackage("okhttp", { "delete", "get", "head", "post", "postJson", "put" })
            .addPackage("ext", { "pack", "packsize", "unpack" })
            .addPackage("res", { "bitmap", "color", "dimen", "drawable", "font", "layout", "language", "plurals", "raw", "string", "view" })
            .addPackage("saf", { "delete", "exists", "list", "mkdir", "read", "rename", "save", "type" })
            .addPackage("luajava", { "astable", "bindClass", "constructor", "createProxy", "instanceof", "iterate", "kotlinCompanion", "kotlinObject", "loadLib", "method", "new", "newInstance", "toList", "toMap", "toSet", "toTable" })
            .addPackage("io", { "close", "flush", "input", "lines", "open", "output", "popen", "read", "tmpfile", "type", "write" })
        if dictionary then target.publish() end
    end, editor, bindClass, dictionary == true)
end

return _M
