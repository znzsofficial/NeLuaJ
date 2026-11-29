--- Project selection only: reuse the home index and keep project paths as identity.
local M = {}
local Projects = require("mods.project.HomeProjects")
local Rows = require("activities.home.HomeRows")
local UI = require("mods.ui.Components")
local Dialog = luajava.bindClass("com.google.android.material.dialog.MaterialAlertDialogBuilder")
local Card = luajava.bindClass("com.google.android.material.card.MaterialCardView")
local Text = luajava.bindClass("com.google.android.material.textview.MaterialTextView")
local Image = luajava.bindClass("androidx.appcompat.widget.AppCompatImageView")
local Input = luajava.bindClass("androidx.appcompat.widget.AppCompatEditText")
local Linear = luajava.bindClass("android.widget.LinearLayout")
local Recycler = luajava.bindClass("androidx.recyclerview.widget.RecyclerView")
local LayoutManager = luajava.bindClass("androidx.recyclerview.widget.LinearLayoutManager")
local Adapter = luajava.bindClass("com.androlua.adapter.LuaRecyclerAdapter")
local TextWatcher = luajava.bindClass("android.text.TextWatcher")
local WindowParams = luajava.bindClass("android.view.WindowManager$LayoutParams")
local S = res.string
local VISIBLE, INVISIBLE, GONE = 0, 4, 8

function M.create(projects, selectedPath, onSelect)
  local colors, views = this.themeUtil, {}
  local onSurface, muted = colors.getColorOnSurface(), colors.getColorOnSurfaceVariant()
  local container = colors.getColorSurfaceContainerHigh()
  local selectedTone = colors.getColorSecondaryContainer()
  local onSelected = colors.getColorOnSecondaryContainer()
  local content = loadlayout({ Linear, orientation = "vertical", layout_width = "match", layout_height = "wrap",
    paddingStart = "16dp", paddingEnd = "16dp", paddingTop = "8dp",
    focusableInTouchMode = true,
    { Card, layout_width = "match", layout_height = "wrap", radius = "16dp", cardElevation = 0,
      strokeWidth = 0, cardBackgroundColor = container, layout_marginStart = "4dp", layout_marginEnd = "4dp",
      { Linear, orientation = "horizontal", gravity = "center_vertical", layout_width = "match",
        layout_height = "wrap", paddingStart = "16dp", paddingEnd = "4dp",
        { Image, src = res.drawable("search", muted), layout_width = "20dp", layout_height = "20dp",
          importantForAccessibility = 2 },
        { Input, id = "query", hint = S.home_search_projects, textColor = onSurface, hintTextColor = muted,
          textSize = "14sp", inputType = "text", singleLine = true, minHeight = "52dp",
          paddingStart = "12dp", paddingEnd = "8dp", backgroundColor = 0,
          layout_width = "0dp", layout_weight = 1, layout_height = "wrap" },
        UI.iconButton { id = "clear", icon = res.drawable("close", muted), description = S.clear,
          props = { visibility = GONE, minHeight = "48dp", minWidth = "48dp" } },
      },
    },
    { Text, id = "empty", text = S.home_no_search_results, textSize = "14sp", textColor = muted,
      visibility = GONE, accessibilityLiveRegion = 1, layout_width = "match", layout_height = "wrap",
      padding = "16dp" },
    { Recycler, id = "projects", clipToPadding = false, paddingTop = "8dp", paddingBottom = "4dp",
      layout_width = "match", layout_height = "0dp", layout_weight = 1 },
  }, views)

  local row = { Card, id = "row", radius = "12dp", cardElevation = 0, strokeWidth = 0,
    layout_width = "match", layout_height = "wrap", layout_marginBottom = "4dp", clickable = true, focusable = true,
    { Linear, orientation = "horizontal", gravity = "center_vertical", layout_width = "match", layout_height = "wrap",
      minimumHeight = "64dp", paddingStart = "12dp", paddingEnd = "12dp", paddingTop = "8dp", paddingBottom = "8dp",
      { Image, id = "icon", scaleType = "fitCenter", layout_width = "36dp", layout_height = "36dp",
        importantForAccessibility = 2 },
      { Linear, orientation = "vertical", layout_width = "0dp", layout_weight = 1,
        layout_height = "wrap", layout_marginStart = "12dp", layout_marginEnd = "8dp", importantForAccessibility = 4,
        { Text, id = "name", textSize = "16sp", textStyle = "bold", maxLines = 2, ellipsize = "end",
          layout_width = "match", layout_height = "wrap" },
        { Text, id = "metadata", textSize = "12sp", maxLines = 2, ellipsize = "end",
          layout_width = "match", layout_height = "wrap", layout_marginTop = "2dp" },
      },
      { Image, id = "check", src = res.drawable("check", onSelected), layout_width = "20dp", layout_height = "20dp",
        importantForAccessibility = 2 },
    },
  }
  local data = {}
  local adapter = Adapter(activity, data, row)
  local manager = LayoutManager(activity)
  views.projects.setLayoutManager(manager)
  views.projects.setAdapter(adapter)

  local dialog = Dialog(activity).setTitle(S.home_choose_project).setView(content)
    .setNegativeButton(android.R.string.cancel, nil).create()
  adapter.setDataBinder(function(binding, project)
    local chosen = project.path == selectedPath
    local title = project.appName or project.name
    local metadata = project.name
    if project.pkg and project.pkg ~= "" then
      metadata = title == project.name and project.pkg or (project.name .. " · " .. project.pkg)
    elseif title == project.name then
      metadata = S.mcp_project_folder:format(project.name)
    end
    binding.name.setText(title)
    binding.name.setTextColor(chosen and onSelected or onSurface)
    binding.metadata.setText(metadata)
    binding.metadata.setTextColor(chosen and onSelected or muted)
    binding.row.setCardBackgroundColor(chosen and selectedTone or 0)
    binding.row.setSelected(chosen)
    binding.row.setContentDescription(title .. ", " .. metadata .. (chosen and (", " .. S.mcp_project_selected) or ""))
    binding.check.setVisibility(chosen and VISIBLE or INVISIBLE)
    activity.loadImage(project.icon or res.drawable("dashboard", chosen and onSelected or muted), binding.icon)
    binding.row.setOnClickListener(function()
      if not dialog.isShowing() then return end
      onSelect(project)
      dialog.dismiss()
    end)
  end)
  local update = Rows.new(data, adapter, function(project) return project.path end,
    function(left, right) return left == right end, function(project) return project end)
  local function filter(query)
    local matches = Projects.filter(projects, query)
    if update.submit(matches) then manager.scrollToPosition(0) end
    views.clear.setVisibility(query == "" and GONE or VISIBLE)
    views.empty.setVisibility(#matches == 0 and VISIBLE or GONE)
  end
  views.query.addTextChangedListener(TextWatcher({
    beforeTextChanged = function() end,
    onTextChanged = function() end,
    afterTextChanged = function(value) filter(tostring(value or "")) end,
  }))
  views.clear.setOnClickListener(function() views.query.setText("") end)
  dialog.setOnShowListener(function()
    dialog.getWindow().setSoftInputMode(WindowParams.SOFT_INPUT_ADJUST_RESIZE + WindowParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
    content.requestFocus()
  end)
  filter("")
  for index, project in ipairs(projects) do
    if project.path == selectedPath then manager.scrollToPosition(index - 1); break end
  end
  return dialog
end

return M
