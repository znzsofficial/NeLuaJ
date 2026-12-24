local Preview = require "activities.layouthelper.LayoutHelperActivity$preview"
local inflate = require "activities.layouthelper.LayoutHelperActivity$loadlayout"
local Position = require "activities.layouthelper.LayoutPreviewPosition"
local Document = require "activities.layouthelper.LayoutDocument"
local RuntimeTree = require "activities.layouthelper.LayoutPreviewTree"
local bind = luajava.bindClass
local LayoutTools = bind "com.nekolaska.layout.LayoutTools"
local FrameLayout = bind "android.widget.FrameLayout"
local ViewGroup = bind "android.view.ViewGroup"
local MarginLayoutParams = bind "android.view.ViewGroup$MarginLayoutParams"
local Rect = bind "android.graphics.Rect"
local Point = bind "android.graphics.Point"
local MotionEvent = bind "android.view.MotionEvent"
local ViewConfiguration = bind "android.view.ViewConfiguration"
local AbsoluteLayout = bind "android.widget.AbsoluteLayout"
local ViewPager = bind "androidx.viewpager.widget.ViewPager"
local LuaPagerAdapter = bind "github.daisukiKaffuChino.LuaPagerAdapter"

local S = res.string -- Capture the app locale before running in the project's resource scope.
local READ_ONLY = S.layout_helper_read_only
local propertyOrder = {
    "text", "hint", "layout_width", "layout_height", "id", "textSize", "textColor", "hintTextColor", "textStyle", "src",
    "lineSpacingExtra", "lineSpacingMultiplier", "contentDescription", "tooltipText",
    "layout_margin", "layout_marginStart", "layout_marginEnd", "layout_marginLeft", "layout_marginTop",
    "layout_marginRight", "layout_marginBottom", "layout_marginHorizontal", "layout_marginVertical",
    "padding", "paddingStart", "paddingEnd", "paddingLeft", "paddingTop", "paddingRight", "paddingBottom",
    "orientation", "layoutDirection", "fillViewport", "gravity", "layout_gravity", "layout_weight", "layout_x", "layout_y",
    "backgroundColor", "cardBackgroundColor", "cardElevation",
    "backgroundTintList", "visibility", "alpha", "elevation", "minWidth", "minHeight", "enabled", "singleLine",
    "ellipsize", "maxLines", "maxLength", "inputType", "imeOptions", "checked", "checkable", "scaleType", "iconTint", "radius", "strokeColor", "strokeWidth",
    "layout_below", "layout_above", "layout_toStartOf", "layout_toEndOf", "layout_alignParentStart", "layout_alignParentEnd",
    "layout_alignParentTop", "layout_alignParentBottom", "layout_centerInParent", "layout_anchor", "layout_anchorGravity",
}
local sizes = { match_parent = true, fill_parent = true, wrap_content = true, match = true, fill = true, wrap = true }
local units = { px = true, dp = true, sp = true, pt = true, ["in"] = true, mm = true,
    ["%"] = true, ["%w"] = true, ["%h"] = true }

local function trim(value)
    return value:match("^%s*(.-)%s*$")
end

local function finite(value)
    return type(value) == "number" and value > -math.huge and value < math.huge
end

local function scalar(value)
    return finite(value) or type(value) == "string" or type(value) == "boolean"
end

local function decimal(value)
    if type(value) ~= "string" then return finite(value) and value or nil end
    local mantissa = value:match("^(.-)[eE][+-]?%d+$") or value
    if mantissa:match("^[+-]?%d+%.?%d*$") or mantissa:match("^[+-]?%.%d+$") then return tonumber(value) end
end

local function dimension(property, value)
    local isSize = property.kind == "size"
    if isSize and sizes[value] then return value end
    local number, unit = value, nil
    if type(value) == "string" then
        number, unit = value:match("^(.-)(%%[wh]?)$")
        if not unit then number, unit = value:match("^(.-)(%a%a)$") end
        number = decimal(number or value)
    end
    if not finite(number) or math.abs(number) > 2147483647 or (unit and not units[unit]) then return nil end
    if number < 0 and not property.negative and not (isSize and not unit and (number == -1 or number == -2)) then
        return nil
    end
    return unit and value or number
end

local function validate(property, value)
    local kind = property.kind
    if property.name == "id" or property.reference then
        if type(value) == "string" and value:match("^[%a_][%w_]*$") then return value end
        return nil, "请输入有效的控件 ID。"
    end
    if kind == "text" then
        if type(value) == "string" or finite(value) then return value end
        return nil, "请输入文本。"
    end
    if type(value) == "string" then value = trim(value) end
    if kind == "size" or kind == "dimension" then
        local result = dimension(property, value)
        if result ~= nil then return result end
        return nil, "请输入有效尺寸，例如 16dp、14sp 或 0。"
    elseif kind == "color" then
        if type(value) == "string" then
            local length = #value - 1
            if value:match("^#%x+$") and (length == 3 or length == 4 or length == 6 or length == 8) then return value end
            if value:match("^%?attr/[%w_]+$") or value:match("^%?android:attr/[%w_]+$") then return value end
        end
        local number = decimal(value)
        if type(value) == "string" and value:match("^0[xX]%x+$") then number = tonumber(value) end
        if finite(number) and number % 1 == 0 and number >= -2147483648 and number <= 4294967295 then return number end
        return nil, "请输入有效颜色，例如 #336699 或 ?attr/colorPrimary。"
    elseif kind == "boolean" then
        if value == true or value == "true" then return true end
        if value == false or value == "false" then return false end
        return nil, "请选择 true 或 false。"
    elseif kind == "enum" then
        if type(value) == "string" then
            for _, choice in ipairs(property.choices or {}) do
                if choice:lower() == value:lower() then return choice end
            end
            if property.flags then
                local flags = {}
                for token in (value .. "|"):gmatch("([^|]*)|") do
                    local flag = trim(token):lower()
                    if not property.enumSet[flag] then return nil, "请选择有效的枚举值。" end
                    flags[#flags + 1] = property.enumSet[flag]
                end
                if #flags > 0 then return table.concat(flags, "|") end
            end
        end
        return nil, "请选择有效的枚举值。"
    end
    local number = decimal(value)
    if not finite(number) or math.abs(number) > 3.4028234e38
        or (kind == "integer" and (number % 1 ~= 0 or number < 0 or number > 2147483647))
        or (property.name == "alpha" and (number < 0 or number > 1))
        or (property.name == "layout_weight" and number < 0)
        or (property.name == "lineSpacingMultiplier" and number <= 0) then
        return nil, "请输入有效范围内的数字。"
    end
    return number
end

local function propertyFor(node, fields, spec)
    local declared, runtime = node.binding.source, node.binding.layout
    local name, key, duplicates = spec.name, nil, false
    local function consider(candidate)
        if fields[candidate] or rawget(declared, candidate) ~= nil or runtime[candidate] ~= nil then
            if key then duplicates = true else key = candidate end
        end
    end
    consider(name)
    for _, alias in ipairs(spec.aliases or {}) do consider(alias) end
    key = key or name
    local raw, field = rawget(declared, key), fields[key]
    local enabled = not duplicates and ((field and field.editable == true and field.value == raw)
        or (not field and raw == nil))
    local shown = runtime[key]
    if not scalar(shown) then shown = nil end
    local kind = spec.type == "visibility" and "enum" or spec.type
    if kind == "reference" or kind == "image" or kind == "string" then kind = "text" end
    local choices = spec.enums
    if kind == "size" then choices = { "match_parent", "wrap_content" } end
    if (spec.flags or kind == "enum") and #(choices or {}) == 0 then enabled = false end
    local enumSet = {}
    for _, choice in ipairs(choices or {}) do enumSet[choice:lower()] = choice end
    return {
        name = name, key = key, kind = kind, enabled = enabled, before = raw, shown = shown,
        readOnly = not enabled and not duplicates and field and field.kind == "expression"
            and S.layout_helper_read_only_expression or nil,
        stringResource = not duplicates and field and type(shown) == "string" and field.stringResource or nil,
        flags = spec.flags, choices = choices, enumSet = enumSet, unit = spec.bareNumberUnit, reference = spec.type == "reference",
        negative = name:match("^layout_margin") or name == "layout_x" or name == "layout_y" or name == "lineSpacingExtra",
    }
end

local function indexTree(root, scene)
    local nodes, byPath, idCounts = {}, {}, {}
    local function walk(view, slot, depth, parent, pager)
        local index = scene.byView.get(view)
        local binding = index and scene.records[index] or {}
        if binding.node then return end
        local path = binding.sourcePath or ("preview:" .. slot)
        local class = view.getClass()
        local fullName, label = class.getName(), class.getSimpleName()
        local id = binding.layout and binding.layout.id
        if type(id) == "string" then id = trim(id) else id = nil end
        if id == "" then id = nil end
        if id then idCounts[id] = (idCounts[id] or 0) + 1 end
        local node = {
            path = path, view = view, binding = binding, class = class, fullName = fullName,
            label = label ~= "" and label or fullName, id = id, depth = depth, parent = parent, pager = pager,
        }
        nodes[#nodes + 1], byPath[path] = node, node
        if not index then
            index = #scene.records + 1
            scene.records[index] = binding
            scene.byView.put(view, index)
        end
        binding.node = node
        local adapter = luajava.instanceof(view, ViewPager) and view.getAdapter()
        if adapter and luajava.instanceof(adapter, LuaPagerAdapter) then
            -- Include declared pages before attachment. Don't enumerate recycled rows.
            for i = 0, adapter.getCount() - 1 do
                local page = adapter.getItem(i)
                if page then walk(page, slot .. "/page/" .. i, depth + 1, node, { view = view, index = i, parent = pager }) end
            end
        elseif luajava.instanceof(view, ViewGroup) then
            for i = 0, view.getChildCount() - 1 do
                walk(view.getChildAt(i), slot .. "/" .. i, depth + 1, node, pager)
            end
        end
    end
    walk(root, "root", 0)
    return { root = root, scene = scene, nodes = nodes, byPath = byPath, idCounts = idCounts }
end

local function bindProperties(generation, staticNodes)
    local plans, described = {}, {}
    for _, node in ipairs(generation.nodes) do
        local binding = node.binding
        local info = binding.sourcePath and staticNodes[binding.sourcePath]
        local expectedParent = binding.sourcePath and (binding.sourcePath:match("^(.*)/pagesWithTitle/1/%d+$")
            or binding.sourcePath:match("^(.*)/pages/%d+$") or binding.sourcePath:match("^(.*)/%d+$"))
        local ancestor = node.parent
        if expectedParent then
            while ancestor and ancestor.path ~= expectedParent do ancestor = ancestor.parent end
        end
        -- A static slot alone is insufficient: require a unique runtime table and
        -- its actual class. Factories, inherited children and imported subtrees stay read-only.
        if info and type(info.fields) == "table" and not binding.ambiguous
            and (not expectedParent or (ancestor and ancestor.addressable))
            and generation.scene.sourceCounts[binding.source] == 1 and getmetatable(binding.source) == nil
            and (info.boundClass == node.fullName or (not info.boundClass and (info.className == node.fullName or info.className == node.label)))
            and rawequal(rawget(binding.source, 1), node.class) then
            node.addressable = true
            local parentName = node.parent and node.parent.fullName or "android.widget.FrameLayout"
            local key = node.fullName .. ":" .. parentName
            local description = described[key]
            if not description then
                description = LayoutTools.describe(node.fullName, parentName)
                described[key] = description
            end
            if not description.knownWidget then
                node.readOnly = S.layout_helper_read_only_custom
            elseif node.id and generation.idCounts[node.id] ~= 1 then
                node.readOnly = S.layout_helper_read_only_duplicate_id
            else
                local byName, properties, hasEditable = {}, {}, false
                for _, spec in ipairs(description.attributes) do byName[spec.name] = spec end
                for _, name in ipairs(propertyOrder) do
                    local spec = byName[name]
                    if spec then
                        local applicable = not (spec.parents and #spec.parents > 0) or description.knownParent
                        if name:match("^layout_margin") then
                            local params = node.view.getLayoutParams()
                            applicable = params ~= nil and luajava.instanceof(params, MarginLayoutParams)
                        end
                        if applicable then
                            local property = propertyFor(node, info.fields, spec)
                            properties[#properties + 1] = property
                            hasEditable = hasEditable or property.enabled
                        end
                    end
                end
                plans[node.path] = { properties = properties, editable = hasEditable, info = info }
            end
        else
            node.readOnly = binding.path and S.layout_helper_read_only_import or S.layout_helper_read_only_node
        end
    end
    return plans
end

local function observe(path)
    local engine = luajava.kotlinObject "com.nekolaska.io.FileMutationEngine"
    local snapshot = engine.observe(path)
    if type(snapshot) ~= "table" then snapshot = require("json").decode(tostring(snapshot)) end
    if not snapshot or snapshot.kind ~= "file" or type(snapshot.text) ~= "string" or type(snapshot.version) ~= "string" then
        error("无法读取布局文件及其版本。", 0)
    end
    return { text = snapshot.text, version = snapshot.version }
end

local function valueText(value)
    if value == nil then return "默认" end
    if value == "" then return '""' end
    return (tostring(value):gsub("\r", "\\r"):gsub("\n", "\\n"):gsub("\t", "\\t"))
end

local function newCanvas(context, dispatch, cancelGesture)
    -- The LuaJava subclass has a static interceptor. Install the session callback
    -- only while attached so the bridge's reflection caches cannot retain a closed session.
    local enhancer = bind "com.androlua.LuaEnhancer"
    local interceptor = bind "com.androlua.LuaMethodInterceptor"
    local hooks = { dispatchTouchEvent = dispatch }
    local class = FrameLayout.override(hooks)
    enhancer.setInterceptor(class, nil)
    local view = class(context)
    -- Calling the class with a non-empty table creates an override class in LuaJava.
    local callback = interceptor.new(hooks)
    view.addOnAttachStateChangeListener(luajava.createProxy("android.view.View$OnAttachStateChangeListener", {
        onViewAttachedToWindow = function() enhancer.setInterceptor(class, callback) end,
        onViewDetachedFromWindow = function()
            enhancer.setInterceptor(class, nil)
            cancelGesture()
        end,
    }))
    return view
end

local function prepare(path)
    local snapshot = observe(path)
    local chunk, loadError = load(snapshot.text, "@" .. path, "t", _G)
    if not chunk then error(loadError, 0) end
    local ok, editor, inspected = pcall(function()
        local sourceEditor = luajava.kotlinObject "com.nekolaska.layout.LayoutEditorSource"
        return sourceEditor, sourceEditor.inspect(snapshot.text)
    end)
    snapshot.nodes = ok and inspected and inspected.ok and inspected.nodes or nil
    snapshot.notice = not (snapshot.nodes and snapshot.nodes.root) and S.layout_helper_read_only_node or nil
    snapshot.editor, snapshot.chunk, snapshot.path = ok and editor or nil, chunk, path
    snapshot.wrapped = snapshot.nodes ~= nil and inspected.wrapped == true
    return snapshot
end

local function open(snapshot, projectScope)
    local editor = snapshot.editor
    local source, wrapped = projectScope(RuntimeTree.runChunk, snapshot)
    local document = Document.new(snapshot)
    local staticNodes = (not snapshot.wrapped or wrapped) and snapshot.nodes or nil
    local context = activity or service
    local session = {}
    local editing, selected, outline, canvas, generation, notify, gesture, transform = false
    local selectFromCanvas, canTransformFromCanvas, canvasError
    local drag, change
    local plans = {}
    local slopSquared = ViewConfiguration.get(context).getScaledTouchSlop() ^ 2
    local density = context.getResources().getDisplayMetrics().density
    local rect, origin = Rect(), Point()

    local function hit(x, y)
        if not canvas.getGlobalVisibleRect(rect, origin) then return nil end
        x, y = math.floor(x + origin.x), math.floor(y + origin.y)
        local function find(view, closest)
            if view.getVisibility() ~= 0 or view.getAlpha() <= 0 or not view.getGlobalVisibleRect(rect)
                or not rect.contains(x, y) then return nil end
            local index = generation.scene.byView.get(view)
            local node = index and generation.scene.records[index].node or closest
            if luajava.instanceof(view, ViewGroup) then
                local best, z
                for i = view.getChildCount() - 1, 0, -1 do
                    local child = view.getChildAt(i)
                    local childZ = child.getZ()
                    if z == nil or childZ > z then
                        local picked = find(child, node)
                        if picked then best, z = picked, childZ end
                    end
                end
                if best then return best end
            end
            return node
        end
        local node = find(generation.root)
        return node and node.path
    end

    local function cancelDrag()
        local moving = drag
        drag = nil
        if not moving or moving.blocked then return end
        local lp = moving.params
        lp.x, lp.y, lp.width, lp.height = moving.left, moving.top, moving.width, moving.height
        moving.view.setLayoutParams(lp)
    end

    local function transformTouch(action, x, y)
        if action == MotionEvent.ACTION_DOWN then
            cancelDrag()
            local node = generation.byPath[selected]
            local picked = hit(x, y)
            while picked and generation.byPath[picked] do
                if picked == selected then break end
                local parent = generation.byPath[picked].parent
                picked = parent and parent.path
            end
            if not transform or not node or picked ~= selected or not node.parent
                or not luajava.instanceof(node.parent.view, AbsoluteLayout) then return false end
            if canTransformFromCanvas and not canTransformFromCanvas() then
                drag = { blocked = true }
                return true
            end
            local view, params = node.view, node.view.getLayoutParams()
            local axis
            if transform == "resize" and view.getGlobalVisibleRect(rect) then
                local right = rect.right - (origin.x + x) < 20 * density
                local bottom = rect.bottom - (origin.y + y) < 20 * density
                if right ~= bottom then axis = right and "x" or "y" end
            end
            drag = { view = view, params = params, x = x, y = y, left = params.x, top = params.y,
                width = params.width, height = params.height, sizeX = view.getWidth(), sizeY = view.getHeight(), axis = axis }
            return true
        end
        if not drag then return false end
        if drag.blocked then
            if action == MotionEvent.ACTION_UP or action == MotionEvent.ACTION_CANCEL then drag = nil end
            return true
        end
        if action == MotionEvent.ACTION_CANCEL or action == MotionEvent.ACTION_POINTER_DOWN or action == MotionEvent.ACTION_POINTER_UP then
            cancelDrag()
            return true
        end
        local moving = drag
        local dx, dy = math.floor(x - moving.x + 0.5), math.floor(y - moving.y + 0.5)
        local active = moving.active or dx * dx + dy * dy > slopSquared
        moving.active = active
        if not active then
            if action == MotionEvent.ACTION_UP then cancelDrag() end
            return true
        end
        local width, height = math.max(1, moving.sizeX + dx), math.max(1, moving.sizeY + dy)
        if action == MotionEvent.ACTION_UP then
            cancelDrag()
            local values = {}
            if transform == "move" then
                values = { { name = "layout_x", value = moving.left + dx }, { name = "layout_y", value = moving.top + dy } }
            else
                if moving.axis ~= "y" then values[#values + 1] = { name = "layout_width", value = width } end
                if moving.axis ~= "x" then values[#values + 1] = { name = "layout_height", value = height } end
            end
            local ok, reason = change(values)
            if ok and notify then notify(selected)
            elseif reason and canvasError then canvasError(reason)
            elseif reason then context.sendMsg(reason) end
        elseif action == MotionEvent.ACTION_MOVE then
            local lp = moving.params
            if transform == "move" then lp.x, lp.y = moving.left + dx, moving.top + dy
            else
                if moving.axis ~= "y" then lp.width = width end
                if moving.axis ~= "x" then lp.height = height end
            end
            moving.view.setLayoutParams(lp)
        end
        return true
    end

    local function dispatch(superCall, event)
        if not editing or not generation then return superCall(event) end
        local action, tap = event.getActionMasked(), nil
        local x, y = event.getX(), event.getY()
        if (transform or drag) and transformTouch(action, x, y) then return true end
        local tracking = gesture ~= nil or action == MotionEvent.ACTION_DOWN
        if action == MotionEvent.ACTION_DOWN then
            gesture = { x = x, y = y, path = hit(x, y), time = event.getEventTime() }
        elseif gesture then
            if action == MotionEvent.ACTION_CANCEL then gesture = nil
            elseif action == MotionEvent.ACTION_POINTER_DOWN or action == MotionEvent.ACTION_POINTER_UP then
                gesture.path = nil
            else
                if (x - gesture.x) ^ 2 + (y - gesture.y) ^ 2 > slopSquared then gesture.path = nil end
                if action == MotionEvent.ACTION_UP then
                    if gesture.path and event.getEventTime() - gesture.time <= 250 and hit(x, y) == gesture.path then
                        tap = gesture.path
                    end
                    gesture = nil
                end
            end
        end
        if tap then
            -- Scroll gestures reach the project tree. A selection tap cancels
            -- the child's click even if the editor keeps the current selection.
            local canceled = MotionEvent.obtain(event)
            canceled.setAction(MotionEvent.ACTION_CANCEL)
            local delivered, err = pcall(superCall, canceled)
            canceled.recycle()
            if not delivered then error(err, 0) end
            if selectFromCanvas then
                selectFromCanvas(tap)
            elseif tap ~= selected then
                local changed, reason = session.select(tap)
                if changed and notify then notify(tap) end
                if reason then context.sendMsg(reason) end
            end
            return true
        end
        return superCall(event) or tracking
    end
    canvas = newCanvas(context, dispatch, function() gesture = nil; cancelDrag() end)

    local function setOutline(nextEditing, node)
        local nextOutline = nextEditing and node and Preview.outline(node.view, density) or nil
        if outline then
            local removed, err = pcall(outline)
            if not removed then
                if nextOutline then pcall(nextOutline) end
                error(err, 0)
            end
        end
        outline = nextOutline
    end

    local function classFor(name)
        assert(Document.widgets[name], "Unknown layout widget")
        return bind(name)
    end

    local function diagnosticsKey(item)
        return table.concat({ item.path or "", item.key or "", item.severity or "error", item.message or "" }, "\0")
    end

    local function affectsDiagnostic(keys, diagnostic)
        if not keys then return false end
        if keys[diagnostic.key] then return true end
        if diagnostic.severity == "warning" then return false end
        -- A failed dimension prevents the loader from applying its whole spacing group.
        local group = diagnostic.key:match("^padding") or diagnostic.key:match("^layout_margin")
        if not group then return false end
        for key in pairs(keys) do
            if key:sub(1, #group) == group then return true end
        end
        return false
    end

    local function adjustedPath(path, step)
        if not step or step.kind == "add" then return path end
        local parent, index = step.path:match("^(.*)/(%d+)$")
        if not parent or path:sub(1, #parent + 1) ~= parent .. "/" then return path end
        local slot, tail = path:sub(#parent + 2):match("^(%d+)(.*)$")
        slot, index = tonumber(slot), tonumber(index)
        if not slot or tail ~= "" and tail:sub(1, 1) ~= "/" then return path end
        if step.kind == "remove" then
            if slot == index then return nil end
            if slot > index then slot = slot - 1 end
        elseif step.kind == "move" then
            local other = index + step.direction
            if slot == index then slot = other elseif slot == other then slot = index end
        end
        return parent .. "/" .. slot .. tail
    end

    local function diagnosticBaseline(previous, step)
        if not step then return previous.diagnostics end
        local counts = {}
        for _, item in ipairs(previous.scene.diagnostics or {}) do
            local path = adjustedPath(item.path, step)
            if path then
                local key = diagnosticsKey({ path = path, key = item.key, severity = item.severity, message = item.message })
                counts[key] = (counts[key] or 0) + 1
            end
        end
        return counts
    end

    local function activatePager(page)
        if not page then return end
        activatePager(page.parent)
        page.view.setCurrentItem(page.index, false)
    end

    local function mountRoot(root, outlinedNode)
        if root.getParent() then error("预览根节点已附加到其他容器。", 0) end
        local oldRoot = generation and generation.root
        local nextOutline = outlinedNode and Preview.outline(outlinedNode.view, density) or nil
        local installed, reason = pcall(function()
            canvas.addView(root)
            if oldRoot then canvas.removeView(oldRoot) end
        end)
        if not installed then
            if nextOutline then pcall(nextOutline) end
            if root.getParent() == canvas then canvas.removeView(root) end
            if oldRoot and not oldRoot.getParent() then canvas.addView(oldRoot) end
            error(reason, 0)
        end
        if outline then pcall(outline) end
        outline = nextOutline
    end

    local function show(candidate, preferred, changed, structureStep, expectedClass)
        local captured, positions = pcall(Position.capture, generation)
        local nodes = staticNodes
        if #candidate.steps > 0 and staticNodes then
            local inspected = editor.inspect(candidate.text)
            if not inspected or not inspected.ok then error(inspected and inspected.error or READ_ONLY, 0) end
            nodes = inspected.nodes
        end
        local runtime, content = RuntimeTree.materialize(source, wrapped, candidate.steps, classFor)
        local root, scene = projectScope(inflate, runtime, {}, FrameLayout, nil, {
            content = content, wrappedContent = wrapped ~= nil, sourcePaths = nodes or {},
            previous = generation and generation.scene,
            projectRoot = snapshot.projectRoot,
        })
        local nextGeneration = indexTree(root, scene)

        local nextDiagnostics = {}
        local previousDiagnostics = candidate.diagnostics or (generation and diagnosticBaseline(generation, structureStep)) or {}
        for _, diagnostic in ipairs(scene.diagnostics or {}) do
            local key = diagnosticsKey(diagnostic)
            local count = (nextDiagnostics[key] or 0) + 1
            nextDiagnostics[key] = count
            if generation then
                local target = changed and changed[diagnostic.path]
                if count > (previousDiagnostics[key] or 0)
                    or affectsDiagnostic(target, diagnostic) then
                    error(tostring(diagnostic.message), 0)
                end
            end
        end
        local nextPlans = bindProperties(nextGeneration, nodes or {})
        for path in pairs(changed or {}) do
            if not nextPlans[path] then error("预览重建后无法确认源码节点：" .. path, 0) end
        end
        local nextSelected = preferred or selected
        local picked = nextGeneration.byPath[nextSelected]
        if not picked or (expectedClass and (not picked.addressable or picked.fullName ~= expectedClass)) then
            nextSelected = nextGeneration.byPath.root and "root" or nextGeneration.nodes[1].path
            picked = nextGeneration.byPath[nextSelected]
        end
        mountRoot(root, editing and picked)
        nextGeneration.diagnostics, nextGeneration.staticNodes = nextDiagnostics, nodes or {}
        candidate.diagnostics = nextDiagnostics
        generation, selected, plans, gesture = nextGeneration, nextSelected, nextPlans, nil
        if captured then
            pcall(Position.restore, nextGeneration, positions, function() return generation == nextGeneration end)
        end
        if picked.pager then pcall(activatePager, picked.pager) end
    end

    local function attempt(fn, ...)
        local success, err = pcall(fn, ...)
        if not success then return false, tostring(err) end
        return true
    end

    local function findProperty(path, key)
        local plan = plans[path]
        for _, property in ipairs(plan and plan.properties or {}) do
            if property.name == key then
                if property.enabled then return property end
                return nil, property.readOnly
            end
        end
    end

    local function nodeLabel(node)
        return node.id and (node.label .. " · " .. node.id) or (node.label .. " · " .. node.path)
    end

    local function commit(steps, preferred, changed)
        return attempt(function()
            local candidate, focus = document.candidate(steps)
            if candidate.text == document.current().text then return end
            if focus then changed = { [focus] = {} } end
            show(candidate, focus or preferred, changed, focus and steps[1] or nil)
            document.push(candidate)
        end)
    end

    change = function(values)
        if not editing then return false, "请先进入编辑模式。" end
        local operations, keys = {}, {}
        local node = generation.byPath[selected]
        local label = nodeLabel(node)
        for _, entry in ipairs(values) do
            local property, reason = findProperty(selected, entry.name)
            if not property then return false, reason or node.readOnly or S.layout_helper_read_only_value end
            local value
            if not entry.reset then
                local normalized, err = validate(property, entry.value)
                if err then return false, err end
                value = normalized
            end
            if property.name == "id" and value ~= property.before and value and generation.idCounts[value] then
                return false, "布局中已存在此 ID。"
            end
            operations[#operations + 1] = {
                kind = "property", path = selected, key = property.key, before = property.before, after = value, label = label,
            }
            keys[property.key] = true
        end
        return commit(operations, selected, { [selected] = keys })
    end

    local function structuralSteps(candidate)
        local steps = {}
        for _, step in ipairs(candidate.steps) do
            if step.kind ~= "property" then steps[#steps + 1] = step end
        end
        return steps
    end

    local function historySelection(target, offset)
        local before, after = structuralSteps(document.current()), structuralSteps(target)
        if offset < 0 then before, after = after, before end
        for i, step in ipairs(before) do
            local other = after[i]
            if not other or step.kind ~= other.kind or step.path ~= other.path
                or step.className ~= other.className or step.direction ~= other.direction then return "root" end
        end
        if #before == #after or (#after == #before + 1 and after[#after].kind ~= "move") then return selected end
        local node = generation.byPath[selected]
        if not node.addressable then return "root" end
        -- Each move swaps two slots. For Undo, apply those same swaps in reverse order.
        local first, last, stepSize = #before + 1, #after, 1
        if offset < 0 then first, last, stepSize = last, first, -1 end
        local path = selected
        for i = first, last, stepSize do
            if after[i].kind ~= "move" then return "root" end
            path = adjustedPath(path, after[i])
        end
        return path, node.fullName
    end

    local function goTo(offset, boundary)
        local target = document.target(offset)
        if not target then return false, boundary end
        local updated, err = attempt(function()
            local path, className = historySelection(target, offset)
            show(document.resolve(target), path, nil, nil, className)
        end)
        if updated then document.travel(offset) end
        return updated, err
    end

    local function structural(node)
        local path = node.binding.sourcePath
        local info = path and generation.staticNodes[path]
        local parentPath, index
        if path then parentPath, index = path:match("^(.*)/(%d+)$") end
        index = tonumber(index)
        local parent = parentPath and generation.byPath[parentPath]
        local parentInfo = parentPath and generation.staticNodes[parentPath]
        local ordinaryChild = node.addressable and index and parent and parent.addressable and parentInfo
            and parentInfo.canEditChildren ~= false and node.parent == parent
        local canAdd = node.addressable and luajava.instanceof(node.view, ViewGroup)
            and (node.label == "LinearLayout" or node.label == "LinearLayoutCompat" or node.label == "FrameLayout"
                or node.label == "RelativeLayout" or node.label == "AbsoluteLayout" or node.label == "ScrollView"
                or node.label == "HorizontalScrollView" or node.label == "NestedScrollView")
            and info and info.canEditChildren ~= false and info.canInsert ~= false
        if canAdd and node.label:match("ScrollView$") and node.view.getChildCount() > 0 then canAdd = false end
        return info, canAdd, ordinaryChild, parentPath, index
    end

    local function lineFor(node)
        local initial = node.addressable and staticNodes and staticNodes[node.binding.sourcePath]
        if not initial then return nil end
        for _, step in ipairs(document.current().steps) do
            if step.kind ~= "property" then return nil end
        end
        return initial.line
    end

    local function summary(node)
        local info, canAdd, ordinaryChild, parent, index = structural(node)
        local plan = plans[node.path]
        local editable = plan ~= nil and plan.editable
        local canMoveUp = ordinaryChild and generation.staticNodes[parent .. "/" .. (index - 1)] ~= nil or false
        local canMoveDown = ordinaryChild and generation.staticNodes[parent .. "/" .. (index + 1)] ~= nil or false
        -- The rebuilt focus must have a plan: insertion creates a known child, removal focuses the
        -- parent, and a move focuses the same node at its new path. Keep the manual trial actions.
        local structuralEdit = canAdd or (ordinaryChild and plans[parent] ~= nil)
            or (plan ~= nil and (canMoveUp or canMoveDown))
        return {
            path = node.path, label = node.label, id = node.id, depth = node.depth,
            editable = editable, canEdit = not generation.scene.reusesView and (editable or not not structuralEdit),
            canAdd = not not canAdd, canRemove = not not ordinaryChild,
            canMoveUp = canMoveUp, canMoveDown = canMoveDown,
            canCopy = info ~= nil and node.addressable == true, line = lineFor(node),
            absolute = findProperty(node.path, "layout_x") ~= nil and findProperty(node.path, "layout_y") ~= nil,
        }
    end

    local function editTarget()
        local current = generation.byPath[selected]
        if summary(current).canEdit then return current end
        local firstStructural
        for _, node in ipairs(generation.nodes) do
            local info = summary(node)
            if info.canEdit then
                if info.editable then return node end
                firstStructural = firstStructural or node
            end
        end
        return firstStructural
    end

    local function setModeAndSelection(value, node)
        if editing == value and node.path == selected then return true end
        local changed, err = attempt(function()
            if node.path ~= selected then activatePager(node.pager) end
            setOutline(value, node)
        end)
        if changed then
            cancelDrag()
            editing, selected, gesture, transform = value, node.path, nil, nil
        end
        return changed, err
    end

    -- The host mounts this transparent canvas once; each accepted generation replaces its project root.
    function session.getView() return canvas end
    -- Only automatic entry needs a writable target. The manual mode also inspects read-only layouts.
    function session.startEditing()
        local target = editTarget()
        if not target then return false end
        return setModeAndSelection(true, target)
    end
    function session.setEditing(value)
        if type(value) ~= "boolean" then return false, "无效的编辑模式。" end
        return setModeAndSelection(value, generation.byPath[selected])
    end
    function session.select(path)
        local node = generation.byPath[path]
        if not node then return false, "找不到布局节点。" end
        return setModeAndSelection(editing, node)
    end

    function session.stringResource(name)
        local plan = plans[selected]
        for _, property in ipairs(plan and plan.properties or {}) do
            if property.name == name and property.stringResource then
                return property.stringResource, property.shown, snapshot.version
            end
        end
    end
    function session.setOnSelectionChanged(fn) notify = fn end
    function session.setCanvasActions(selectAction, transformGuard, onError)
        selectFromCanvas, canTransformFromCanvas, canvasError = selectAction, transformGuard, onError
    end
    function session.change(name, value) return change({ { name = name, value = value } }) end
    function session.reset(name) return change({ { name = name, reset = true } }) end
    function session.undo() return goTo(-1, "没有可撤销的编辑。") end
    function session.redo() return goTo(1, "没有可重做的编辑。") end

    function session.structure(action, value)
        local node = generation.byPath[selected]
        local info = summary(node)
        if action == "copy" and info.canCopy then
            local copied = editor.copyNode(document.current().text, node.binding.sourcePath)
            if copied and copied.ok then return true, copied.text end
            return false, copied and copied.error or READ_ONLY
        elseif action == "source" and info.line then
            return true, info.line, snapshot.version
        end
        if not editing then return false, READ_ONLY end
        local step = { path = node.binding.sourcePath, label = nodeLabel(node) }
        if action == "add" and info.canAdd and Document.widgets[value] then
            step.kind, step.className = "add", value
        elseif action == "remove" and info.canRemove then
            step.kind = "remove"
        elseif action == "up" and info.canMoveUp or action == "down" and info.canMoveDown then
            step.kind, step.direction = "move", action == "up" and -1 or 1
        else
            return false, READ_ONLY
        end
        local parent = node.parent and node.parent.path
        return commit({ step }, step.kind == "remove" and parent or selected)
    end

    function session.setTransform(mode)
        if mode ~= nil and (mode ~= "move" and mode ~= "resize" or not editing
            or not summary(generation.byPath[selected]).absolute) then return false, READ_ONLY end
        if mode == "resize" and (not findProperty(selected, "layout_width") or not findProperty(selected, "layout_height")) then
            return false, READ_ONLY
        end
        cancelDrag()
        transform = transform ~= mode and mode or nil
        return true
    end

    function session.getDraft()
        local draft = document.getDraft()
        local captured, positions = pcall(Position.capture, generation)
        draft.editing, draft.selected, draft.positions = editing, selected, captured and positions or nil
        return draft
    end

    function session.restoreDraft(draft, restoreUi)
        if type(draft) ~= "table" or draft.version ~= snapshot.version then return false, "source_changed" end
        local previous, previousPlans, previousPath, previousMode = generation, plans, selected, editing
        local updated, reason = attempt(function()
            local restored, at = document.prepareDraft(draft)
            local target = document.resolve(restored[at])
            if target.text ~= document.current().text then show(target, draft.selected) end
            local node = generation.byPath[draft.selected] or generation.byPath[selected]
            assert(setModeAndSelection(draft.editing == true, node))
            if restoreUi and not restoreUi() then error("draft_ui_unavailable", 0) end
            document.restore(restored, at)
        end)
        if not updated then
            local rolledBack = attempt(function()
                local node = previous.byPath[previousPath]
                if generation ~= previous then
                    -- The original root still owns its runtime state. Reattach it without inflating again.
                    mountRoot(previous.root, previousMode and node)
                    generation, plans, selected, editing = previous, previousPlans, previousPath, previousMode
                    gesture, transform = nil, nil
                else
                    assert(setModeAndSelection(previousMode, node))
                end
                assert(previous.root.getParent() == canvas and canvas.getChildCount() == 1)
            end)
            return false, reason, not rolledBack
        end
        local restoredGeneration = generation
        if type(draft.positions) == "table" then
            pcall(Position.restore, restoredGeneration, draft.positions, function() return generation == restoredGeneration end)
        end
        return true
    end

    function session.state()
        local nodes, properties, canEdit = {}, {}, false
        for i, node in ipairs(generation.nodes) do
            local info = summary(node)
            nodes[i], canEdit = info, canEdit or info.canEdit
        end
        local node = generation.byPath[selected]
        local plan = plans[selected]
        for _, property in ipairs(plan and plan.properties or {}) do
            local choices
            if property.choices and #property.choices > 0 then
                choices = {}
                for i, choice in ipairs(property.choices) do choices[i] = choice end
            end
            properties[#properties + 1] = {
                name = property.name, kind = property.kind, value = property.shown,
                enabled = editing and property.enabled, choices = choices, unit = property.unit, flags = property.flags,
                readOnly = property.readOnly, stringResource = property.stringResource,
            }
        end
        local note = node and node.readOnly
        if not note then
            for _, diagnostic in ipairs(generation.scene.diagnostics or {}) do
                if diagnostic.path == selected then
                    note = diagnostic.key .. ": " .. diagnostic.message
                    break
                end
            end
            if not note and generation.scene.reusesView then note = S.layout_helper_read_only_reused_view end
        end
        if not note and not canEdit then
            note = S.layout_helper_no_properties
            for _, property in ipairs(properties) do
                if property.readOnly then
                    note = property.name .. ": " .. property.readOnly
                    break
                end
            end
        end
        return {
            editing = editing, canEdit = canEdit, canRebuild = not generation.scene.reusesView,
            dirty = document.current().text ~= snapshot.text,
            canUndo = document.target(-1) ~= nil, canRedo = document.target(1) ~= nil, transform = transform,
            nodes = nodes, selected = node and summary(node), properties = properties,
            note = note,
        }
    end
    function session.getReview()
        local changes = {}
        local current = document.current()
        for i, edit in ipairs(current.steps) do
            local name, before, after = edit.key, valueText(edit.before), valueText(edit.after)
            if edit.kind == "add" then name, before, after = "+", "—", edit.className
            elseif edit.kind == "remove" then name, before, after = "−", edit.label or edit.path, "—"
            elseif edit.kind == "move" then name, before, after = "↕", edit.path, edit.direction < 0 and "↑" or "↓" end
            changes[i] = { label = edit.label or edit.path, name = name, before = before, after = after }
        end
        if current.text == snapshot.text then changes = {} end
        return { text = current.text, version = snapshot.version, changes = changes }
    end

    show(document.current())
    return session
end

return {
    prepare = function(path)
        local ok, result = pcall(prepare, path)
        if ok then return result end
        return nil, tostring(result)
    end,
    open = function(snapshot, confirmed, projectScope)
        if confirmed ~= true then return nil, "confirm_preview" end
        if type(snapshot) == "string" then
            local read, prepared = pcall(prepare, snapshot)
            if not read then return nil, tostring(prepared) end
            snapshot = prepared
        end
        local ok, result = pcall(open, snapshot, projectScope or function(fn, ...) return fn(...) end)
        if ok then return result end
        return nil, tostring(result)
    end,
}
