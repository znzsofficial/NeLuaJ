--- The connection panel edits a draft; a running MCP session belongs to the process.
local M = {}
local UI = require("mods.ui.Components")
local ProjectContext = require("mods.project.ProjectContext")
local Dialog = luajava.bindClass("com.google.android.material.dialog.MaterialAlertDialogBuilder")
local Card = luajava.bindClass("com.google.android.material.card.MaterialCardView")
local Text = luajava.bindClass("com.google.android.material.textview.MaterialTextView")
local Image = luajava.bindClass("androidx.appcompat.widget.AppCompatImageView")
local ViewCompat = luajava.bindClass("androidx.core.view.ViewCompat")
local Linear = luajava.bindClass("android.widget.LinearLayout")
local Scroll = luajava.bindClass("android.widget.ScrollView")
local View = luajava.bindClass("android.view.View")
local Typeface = luajava.bindClass("android.graphics.Typeface")
local Shape = luajava.bindClass("android.graphics.drawable.GradientDrawable")
local ClipData = luajava.bindClass("android.content.ClipData")
local PersistableBundle = luajava.bindClass("android.os.PersistableBundle")
local JSONObject = luajava.bindClass("org.json.JSONObject")
local File = luajava.bindClass("java.io.File")
local S = res.string
local VISIBLE, INVISIBLE, GONE = 0, 4, 8
local active, child, busy, activeRefresh = nil, nil, false, nil

local function runtime()
  return luajava.kotlinObject("com.nekolaska.mcp.server.McpRuntime")
end

local function verifiedProjectPath(root, path)
  local key = ProjectContext.normalize(path)
  if ProjectContext.projectKeyOf(key, root) ~= key then return nil end
  -- Check the physical directory but keep the lexical scope key used by the journal.
  local base, project = File(root).getCanonicalFile(), File(key).getCanonicalFile()
  if project.isDirectory() and project.canRead() and base.equals(project.getParentFile())
      and tostring(project.getName()) == key:match("([^/]+)$") then
    return key
  end
end

local function alive(dialog)
  return active == dialog and dialog.isShowing() and not activity.isFinishing() and not activity.isDestroyed()
end

local function closeChild()
  local dialog = child
  child = nil
  if dialog then pcall(function() dialog.dismiss() end) end
end

local function showChild(parent, dialog)
  if not alive(parent) then return end
  closeChild()
  child = dialog
  dialog.setOnDismissListener(function()
    if child == dialog then child = nil end
  end)
  dialog.show()
end

function M.dismiss()
  closeChild()
  local dialog = active
  active, activeRefresh = nil, nil
  if dialog then pcall(function() dialog.dismiss() end) end
end

function M.refresh()
  if activeRefresh then activeRefresh() end
end

local function connectionLayout(colors, ripple)
  local muted, onSurface = colors.getColorOnSurfaceVariant(), colors.getColorOnSurface()
  local function caption(id, text, margin)
    return { Text, id = id, text = text, textSize = "13sp", textColor = muted,
      visibility = text and VISIBLE or GONE, layout_width = "match", layout_height = "wrap",
      layout_marginTop = margin or "4dp" }
  end
  local function field(id, label, value, showPath)
    local labels = { Linear, orientation = "vertical", layout_width = "0dp", layout_weight = 1,
      layout_height = "wrap", importantForAccessibility = 4,
      { Text, text = label, textSize = "12sp", textColor = muted, layout_width = "match", layout_height = "wrap" },
      { Text, id = id .. "Value", text = value, textSize = "16sp", textColor = onSurface,
        textStyle = showPath and "bold" or "normal", layout_width = "match", layout_height = "wrap",
        layout_marginTop = "2dp" },
    }
    if showPath then labels[#labels + 1] = caption("projectPath", nil) end
    return { Linear, id = id, orientation = "horizontal", gravity = "center_vertical", minimumHeight = "64dp",
      layout_width = "match", layout_height = "wrap", paddingStart = "16dp", paddingEnd = "12dp",
      paddingTop = "8dp", paddingBottom = "8dp", clickable = true, focusable = true, backgroundResource = ripple,
      labels,
      { Image, id = id .. "Arrow", src = res.drawable("chevron_right", muted), layout_marginStart = "8dp",
        layout_width = "20dp", layout_height = "20dp", importantForAccessibility = 2 },
    }
  end
  local function divider()
    return { View, layout_width = "match", layout_height = "1dp", layout_marginStart = "16dp",
      layout_marginEnd = "16dp", backgroundColor = colors.getColorOutlineVariant(), importantForAccessibility = 2 }
  end

  return { Linear, orientation = "vertical", layout_width = "match", layout_height = "wrap",
    { Scroll, layout_width = "match", layout_height = "0dp", layout_weight = 1, clipToPadding = false,
      { Linear, orientation = "vertical", layout_width = "match", layout_height = "wrap",
        paddingStart = "24dp", paddingEnd = "24dp", paddingTop = "4dp", paddingBottom = "8dp",
        caption("directionHint", S.mcp_inbound_hint, "0dp"),
        { Card, id = "statusCard", radius = "16dp", cardElevation = 0, strokeWidth = 0,
          cardBackgroundColor = colors.getColorSurfaceContainerHigh(), layout_width = "match", layout_height = "wrap",
          layout_marginTop = "12dp",
          { Linear, orientation = "vertical", padding = "16dp", layout_width = "match", layout_height = "wrap",
            { Linear, orientation = "horizontal", gravity = "center_vertical", layout_width = "match", layout_height = "wrap",
              { View, id = "stateDot", layout_width = "8dp", layout_height = "8dp", importantForAccessibility = 2 },
              { Text, id = "status", text = S.mcp_stopped, textSize = "16sp", textStyle = "bold", textColor = onSurface,
                accessibilityLiveRegion = 1, layout_width = "0dp", layout_weight = 1, layout_height = "wrap",
                layout_marginStart = "10dp" },
            },
            { Text, id = "endpoint", visibility = GONE, textSize = "13sp", typeface = Typeface.MONOSPACE,
              textIsSelectable = true, layout_width = "match", layout_height = "wrap", layout_marginTop = "8dp" },
          },
        },
        { Card, radius = "16dp", cardElevation = 0, strokeWidth = 0, cardBackgroundColor = colors.getColorSurfaceContainerHigh(),
          layout_width = "match", layout_height = "wrap", layout_marginTop = "16dp",
          { Linear, orientation = "vertical", layout_width = "match", layout_height = "wrap",
            field("project", S.mcp_scope, S.home_choose_project, true), divider(),
            field("permission", S.mcp_permissions, S.mcp_access_read), divider(),
            field("authentication", S.mcp_authentication, S.mcp_auth_on),
          },
        },
        caption("accessHint", S.mcp_choose_hint, "8dp"),
        caption("tokenWarning", nil, "6dp"),
        { Linear, id = "tokenActions", orientation = "vertical", visibility = GONE,
          layout_width = "match", layout_height = "wrap", layout_marginTop = "8dp",
          caption("copyHint", S.mcp_copy_separate_hint),
          UI.button { id = "token", text = S.mcp_copy_token, variant = "tonal", props = { layout_width = "match" } },
          UI.button { id = "rotate", text = S.mcp_rotate, variant = "text", props = { layout_width = "match" } },
        },
        { Linear, orientation = "horizontal", gravity = "center_vertical", layout_width = "match",
          layout_height = "wrap", layout_marginTop = "12dp",
          { Text, id = "recentHeading", text = S.mcp_recent, textColor = onSurface, textSize = "14sp", textStyle = "bold",
            layout_width = "0dp", layout_weight = 1, layout_height = "wrap" },
          UI.button { id = "refresh", text = S.mcp_refresh, variant = "text" },
        },
        { Linear, id = "recent", orientation = "vertical", layout_width = "match", layout_height = "wrap" },
        UI.button { id = "help", text = S.mcp_connection_help, variant = "text",
          props = { layout_marginTop = "8dp", icon = res.drawable("help", colors.getColorPrimary()) } },
      },
    },
    { Linear, orientation = "vertical", layout_width = "match", layout_height = "wrap",
      paddingStart = "24dp", paddingEnd = "24dp", paddingBottom = "4dp",
      { Text, id = "feedback", textSize = "13sp", visibility = GONE, accessibilityLiveRegion = 1,
        layout_width = "match", layout_height = "wrap", paddingBottom = "4dp" },
      UI.button { id = "primary", text = S.mcp_start, props = { layout_width = "match" } },
    },
  }
end

-- Only the editor supplies a project snapshot; the home entry has no preset.
function M.show(editor)
  if active or activity.isFinishing() or activity.isDestroyed() then return end
  local editorProject = editor and editor.projectRoot
  local pendingPreselection = editorProject
  local colors, views = this.themeUtil, {}
  local onSurface, muted = colors.getColorOnSurface(), colors.getColorOnSurfaceVariant()
  local runningTone, runningInk = colors.getColorSecondaryContainer(), colors.getColorOnSecondaryContainer()
  local outline = colors.getColorOutline()
  local selected, displayName, writable, running, valid, revoked = nil, nil, false, false, false, false
  local requireToken, stopButton, activation = true, nil, ""
  local attrs = activity.obtainStyledAttributes({ android.R.attr.selectableItemBackground })
  local ripple = attrs.getResourceId(0, 0)
  attrs.recycle()

  local content = loadlayout(connectionLayout(colors, ripple), views)
  ViewCompat.setAccessibilityHeading(views.recentHeading, true)
  local dot = Shape()
  dot.setShape(Shape.OVAL)
  views.stateDot.setBackground(dot)
  local dialog = Dialog(activity).setTitle(S.mcp_title).setView(content)
    .setNegativeButton(S.ai_close, nil).setNeutralButton(S.mcp_stop, nil).create()
  active = dialog

  local function canEdit() return alive(dialog) and not busy and valid and not running end
  local function feedback(message, failed)
    views.feedback.setText(message or "")
    views.feedback.setTextColor(failed and colors.getColorError() or muted)
    views.feedback.setVisibility(message and VISIBLE or GONE)
  end
  local function controls()
    local editable = canEdit()
    for _, id in ipairs({ "project", "permission", "authentication" }) do
      views[id].setEnabled(editable)
      views[id .. "Arrow"].setVisibility(running and INVISIBLE or VISIBLE)
    end
    local title = selected and (displayName or selected:match("([^/]+)$") or selected) or S.home_choose_project
    local access = writable and S.mcp_access_write or S.mcp_access_read
    local authentication = requireToken and S.mcp_auth_on or S.mcp_auth_off
    local canCopy = valid and running and not revoked
    views.projectValue.setText(title)
    views.project.setContentDescription(S.mcp_scope .. ", " .. title .. (selected and (", " .. selected) or ""))
    views.projectPath.setText(selected or "")
    views.projectPath.setVisibility(selected and VISIBLE or GONE)
    views.permissionValue.setText(access)
    views.permission.setContentDescription(S.mcp_permissions .. ", " .. access)
    views.authenticationValue.setText(authentication)
    views.authentication.setContentDescription(S.mcp_authentication .. ", " .. authentication)
    local hint = selected and S.mcp_access_hint or S.mcp_choose_hint
    if revoked then
      hint = S.mcp_scope_revoked_hint
    elseif running then
      hint = editorProject and selected ~= editorProject and S.mcp_editor_other_project_hint or S.mcp_locked_hint
    end
    views.accessHint.setText(hint)
    views.tokenWarning.setText(S.mcp_no_token_hint)
    views.tokenWarning.setTextColor(colors.getColorError())
    views.tokenWarning.setVisibility((requireToken or revoked) and GONE or VISIBLE)
    views.tokenActions.setVisibility(canCopy and requireToken and VISIBLE or GONE)
    views.token.setEnabled(not busy and canCopy and requireToken)
    views.rotate.setEnabled(not busy and canCopy and requireToken)
    views.primary.setText(running and S.mcp_copy_config or S.mcp_start)
    views.primary.setVisibility(revoked and GONE or VISIBLE)
    views.primary.setEnabled(not busy and (canCopy or (editable and selected ~= nil)))
    views.refresh.setEnabled(not busy)
    if stopButton then
      stopButton.setVisibility(running and VISIBLE or GONE)
      stopButton.setEnabled(not busy and valid and running)
    end
  end

  local function renderRecent(state)
    views.recent.removeAllViews()
    local entries = state and state.optJSONArray("recent")
    if not entries or entries.length() == 0 then
      views.recent.addView(loadlayout({ Text, text = S.mcp_recent_empty, textSize = "13sp", textColor = muted,
        paddingBottom = "8dp", layout_width = "match", layout_height = "wrap" }))
      return
    end
    for i = 0, math.min(entries.length(), 5) - 1 do
      local entry = entries.optJSONObject(i)
      if entry then
        local timestamp = tonumber(tostring(entry.optLong("time", 0))) or 0
        local time = timestamp > 0 and os.date("%H:%M:%S", math.floor(timestamp / 1000)) or ""
        local success = entry.optBoolean("success", false)
        local deadlineReached = entry.optBoolean("deadlineReached", false)
        local trace = tostring(entry.optString("traceId", ""))
        local code = tostring(entry.optString("errorCode", ""))
        local detail = time .. (time ~= "" and " · " or "") .. (success and S.mcp_call_success or S.mcp_call_failed)
        if deadlineReached then detail = detail .. " · " .. S.mcp_call_deadline end
        if entry.has("httpStatus") then detail = detail .. " · HTTP " .. tostring(entry.optLong("httpStatus", 0)) end
        if code ~= "" then detail = detail .. " · " .. code end
        if trace ~= "" then detail = detail .. " · #" .. trace:sub(1, 8) end
        views.recent.addView(loadlayout({ Linear, orientation = "vertical", layout_width = "match", layout_height = "wrap",
          paddingTop = "4dp", paddingBottom = "8dp",
          { Text, text = tostring(entry.optString("tool", "")), textSize = "14sp", textColor = onSurface,
            layout_width = "match", layout_height = "wrap" },
          { Text, text = detail, textSize = "12sp", textColor = success and muted or colors.getColorError(),
            layout_width = "match", layout_height = "wrap" },
        }))
      end
    end
  end

  local work
  local function refresh(raw, message, failed)
    local ok, state = pcall(function() return JSONObject(raw or tostring(runtime().status())) end)
    valid = ok
    if ok then
      local wasRunning, revokedBefore = running, revoked
      running = state.optBoolean("running", false)
      activation = tostring(state.optString("activationId", ""))
      revoked = running and state.optBoolean("authorizationRevoked", false)
      if running then
        local path = tostring(state.optString("projectRoot", ""))
        if path ~= selected then selected, displayName = path, nil end
        writable = state.optBoolean("writable", false)
        requireToken = state.optBoolean("requireToken", true)
        views.endpoint.setText(tostring(state.optString("endpoint", "http://127.0.0.1:8765/mcp")))
      elseif revokedBefore or (editor and wasRunning) then
        -- Never use a previous service's permissions for a new editor draft.
        -- If the preferred path lost authorization, require a new picker selection.
        pendingPreselection = (not revokedBefore or selected ~= editorProject) and editorProject or nil
        selected, displayName, writable, requireToken = nil, nil, false, true
      elseif wasRunning then
        -- This is a new authorization draft even when the project stays selected.
        writable, requireToken = false, true
      end
      if not message and state.has("error") and not state.isNull("error") then message, failed = S.mcp_failed, true end
    else
      message, failed = S.mcp_failed, true
    end
    local showEndpoint = valid and running and not revoked
    views.status.setText(valid and (revoked and S.mcp_scope_revoked or (running and S.mcp_running or S.mcp_stopped))
      or S.mcp_status_unavailable)
    views.status.setTextColor(revoked and colors.getColorError() or (showEndpoint and runningInk or onSurface))
    views.endpoint.setTextColor(runningInk)
    views.endpoint.setVisibility(showEndpoint and VISIBLE or GONE)
    views.statusCard.setCardBackgroundColor(showEndpoint and runningTone or colors.getColorSurfaceContainerHigh())
    dot.setColor(showEndpoint and colors.getColorPrimary() or outline)
    feedback(busy and S.mcp_working or message, not busy and failed)
    renderRecent(ok and state or nil)
    controls()

    if pendingPreselection and canEdit() then
      local path, root = pendingPreselection, tostring(Bean.Path.app_root_pro_dir)
      pendingPreselection = nil
      -- Only an explicit picker tap can open the storage permission screen.
      if not this.checkStoragePermission() then
        feedback(S.need_manage_permission, true)
        return
      end
      work(function() return verifiedProjectPath(root, path) end, function(verified)
        refresh() -- Service may have been started from another activity while checking the path.
        if not canEdit() or root ~= tostring(Bean.Path.app_root_pro_dir) then return end
        selected, displayName = verified, nil
        controls()
        if not verified then feedback(S.home_invalid_project, true) end
      end)
    end
  end

  work = function(action, done)
    if busy or not alive(dialog) then return end
    busy = true
    controls()
    feedback(S.mcp_working)
    local function finish(result)
      busy = false
      if not alive(dialog) then
        M.refresh()
      elseif type(result) == "table" and result.ok then
        done(result.value)
      else
        refresh(nil, S.mcp_failed, true)
      end
    end
    local launched = pcall(xTask, function()
      local ok, value = pcall(action)
      -- Don't send runtime exception details or credentials to a logger.
      return { ok = ok, value = ok and value or nil }
    end, finish, "io")
    if not launched then finish(nil) end
  end

  views.project.setOnClickListener(function()
    if not canEdit() then return end
    if not this.checkStoragePermission() then
      feedback(S.need_manage_permission, true)
      this.requestStoragePermission()
      return
    end
    local root = tostring(Bean.Path.app_root_pro_dir)
    work(function() return require("mods.project.HomeProjects").scan(root) end, function(result)
      refresh()
      if not canEdit() or root ~= tostring(Bean.Path.app_root_pro_dir) then return end
      if result and result.status == "rename_pending" then feedback(S.home_rename_pending, true); return end
      if not result or not result.projects then feedback(S.home_scan_failed, true); return end
      if #result.projects == 0 then feedback(S.mcp_no_projects, false); return end
      local picker = require("mods.mcp.ProjectPickerUi").create(result.projects, selected, function(project)
        if not canEdit() or root ~= tostring(Bean.Path.app_root_pro_dir) then return end
        selected, displayName = project.path, project.appName or project.name
        controls()
        feedback()
      end)
      showChild(dialog, picker)
    end)
  end)

  local function choose(title, labels, checked, update)
    if not canEdit() then return end
    showChild(dialog, Dialog(activity).setTitle(title)
      .setSingleChoiceItems(labels, checked, function(picker, which)
        if canEdit() then update(tonumber(tostring(which))); controls(); feedback() end
        picker.dismiss()
      end).setNegativeButton(android.R.string.cancel, nil).create())
  end
  views.permission.setOnClickListener(function()
    choose(S.mcp_permissions, { S.mcp_read_only, S.mcp_read_write }, writable and 1 or 0,
      function(which) writable = which == 1 end)
  end)
  views.authentication.setOnClickListener(function()
    choose(S.mcp_authentication, { S.mcp_token_required, S.mcp_token_optional }, requireToken and 0 or 1,
      function(which) requireToken = which == 0 end)
  end)

  local function copy(token)
    if not alive(dialog) or busy or not valid or not running or revoked or (token and not requireToken) then return end
    local ok = pcall(function()
      local value = tostring(runtime().connectionValue(activation, token))
      assert(value ~= "", "No connection to copy")
      local clip = ClipData.newPlainText("MCP", value)
      if token then
        pcall(function()
          local extras = PersistableBundle()
          extras.putBoolean("android.content.extra.IS_SENSITIVE", true)
          clip.getDescription().setExtras(extras)
        end)
      end
      activity.getSystemService("clipboard").setPrimaryClip(clip)
    end)
    if ok then feedback(S.mcp_copied) else refresh(nil, S.mcp_failed, true) end
  end
  views.primary.setOnClickListener(function()
    if running then copy(false); return end
    if not canEdit() or not selected then return end
    local path, allowWrite, authenticate = selected, writable, requireToken
    local root, agentRoot = tostring(Bean.Path.app_root_pro_dir), tostring(Bean.Path.agent_root_dir)
    local context = activity.getApplicationContext()
    work(function()
      local verified = verifiedProjectPath(root, path)
      if not verified then return nil end
      return tostring(runtime().start(context, verified, agentRoot, allowWrite, authenticate))
    end, function(raw)
      if raw then refresh(raw) else refresh(nil, S.home_invalid_project, true) end
    end)
  end)
  views.token.setOnClickListener(function() copy(true) end)
  views.rotate.setOnClickListener(function()
    if busy or not valid or not running or revoked or not requireToken then return end
    local expected = activation
    showChild(dialog, Dialog(activity).setTitle(S.mcp_rotate).setMessage(S.mcp_rotate_hint)
      .setPositiveButton(S.mcp_rotate, function()
        work(function() return tostring(runtime().rotateTokenIfCurrent(expected)) end, refresh)
      end).setNegativeButton(android.R.string.cancel, nil).create())
  end)
  views.refresh.setOnClickListener(function() refresh() end)
  views.help.setOnClickListener(function()
    showChild(dialog, Dialog(activity).setTitle(S.mcp_connection_help).setMessage(S.mcp_adb .. "\n\n" .. S.mcp_lifetime)
      .setPositiveButton(S.ai_close, nil).create())
  end)
  dialog.setOnShowListener(function()
    stopButton = dialog.getButton(-3) -- BUTTON_NEUTRAL; stop keeps the panel open.
    stopButton.setOnClickListener(function()
      if busy or not valid or not running then return end
      local expected = activation
      work(function() return runtime().stopIfCurrent(expected) end, function(wasRevoked)
        revoked = revoked or wasRevoked == true
        refresh()
      end)
    end)
    controls()
  end)
  activeRefresh = function() if alive(dialog) and not busy then refresh() end end
  dialog.setOnDismissListener(function()
    if active == dialog then active, activeRefresh = nil, nil; closeChild() end
  end)
  dialog.show()
  refresh()
end

return M
