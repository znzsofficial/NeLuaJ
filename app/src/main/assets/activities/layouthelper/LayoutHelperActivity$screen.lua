local bind = luajava.bindClass
local Linear = bind "android.widget.LinearLayout"
local Scroll = bind "android.widget.ScrollView"
local Text = bind "com.google.android.material.textview.MaterialTextView"
local Card = bind "com.google.android.material.card.MaterialCardView"
local Switch = bind "com.google.android.material.materialswitch.MaterialSwitch"
local InputLayout = bind "com.google.android.material.textfield.TextInputLayout"
local Input = bind "com.google.android.material.textfield.TextInputEditText"
local Dialog = bind "com.google.android.material.dialog.MaterialAlertDialogBuilder"
local ColorStateList = bind "android.content.res.ColorStateList"
local PopupMenu = bind "androidx.appcompat.widget.PopupMenu"
local Image = bind "androidx.appcompat.widget.AppCompatImageView"
local TextWatcher = bind "android.text.TextWatcher"
local View = bind "android.view.View"
local MotionEvent = bind "android.view.MotionEvent"
local ViewConfiguration = bind "android.view.ViewConfiguration"
local ViewCompat = bind "androidx.core.view.ViewCompat"
local InsetType = bind "androidx.core.view.WindowInsetsCompat$Type"
local LayoutManager = bind "androidx.recyclerview.widget.LinearLayoutManager"
local Adapter = bind "com.androlua.adapter.LuaRecyclerAdapter"
local WindowParams = bind "android.view.WindowManager$LayoutParams"
local UI = require "mods.ui.Components"
local Rows = require "activities.home.HomeRows"
local appRes = res -- the preview may replace the global res with the project's resources
local S = appRes.string
local VISIBLE, INVISIBLE, GONE = 0, 4, 8
local MATCH, WRAP = -1, -2

local Screen = {}

local function show(view, visible)
  view.setVisibility(visible and VISIBLE or GONE)
end

local function column(...)
  return { Linear, orientation = "vertical", layout_width = "match", layout_height = "wrap", ... }
end

local function text(value, color, title)
  return { Text, text = value, textColor = color, textSize = title and "16sp" or "14sp",
    textStyle = title and "bold" or "normal", layout_width = "match", layout_height = "wrap" }
end

local function notice(value, color)
  local label = text(value, color)
  label.paddingBottom = "12dp"
  return label
end

local propertyLabels = {
  text = S.layout_helper_prop_text,
  hint = S.layout_helper_prop_hint,
  layout_width = S.layout_helper_prop_width,
  layout_height = S.layout_helper_prop_height,
  textSize = S.layout_helper_prop_text_size,
  textColor = S.layout_helper_prop_text_color,
  src = S.layout_helper_prop_image,
  padding = S.layout_helper_prop_padding,
  layout_margin = S.layout_helper_prop_margin,
  orientation = S.layout_helper_prop_direction,
  visibility = S.layout_helper_prop_visibility,
  id = "ID",
}

local advancedLabels = {
  lineSpacingExtra = S.layout_helper_prop_line_spacing,
  lineSpacingMultiplier = S.layout_helper_prop_line_spacing_multiplier,
  contentDescription = S.layout_helper_prop_content_description,
  tooltipText = S.layout_helper_prop_tooltip,
  layoutDirection = S.layout_helper_prop_layout_direction,
  fillViewport = S.layout_helper_prop_fill_viewport,
  cardElevation = S.layout_helper_prop_card_elevation,
  checkable = S.layout_helper_prop_checkable,
}

local function propertyLabel(property)
  return propertyLabels[property.name] or advancedLabels[property.name] or property.name
end

local function valueText(property)
  local value = property.value
  if value == nil then return S.layout_helper_unset end
  if value == "" then return S.layout_helper_empty_text end
  if type(value) == "boolean" then return value and S.layout_helper_on or S.layout_helper_off end
  if property.kind == "size" then
    if value == "match" or value == "match_parent" or value == "fill" or value == "fill_parent" or value == -1 then
      return S.layout_helper_size_fill
    end
    if value == "wrap" or value == "wrap_content" or value == -2 then return S.layout_helper_size_wrap end
  end
  return tostring(value)
end

local function nodeId(node)
  if node.id and node.id ~= "" then return S.layout_helper_node_id:format(node.id) end
end

local propertyFields = { "name", "kind", "value", "enabled", "unit", "flags", "readOnly", "stringResource" }
local nodeFields = {
  "path", "label", "id", "depth", "editable", "canAdd", "canRemove", "canMoveUp", "canMoveDown", "canCopy", "line", "absolute",
}
local treeFields = { "label", "id", "depth", "editable", "picked", "branch", "collapsed" }
local inputTypes = { integer = 0x1002, number = 0x3002, text = 0x20001 }
local childClasses = require("activities.layouthelper.LayoutDocument").widgetClasses
local capabilities = { add = "canAdd", remove = "canRemove", up = "canMoveUp", down = "canMoveDown", copy = "canCopy" }
local nodeActions = {
  { "source", "layout_helper_go_to_source" },
  { "copy", "layout_helper_copy_node" },
  { "up", "layout_helper_move_up" },
  { "down", "layout_helper_move_down" },
  { "remove", "layout_helper_remove_node" },
}

local horizontalGravity = { left = true, right = true, start = true, ["end"] = true,
  center_horizontal = true, fill_horizontal = true, center = true, fill = true }
local verticalGravity = { top = true, bottom = true, center_vertical = true, fill_vertical = true, center = true, fill = true }

local function gravityConflicts(left, right)
  return left == "no_gravity" or right == "no_gravity"
    or (horizontalGravity[left] and horizontalGravity[right]) or (verticalGravity[left] and verticalGravity[right])
end

local function allowed(node, action)
  if action == "source" then
    return type(node.line) == "number" and node.line >= 1 and node.line % 1 == 0
  end
  return node[capabilities[action]] == true
end

local function watchSearch(input, changed)
  input.addTextChangedListener(TextWatcher {
    beforeTextChanged = function() end,
    onTextChanged = function() end,
    afterTextChanged = function(value)
      changed(tostring(value):match("^%s*(.-)%s*$"):lower())
    end,
  })
end

local function matches(value, query)
  return value ~= nil and tostring(value):lower():find(query, 1, true) ~= nil
end

local function fieldOriginal(property)
  return property.value == nil and "" or tostring(property.value)
end

local function isOffset(value)
  return type(value) == "number" and value >= 0 and value <= 2147483647 and value % 1 == 0
end

local function sameProperties(left, right)
  if #left ~= #right then return false end
  for index, property in ipairs(left) do
    local other = right[index]
    if not Rows.same(property, other, propertyFields) then return false end
    local choices, otherChoices = property.choices or {}, other.choices or {}
    if #choices ~= #otherChoices then return false end
    for choice, value in ipairs(choices) do
      if value ~= otherChoices[choice] then return false end
    end
  end
  return true
end

function Screen.new(handlers)
  local ui, screen = {}, {}
  local root = loadlayout(appRes.layout.layouthelper_layout, ui)
  local colors = this.themeUtil
  local ink, muted = colors.getColorOnSurface(), colors.getColorOnSurfaceVariant()
  local accent = colors.getColorPrimary()
  local secondaryTone, onSecondaryTone = colors.getColorSecondaryContainer(), colors.getColorOnSecondaryContainer()
  local errorColor = colors.getColorError()
  local idleTone = ColorStateList.valueOf(colors.getColorSurfaceContainer())
  local activeTone = ColorStateList.valueOf(secondaryTone)
  local density = activity.getResources().getDisplayMetrics().density
  local dp = function(value) return math.floor(value * density + 0.5) end
  local state = { nodes = {}, properties = {} }
  local canvas, dynamicConfirm, modal, field, submitting, reviewAction
  local treeOpen, extraProperties, geometry = false, false, nil
  local treeSearch = ui.treeSearch.getEditText()
  local keyboard = activity.getSystemService(activity.INPUT_METHOD_SERVICE)
  local pendingPropertyScroll, transformControls
  local propertyAnchors = {}
  local renderProperties, finishValue
  local splitKey = "layout_helper_canvas_ratio"
  local savedRatio = tonumber(tostring(this.getSharedData(splitKey, "0.55")))
  local ratio = savedRatio and savedRatio >= 0 and savedRatio <= 1 and savedRatio or 0.55
  local splitterHeight, minCanvas, minInspector = dp(48), dp(112), dp(148)
  local splitSpace, canvasHeight, splitterDrag = nil, nil, nil
  local touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop()
  local ime = InsetType.ime()

  local function selectedPath()
    return state.selected and state.selected.path
  end

  local function selectNode(path)
    if selectedPath() ~= path then handlers.select(path) end
    return selectedPath() == path
  end

  local function clampSplit(pixels, space)
    return math.min(space - minInspector, math.max(minCanvas, pixels))
  end

  local function syncGeometry()
    local width, height = root.getWidth(), root.getHeight()
    local insets = ViewCompat.getRootWindowInsets(root)
    local keyboardVisible = insets and insets.isVisible(ime)
    local hideBars = state.editing and keyboardVisible and height > 0 and height < dp(250)
    local wide = state.editing and not hideBars and width >= dp(640)
    local splitSize = ui.workspace.getHeight() - (keyboardVisible and 0 or splitterHeight)
    local stacked = state.editing and not wide and splitSize >= minCanvas + minInspector
    splitSpace = stacked and not keyboardVisible and splitSize or nil
    if splitterDrag and splitSpace ~= splitterDrag.space then
      ratio, splitterDrag = splitterDrag.original, nil
    end

    local showCanvas = not state.editing or wide or stacked
    show(ui.modeBar, canvas ~= nil and not hideBars)
    show(ui.paneBar, not hideBars)
    show(ui.actions, not hideBars and (state.editing or state.dirty))
    show(ui.canvas, showCanvas)
    show(ui.splitter, splitSpace ~= nil and canvas ~= nil)
    show(ui.inspector, state.editing)

    local mode, size = "single", 0
    if wide then
      mode, size = "wide", math.min(dp(384), math.floor(width * 0.45))
    elseif stacked then
      local preferred = keyboardVisible and math.min(ratio, 0.35) or ratio
      mode, size = "stacked", clampSplit(math.floor(splitSize * preferred + 0.5), splitSize)
    end
    canvasHeight = mode == "stacked" and size or nil
    if geometry and geometry.mode == mode and geometry.size == size then return end
    if not geometry or geometry.mode ~= mode then
      ui.workspace.setOrientation(wide and Linear.HORIZONTAL or Linear.VERTICAL)
    end
    geometry = { mode = mode, size = size }
    if wide then
      ui.canvas.setLayoutParams(Linear.LayoutParams(0, MATCH, 1))
      ui.inspector.setLayoutParams(Linear.LayoutParams(size, MATCH))
    else
      ui.canvas.setLayoutParams(stacked and Linear.LayoutParams(MATCH, size) or Linear.LayoutParams(MATCH, 0, 1))
      ui.inspector.setLayoutParams(Linear.LayoutParams(MATCH, 0, 1))
    end
  end

  local function persistSplit()
    this.setSharedData(splitKey, tostring(ratio))
  end

  ui.splitter.onClick = function()
    if not splitSpace then return end
    -- Keyboard and accessibility clicks can cycle through the same split without dragging.
    if ratio > 0.66 then ratio = 0.38
    elseif ratio < 0.48 then ratio = 0.55
    else ratio = 0.72 end
    syncGeometry()
    persistSplit()
  end

  ui.splitter.setOnTouchListener(function(view, event)
    local action = event.getActionMasked()
    if action == MotionEvent.ACTION_DOWN then
      if not splitSpace or not canvasHeight then return false end
      splitterDrag = { start = event.getRawY(), height = canvasHeight, space = splitSpace, original = ratio }
      return true
    end
    local drag = splitterDrag
    if not drag then return false end
    if action == MotionEvent.ACTION_CANCEL or action == MotionEvent.ACTION_POINTER_DOWN then
      ratio, splitterDrag = drag.original, nil
      syncGeometry()
    elseif action == MotionEvent.ACTION_MOVE or action == MotionEvent.ACTION_UP then
      local delta = event.getRawY() - drag.start
      drag.moved = drag.moved or math.abs(delta) > touchSlop
      if drag.moved then
        ratio = clampSplit(drag.height + delta, drag.space) / drag.space
        syncGeometry()
      end
      if action == MotionEvent.ACTION_UP then
        splitterDrag = nil
        if drag.moved then persistSplit() else view.performClick() end
      end
    end
    return true
  end)

  local function styleTab(button, selected)
    button.setSelected(selected)
    button.setBackgroundTintList(selected and activeTone or idleTone)
    button.setTextColor(selected and onSecondaryTone or ink)
  end

  local function syncToolbar()
    styleTab(ui.preview, not state.editing)
    styleTab(ui.edit, state.editing == true)
    local hasLayout = state.editing or canvas ~= nil or #state.nodes > 0
    ui.edit.setEnabled(hasLayout)
    ui.edit.setAlpha(hasLayout and 1 or 0.38)
    ui.undo.setEnabled(state.canUndo == true)
    ui.redo.setEnabled(state.canRedo == true)
    local hasChanges = state.dirty == true or field ~= nil
    ui.save.setEnabled(hasChanges)
    if reviewAction then reviewAction.setVisible(hasChanges) end
    local showDynamic = not canvas and dynamicConfirm ~= nil
    show(ui.dynamicPreview, showDynamic)
    show(ui.notice, not state.editing and not showDynamic and (not canvas or state.canEdit == false)
      and state.note and state.note ~= "")
    syncGeometry()
  end

  local function restorePropertyScroll()
    if pendingPropertyScroll == nil or treeOpen or not state.editing then return end
    ui.propertyScroll.post(function()
      if pendingPropertyScroll == nil or treeOpen or not state.editing then return end
      ui.propertyScroll.scrollTo(0, pendingPropertyScroll)
      pendingPropertyScroll = nil
    end)
  end

  local function closeTreeKeyboard()
    if not treeSearch.hasFocus() then return end
    if keyboard then keyboard.hideSoftInputFromWindow(treeSearch.getWindowToken(), 0) end
    root.requestFocus()
  end

  local function setPane(wantTree)
    if not wantTree and treeOpen then closeTreeKeyboard() end
    treeOpen = wantTree
    styleTab(ui.propertiesTab, not wantTree)
    styleTab(ui.treeTab, wantTree)
    show(ui.propertyScroll, not wantTree)
    show(ui.treePane, wantTree)
    syncGeometry()
    restorePropertyScroll()
  end

  local function present(builder)
    if modal then modal.dismiss() end
    local dialog = builder.create()
    modal = dialog
    dialog.setOnDismissListener(function()
      if modal == dialog then modal = nil end
    end)
    dialog.show()
    return dialog
  end

  local function closeField()
    local previous = field
    if not previous then return end
    field = nil
    if keyboard and previous.input.hasFocus() then keyboard.hideSoftInputFromWindow(previous.input.getWindowToken(), 0) end
    renderProperties()
    syncToolbar()
  end

  finishValue = function(explicit)
    local pending = field
    if not pending then return true end
    local raw = tostring(pending.input.getText())
    if not explicit and raw == pending.original then
      closeField()
      return true
    end
    -- A canvas tap can change the selection while a value is open. Keep the
    -- field and select its original widget before passing a change to the host.
    if not selectNode(pending.path) then return false end
    show(pending.error, false)
    pending.failed = false
    submitting = pending
    local value = pending.numeric and (tonumber(raw) or raw) or raw
    local accepted = handlers.change(pending.name, value)
    submitting = nil
    if pending.failed or accepted == false then return false end
    closeField()
    return true
  end

  local function showField(path, property, draft)
    local kind = property.kind
    local multiline = kind == "text"
    local numeric = kind == "integer" or kind == "number"
    local initial = fieldOriginal(property)
    local help = kind == "size" and S.layout_helper_size_hint or kind == "color" and S.layout_helper_color_hint
      or property.unit and S.layout_helper_unit_hint:format(property.unit)
    local binding = {}
    local form = column(
      { InputLayout, hint = propertyLabel(property), layout_width = "match", layout_height = "wrap",
        { Input, id = "input", layout_width = "match", layout_height = "wrap", minHeight = "48dp",
          text = draft and draft.text or initial, textSize = "16sp", singleLine = not multiline,
          inputType = inputTypes[kind] or 0x80001,
          imeOptions = not multiline and "actionDone" or nil },
      },
      { Text, text = help, visibility = help and VISIBLE or GONE, textColor = muted, textSize = "14sp",
        layout_width = "match", layout_height = "wrap", paddingTop = "4dp" },
      { Text, id = "error", visibility = GONE, textColor = errorColor, textSize = "14sp",
        layout_width = "match", layout_height = "wrap", accessibilityLiveRegion = 1, paddingTop = "4dp" },
      { Linear, orientation = "horizontal", gravity = "end", layout_width = "match", layout_height = "wrap",
        UI.button { id = "cancel", text = S.layout_helper_cancel_value, variant = "text" },
        UI.button { id = "set", text = S.layout_helper_set_value, variant = "tonal", props = { layout_marginStart = "8dp" } },
      })
    form.paddingTop, form.paddingBottom = "8dp", "8dp"
    local content = loadlayout(form, binding)
    if multiline then
      binding.input.setMinLines(2)
      binding.input.setMaxLines(5)
    end
    if draft then
      local inputText = binding.input.getText()
      if tostring(inputText) ~= draft.text then return false end
      if isOffset(draft.selectionStart) and isOffset(draft.selectionEnd) then
        local length = inputText.length()
        binding.input.setSelection(math.min(draft.selectionStart, length), math.min(draft.selectionEnd, length))
      end
    end
    local pending = { path = path, name = property.name, original = initial, numeric = numeric,
      view = content, input = binding.input, error = binding.error }
    field = pending
    binding.cancel.onClick = closeField
    binding.set.onClick = function() finishValue(true) end
    if not multiline then
      binding.input.setOnEditorActionListener(function(_, action)
        if action ~= 6 then return false end
        finishValue(true)
        return true
      end)
    end

    renderProperties()
    syncToolbar()
    if not draft then
      binding.input.requestFocus()
      binding.input.post(function()
        if field == pending and keyboard and binding.input.hasFocus() then keyboard.showSoftInput(binding.input, 0) end
      end)
    end
    return true
  end

  local function openField(path, property)
    if finishValue() and selectNode(path) then showField(path, property) end
  end

  local function chooseValue(path, property)
    if not finishValue() or not selectNode(path) then return end
    local anchor = propertyAnchors[property.name]
    if not anchor then return end
    local menu = PopupMenu(activity, anchor)
    local function option(label, value)
      local item = menu.getMenu().add(label)
      item.setCheckable(true)
      item.setChecked(value == property.value)
      item.onMenuItemClick = function()
        anchor.post(function()
          if selectedPath() == path then handlers.change(property.name, value) end
        end)
        return true
      end
    end
    if property.kind == "boolean" then
      option(S.layout_helper_on, true)
      option(S.layout_helper_off, false)
    else
      for _, value in ipairs(property.choices or {}) do option(value, value) end
    end
    anchor.post(function()
      if propertyAnchors[property.name] == anchor and selectedPath() == path then menu.show() end
    end)
  end

  local function chooseFlags(path, property)
    if not finishValue() or not selectNode(path) then return end
    local choices = property.choices
    local tokens, initial, checked = {}, {}, {}
    if type(property.value) == "string" then
      for token in property.value:gmatch("[^|]+") do
        tokens[token:match("^%s*(.-)%s*$"):lower()] = true
      end
    end
    for index, choice in ipairs(choices) do
      initial[index] = tokens[choice:lower()] == true
      checked[index] = initial[index]
    end
    local gravity = property.name == "gravity" or property.name == "layout_gravity" or property.name == "layout_anchorGravity"
    -- Keep the checks in the ListView and this Lua table. The builder's initial
    -- boolean array would otherwise re-check programmatically cleared rows when they recycle.
    local dialog = present(Dialog(activity).setTitle(propertyLabel(property))
      .setMultiChoiceItems(choices, nil, function(dialog, position, enabled)
        local index = position + 1
        checked[index] = enabled
        if not enabled or not gravity then return end
        for other, choice in ipairs(choices) do
          if other ~= index and checked[other] and gravityConflicts(choices[index], choice) then
            checked[other] = false
            dialog.getListView().setItemChecked(other - 1, false)
          end
        end
      end)
      .setPositiveButton(S.layout_helper_set_value, function()
        if not state.editing or selectedPath() ~= path then return end
        local values, changed = {}, false
        for index, choice in ipairs(choices) do
          changed = changed or checked[index] ~= initial[index]
          if checked[index] then values[#values + 1] = choice end
        end
        if not changed then return end
        if #values == 0 then handlers.reset(property.name)
        else handlers.change(property.name, table.concat(values, "|")) end
      end)
      .setNegativeButton(android.R.string.cancel, nil))
    local list = dialog.getListView()
    for index, enabled in ipairs(checked) do
      if enabled then list.setItemChecked(index - 1, true) end
    end
  end

  local function propertyRow(property, node)
    local hasChoices = property.flags == true or property.kind == "enum"
    local available = node.editable and property.enabled
      and (not hasChoices or #(property.choices or {}) > 0)
    local canSwitch = available and property.kind == "boolean" and type(property.value) == "boolean"
    local linked = not available and property.stringResource and type(handlers.openString) == "function"
    local actionable = available or linked
    local name, label, value = property.name, propertyLabel(property), valueText(property)
    local left
    if canSwitch then
      left = { Switch, id = "toggle", text = label, checked = property.value,
        minHeight = "48dp", minWidth = "48dp", textSize = "14sp", textColor = ink }
    else
      local summary = text(value, muted)
      if available and property.kind == "text" then summary.maxLines, summary.ellipsize = 2, "end" end
      local labels = column(text(label, ink, true), summary)
      if linked then labels[#labels + 1] = text(S.layout_helper_open_string, accent) end
      labels.layout_width, labels.layout_weight = "0dp", 1
      local contents = { Linear, orientation = "horizontal", gravity = "center_vertical",
        layout_width = "match", layout_height = "wrap", paddingTop = "6dp", paddingBottom = "6dp",
        importantForAccessibility = actionable and 4 or nil, labels }
      if actionable then
        contents[#contents + 1] = { Image, src = appRes.drawable("chevron_right", muted),
          layout_width = "20dp", layout_height = "20dp", layout_marginStart = "8dp" }
      end
      left = { Card, id = "editValue", clickable = actionable and true or false, focusable = actionable and true or false,
        radius = "12dp", strokeWidth = 0, cardElevation = 0, cardBackgroundColor = 0,
        minimumHeight = "48dp", contentDescription = actionable and (label .. ", " .. value
          .. (linked and (", " .. S.layout_helper_open_string) or "")) or nil, contents }
    end
    left.layout_width, left.layout_height, left.layout_weight = "0dp", "wrap", 1

    local row = { Linear, orientation = "horizontal", gravity = "center_vertical",
      layout_width = "match", layout_height = "wrap", left }
    if available and property.value ~= nil then
      local resetHint = S.layout_helper_reset_property:format(label)
      row[#row + 1] = UI.button { id = "reset", text = S.layout_helper_reset, variant = "text", props = {
        layout_marginStart = "8dp", contentDescription = resetHint, tooltipText = resetHint,
      } }
    end
    local body = column(row)
    body.paddingBottom = "8dp"
    if not actionable then body[#body + 1] = text(property.readOnly or S.layout_helper_read_only_value, muted) end
    local binding = {}
    local view = loadlayout(body, binding)
    if canSwitch then
      local function onToggle(_, checked)
        if finishValue() and selectNode(node.path) then
          local previous = state
          handlers.change(name, checked)
          if state ~= previous then return end
        end
        binding.toggle.setOnCheckedChangeListener(nil)
        binding.toggle.setChecked(property.value)
        binding.toggle.setOnCheckedChangeListener(onToggle)
      end
      binding.toggle.setOnCheckedChangeListener(onToggle)
    elseif linked then
      binding.editValue.onClick = function()
        if finishValue() and selectNode(node.path) then handlers.openString(name) end
      end
    elseif available then
      propertyAnchors[name] = binding.editValue
      binding.editValue.onClick = function()
        if property.flags == true then chooseFlags(node.path, property)
        elseif hasChoices or property.kind == "boolean" then chooseValue(node.path, property)
        else openField(node.path, property) end
      end
    end
    if binding.reset then
      binding.reset.onClick = function()
        if finishValue() and selectNode(node.path) then handlers.reset(name) end
      end
    end
    return view
  end

  local function structureReady(path, action)
    return state.editing and selectedPath() == path and type(handlers.structure) == "function"
      and finishValue() and selectNode(path) and allowed(state.selected, action)
  end

  local function chooseChild(path)
    if not structureReady(path, "add") then return end
    local binding, choices, dialog = {}, column(), nil
    for index, className in ipairs(childClasses) do
      choices[#choices + 1] = UI.button { id = "class" .. index, text = className:match("[^.]+$"), variant = "text",
        props = { layout_width = "match", gravity = "start|center_vertical" } }
    end
    choices[#choices + 1] = { Text, id = "empty", text = S.layout_helper_widget_no_matches, textColor = muted,
      textSize = "14sp", layout_width = "match", layout_height = "wrap", padding = "12dp",
      visibility = GONE, accessibilityLiveRegion = 1 }
    local body = column(
      UI.textField { id = "query", hint = S.layout_helper_widget_search, props = {
        startIconDrawable = appRes.drawable("search"), endIconMode = InputLayout.END_ICON_CLEAR_TEXT,
      } },
      { Scroll, layout_width = "match", layout_height = "wrap", layout_marginTop = "8dp", choices })
    body.paddingStart, body.paddingEnd, body.paddingTop = "24dp", "24dp", "8dp"
    body.focusableInTouchMode = true
    local content = loadlayout(body, binding)
    for index, className in ipairs(childClasses) do
      binding["class" .. index].onClick = function()
        if not dialog.isShowing() then return end
        dialog.dismiss()
        if structureReady(path, "add") then handlers.structure("add", className) end
      end
    end
    watchSearch(binding.query.getEditText(), function(query)
      local any = false
      for index, className in ipairs(childClasses) do
        local visible = matches(className, query)
        show(binding["class" .. index], visible)
        any = any or visible
      end
      show(binding.empty, not any)
    end)
    content.requestFocus()
    dialog = present(Dialog(activity).setTitle(S.layout_helper_add_child).setView(content)
      .setNegativeButton(android.R.string.cancel, nil))
  end

  local function toolButton(id, label, variant, spaced)
    return UI.button { id = id, text = label, variant = variant, props = {
      layout_width = "0dp", layout_weight = 1, layout_marginStart = spaced and "8dp" or nil,
      paddingStart = "8dp", paddingEnd = "8dp", singleLine = false,
    } }
  end

  local function toolRow()
    return { Linear, orientation = "horizontal", layout_width = "match", layout_height = "wrap", paddingBottom = "8dp" }
  end

  local function structureTools(node)
    if type(handlers.structure) ~= "function" then return end
    local row, actions, binding = toolRow(), {}, {}
    local canAdd = allowed(node, "add")
    if canAdd then row[#row + 1] = toolButton("add", S.layout_helper_add_child, "tonal") end
    for _, entry in ipairs(nodeActions) do
      local action, label = entry[1], S[entry[2]]
      if allowed(node, action) then
        actions[#actions + 1] = { action, action == "source" and label:format(node.line) or label }
      end
    end
    if #actions > 0 then row[#row + 1] = toolButton("nodeMenu", S.layout_helper_node_actions, "text", canAdd) end
    if #row == 1 then return end

    local view = loadlayout(row, binding)
    if binding.add then binding.add.onClick = function() chooseChild(node.path) end end
    if binding.nodeMenu then
      binding.nodeMenu.onClick = function()
        local menu = PopupMenu(activity, binding.nodeMenu)
        for _, entry in ipairs(actions) do
          local action = entry[1]
          local item = menu.getMenu().add(entry[2])
          item.onMenuItemClick = function()
            root.post(function()
              if structureReady(node.path, action) then handlers.structure(action) end
            end)
            return true
          end
        end
        menu.show()
      end
    end
    return view
  end

  local function syncTransform()
    if not transformControls then return end
    local mode = state.transform
    styleTab(transformControls.move, mode == "move")
    if transformControls.resize then styleTab(transformControls.resize, mode == "resize") end
    show(transformControls.hint, mode == "move" or mode == "resize")
  end

  local function canResize()
    local width, height = false, false
    for _, property in ipairs(state.properties) do
      if property.enabled then
        width = width or property.name == "layout_width"
        height = height or property.name == "layout_height"
      end
    end
    return width and height
  end

  local function transformTools(node)
    if node.absolute ~= true or type(handlers.transform) ~= "function" then return end
    local row, binding = toolRow(), {}
    row[2] = toolButton("move", S.layout_helper_transform_move, "tonal")
    if canResize() then row[3] = toolButton("resize", S.layout_helper_transform_resize, "tonal", true) end
    local hint = notice(S.layout_helper_transform_hint, muted)
    hint.id = "hint"
    local view = loadlayout(column(row, hint), binding)
    local function toggle(mode)
      if not state.editing or selectedPath() ~= node.path or not finishValue() or not selectNode(node.path)
          or state.selected.absolute ~= true then return end
      local nextMode
      if state.transform ~= mode then
        if mode == "resize" and not canResize() then return end
        nextMode = mode
      end
      handlers.transform(nextMode)
    end
    binding.move.onClick = function() toggle("move") end
    if binding.resize then binding.resize.onClick = function() toggle("resize") end end
    transformControls = binding
    syncTransform()
    return view
  end

  renderProperties = function()
    propertyAnchors = {}
    transformControls = nil
    ui.properties.removeAllViews()
    local node = state.selected
    if not node then
      if state.note then ui.properties.addView(loadlayout(notice(state.note, muted), {})) end
      return
    end

    local id = nodeId(node)
    local title = text(node.label, ink, true)
    title.textSize = "18sp"
    if not id then title.paddingBottom = "12dp" end
    local heading = loadlayout(title, {})
    ViewCompat.setAccessibilityHeading(heading, true)
    ui.properties.addView(heading)
    if id then ui.properties.addView(loadlayout(notice(id, muted), {})) end
    local structure = structureTools(node)
    if structure then ui.properties.addView(structure) end
    local transform = transformTools(node)
    if transform then ui.properties.addView(transform) end
    if state.note then
      ui.properties.addView(loadlayout(notice(state.note, muted), {}))
    elseif #state.properties == 0 then
      ui.properties.addView(loadlayout(notice(S.layout_helper_no_properties, muted), {}))
    end

    local extra = {}
    local function addProperty(property)
      local editing = field and field.path == node.path and field.name == property.name
      ui.properties.addView(editing and field.view or propertyRow(property, node))
    end
    for _, property in ipairs(state.properties) do
      if propertyLabels[property.name] or property.value ~= nil then addProperty(property)
      else extra[#extra + 1] = property end
    end
    if #extra == 0 then return end
    local binding = {}
    local toggle = loadlayout(UI.button {
      id = "toggle", variant = "text",
      text = extraProperties and S.layout_helper_fewer_properties or S.layout_helper_more_properties,
      props = { layout_marginTop = "4dp" },
    }, binding)
    binding.toggle.onClick = function()
      if finishValue() then
        extraProperties = not extraProperties
        renderProperties()
      end
    end
    ui.properties.addView(toggle)
    for _, property in ipairs(extra) do
      if extraProperties or (field and field.path == node.path and field.name == property.name) then addProperty(property) end
    end
  end

  local treeData, collapsedNodes, query = {}, {}, ""
  local renderTree
  local adapter = Adapter(activity, treeData, { Linear, id = "branchRow", orientation = "horizontal", gravity = "center_vertical",
    layout_width = "match", layout_height = "wrap", layout_marginBottom = "8dp",
    UI.iconButton { id = "disclosure", icon = appRes.drawable("chevron_right"), props = {
      layout_width = "48dp", layout_height = "48dp", layout_marginEnd = "8dp",
    } },
    { Card, id = "row", radius = "12dp", cardElevation = 0, strokeWidth = 0,
      clickable = true, focusable = true, layout_width = "0dp", layout_height = "wrap", layout_weight = 1,
      { Linear, id = "labels", orientation = "vertical", layout_width = "match", layout_height = "wrap",
        minimumHeight = "48dp", gravity = "center_vertical", paddingTop = "6dp", paddingBottom = "6dp",
        paddingStart = "8dp", paddingEnd = "8dp",
        { Text, id = "name", textSize = "14sp", layout_width = "match", layout_height = "wrap" },
        { Text, id = "meta", textSize = "14sp", layout_width = "match", layout_height = "wrap" },
      },
    },
  })
  adapter.setDataBinder(function(row, item)
    local node = item.path ~= nil
    local picked, depth = item.picked, item.depth or 0
    row.row.setCardBackgroundColor(picked and secondaryTone or 0)
    row.row.setSelected(picked == true)
    row.branchRow.setPaddingRelative(dp(math.min(depth, 6) * 10), 0, 0, 0)
    row.labels.setImportantForAccessibility(node and 4 or 0)
    row.name.setTextColor(picked and onSecondaryTone or node and ink or muted)
    row.name.setText(item.label)
    row.meta.setTextColor(picked and onSecondaryTone or muted)
    row.disclosure.setVisibility(item.branch and VISIBLE or node and INVISIBLE or GONE)
    if item.branch then
      local label = (item.collapsed and S.layout_helper_tree_expand or S.layout_helper_tree_collapse):format(item.label)
      row.disclosure.setContentDescription(label)
      row.disclosure.setTooltipText(label)
      local down = root.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL and -90 or 90
      row.disclosure.setRotation(item.collapsed and 0 or down)
      row.disclosure.onClick = function()
        collapsedNodes[item.path] = not item.collapsed or nil
        renderTree()
      end
    else
      row.disclosure.setOnClickListener(nil)
    end
    if node then
      local id = nodeId(item)
      local level = S.layout_helper_node_level:format(depth + 1)
      local details = {}
      if id then details[#details + 1] = id end
      if not item.editable then details[#details + 1] = S.layout_helper_read_only end
      if depth > 6 then details[#details + 1] = level end
      local meta = table.concat(details, " · ")
      row.meta.setText(meta)
      show(row.meta, meta ~= "")
      if depth <= 6 then details[#details + 1] = level end
      row.row.setContentDescription(item.label .. ", " .. table.concat(details, ", "))
      row.row.setOnClickListener(function()
        if not finishValue() then return end
        if selectNode(item.path) then setPane(false) end
      end)
    else
      row.row.setContentDescription(nil)
      row.row.setOnClickListener(nil)
      show(row.meta, false)
    end
    row.row.setClickable(node)
    row.row.setFocusable(node)
  end)
  local treeManager = LayoutManager(activity)
  ui.tree.setLayoutManager(treeManager)
  ui.tree.setAdapter(adapter)
  local tree = Rows.new(treeData, adapter, function(item) return item.path or item.info end,
    function(a, b) return Rows.same(a, b, treeFields) end, function(item) return item end)
  local treeEmptyKey = {}

  renderTree = function()
    local items, results, nodes = {}, {}, state.nodes
    local searching = query ~= ""
    if searching then
      -- The tree is in preorder. Scanning backwards retains each match's ancestors,
      -- even when they are folded or the preview nodes use different path prefixes.
      local matchedDepth
      for index = #nodes, 1, -1 do
        local node = nodes[index]
        local depth = node.depth or 0
        if (matchedDepth and depth < matchedDepth) or matches(node.label, query) or matches(node.id, query) then
          results[index], matchedDepth = true, depth
        end
      end
    end
    local hiddenDepth
    for index, node in ipairs(nodes) do
      local depth, nextNode = node.depth or 0, nodes[index + 1]
      if hiddenDepth and depth <= hiddenDepth then hiddenDepth = nil end
      if not hiddenDepth and (not searching or results[index]) then
        local branch = not searching and nextNode ~= nil and (nextNode.depth or 0) > depth
        local folded = branch and collapsedNodes[node.path] == true
        items[#items + 1] = { path = node.path, label = node.label, id = node.id, depth = depth,
          editable = node.canEdit, picked = node.path == selectedPath(), branch = branch, collapsed = folded }
        if folded then hiddenDepth = depth end
      end
    end
    if #nodes == 0 or #items == 0 then
      items[#items + 1] = { info = treeEmptyKey,
        label = #nodes == 0 and S.layout_helper_no_nodes or S.layout_helper_tree_no_matches }
    end
    return tree.submit(items)
  end
  watchSearch(treeSearch, function(value)
    if query == value then return end
    query = value
    if renderTree() then treeManager.scrollToPosition(0) end
  end)

  function screen.setCanvas(view)
    if canvas == view then return end
    if canvas then ui.canvas.removeView(canvas) end
    canvas = view
    if canvas then
      dynamicConfirm = nil
      local parent = canvas.getParent()
      if parent then parent.removeView(canvas) end
      ui.canvas.addView(canvas)
    end
    syncToolbar()
  end

  function screen.ensureMounted()
    if not root.getParent() then activity.setContentView(root) end
  end

  function screen.showDynamicPreview(message, confirm)
    dynamicConfirm = type(confirm) == "function" and confirm or nil
    local detail = message and tostring(message) or ""
    if detail == S.layout_helper_dynamic_warning then detail = "" end
    ui.dynamicDetail.setText(detail)
    show(ui.dynamicDetail, detail ~= "")
    syncToolbar()
  end

  function screen.update(nextState)
    local last = state
    state = nextState
    if last.editing and not state.editing and treeOpen then closeTreeKeyboard() end
    local lastPath = last.selected and last.selected.path
    local changedPath = lastPath ~= selectedPath()
    if changedPath then pendingPropertyScroll, extraProperties = nil, false end
    local changedNode = last.selected ~= state.selected
      and (not last.selected or not state.selected or not Rows.same(last.selected, state.selected, nodeFields))
    if state.editing and (not last.editing or changedNode or last.note ~= state.note
        or not sameProperties(last.properties, state.properties)) then
      if changedPath then ui.propertyScroll.scrollTo(0, 0) end
      renderProperties()
    end
    if state.editing then renderTree() end
    syncTransform()
    ui.notice.setText(state.note or "")
    syncToolbar()
    restorePropertyScroll()
  end

  function screen.getDraft()
    local draft = { treeOpen = treeOpen, extraProperties = extraProperties,
      propertyScrollY = pendingPropertyScroll or math.max(0, ui.propertyScroll.getScrollY()) }
    if field then
      local start, stop = field.input.getSelectionStart(), field.input.getSelectionEnd()
      draft.field = {
        path = field.path, name = field.name, text = tostring(field.input.getText()), original = field.original,
        selectionStart = start >= 0 and start or nil, selectionEnd = stop >= 0 and stop or nil,
      }
    end
    return draft
  end

  local function restoreField(saved)
    local node = state.selected
    if type(saved) ~= "table" or type(saved.text) ~= "string" or not state.editing or not node
        or not node.editable or node.path ~= saved.path then return false end
    if field and (field.path ~= saved.path or field.name ~= saved.name) then return false end
    for _, property in ipairs(state.properties) do
      if property.name == saved.name and property.enabled and not property.flags
          and property.kind ~= "enum" and property.kind ~= "boolean"
          and (saved.original == nil or saved.original == fieldOriginal(property)) then
        -- The host has already restored the selection. Do not finish another value or select again.
        return showField(node.path, property, saved)
      end
    end
    return false
  end

  function screen.restoreDraft(record)
    if type(record) ~= "table" then return false end
    local ok, restored = pcall(function()
      if record.field ~= nil and not restoreField(record.field) then return false end
      if extraProperties ~= (record.extraProperties == true) then
        extraProperties = record.extraProperties == true
        if state.editing then renderProperties() end
      end
      pendingPropertyScroll = isOffset(record.propertyScrollY) and record.propertyScrollY or nil
      setPane(record.treeOpen == true)
      return true
    end)
    if not ok then field, pendingPropertyScroll = nil, nil end
    return ok and restored
  end

  function screen.hasUnappliedChanges()
    return state.dirty == true or (field ~= nil and tostring(field.input.getText()) ~= field.original)
  end

  function screen.review(changes, confirm)
    local body = column(notice(S.layout_helper_review_count:format(#changes), muted))
    body.paddingStart, body.paddingEnd = "24dp", "24dp"
    body.paddingTop, body.paddingBottom = "8dp", "8dp"
    for _, change in ipairs(changes) do
      local section = column(text(change.label, ink, true))
      if change.name then section[#section + 1] = notice(change.name, muted) end
      local function value(label, data, color)
        if data == nil then return end
        local line = text(tostring(data), color)
        line.textIsSelectable, line.paddingBottom = true, "8dp"
        section[#section + 1] = text(label, muted)
        section[#section + 1] = line
      end
      value(S.layout_helper_before, change.before, ink)
      value(S.layout_helper_after, change.after, accent)
      section.paddingBottom = "16dp"
      body[#body + 1] = section
    end
    local content = loadlayout({ Scroll, layout_width = "match", layout_height = "wrap", body }, {})
    local builder = Dialog(activity).setTitle(S.layout_helper_review).setView(content)
      .setNegativeButton(S.layout_helper_keep_editing, nil)
    if #changes > 0 then
      builder.setPositiveButton(handlers.saveText, function(dialog)
        dialog.dismiss()
        confirm()
      end)
    end
    present(builder)
  end

  function screen.error(message)
    message = tostring(message)
    if submitting then
      submitting.failed = true
      submitting.error.setText(message)
      show(submitting.error, true)
      return
    end
    present(Dialog(activity).setTitle(S.layout_helper).setMessage(message).setPositiveButton(android.R.string.ok, nil))
  end

  function screen.addMenu(menu)
    reviewAction = menu.add(S.layout_helper_review)
    reviewAction.setVisible(state.dirty == true or field ~= nil)
    reviewAction.onMenuItemClick = function()
      if finishValue() and state.dirty then handlers.review() end
      return true
    end
    local legacy = menu.add(S.layout_helper_legacy)
    legacy.onMenuItemClick = function()
      if finishValue() then handlers.legacy() end
      return true
    end
  end

  ui.preview.onClick = function() if state.editing and finishValue() then handlers.mode(false) end end
  ui.edit.onClick = function() if not state.editing then handlers.mode(true) end end
  ui.propertiesTab.onClick = function() setPane(false) end
  ui.treeTab.onClick = function() if not treeOpen and finishValue() then setPane(true) end end
  ui.undo.onClick = function() if finishValue() then handlers.undo() end end
  ui.redo.onClick = function() if finishValue() then handlers.redo() end end
  ui.save.setText(handlers.saveText)
  ui.save.onClick = function() if finishValue() and state.dirty then handlers.save() end end
  ui.runDynamic.onClick = function() if not canvas and dynamicConfirm then dynamicConfirm() end end

  local layoutListener = luajava.createProxy("android.view.View$OnLayoutChangeListener", {
    onLayoutChange = function() root.post(syncGeometry) end,
  })
  root.addOnLayoutChangeListener(layoutListener)
  ui.workspace.addOnLayoutChangeListener(layoutListener)
  activity.getWindow().setSoftInputMode(WindowParams.SOFT_INPUT_ADJUST_RESIZE)
  setPane(false)
  syncToolbar()
  screen.ensureMounted()
  return screen
end

return Screen
