---@diagnostic disable: undefined-global
import "android.animation.ValueAnimator"
import "android.graphics.drawable.GradientDrawable"
import "android.view.View"
import "android.widget.FrameLayout"
import "android.widget.LinearLayout"
import "androidx.appcompat.widget.AppCompatImageView"
import "androidx.core.graphics.ColorUtils"
import "androidx.recyclerview.widget.RecyclerView"
import "androidx.recyclerview.widget.LinearLayoutManager"
import "com.androlua.LuaTarget"
import "com.google.android.material.checkbox.MaterialCheckBox"
import "com.google.android.material.textview.MaterialTextView"
import "github.znzsofficial.adapter.LuaCustRecyclerHolder"
import "github.znzsofficial.adapter.PopupRecyclerAdapter"

local ImageRequestBuilder = bindClass "coil3.request.ImageRequest$Builder"
local Path = require "activities.main.FileBrowserPath"
local Rows = require "activities.main.FileBrowserRows"
local VISIBLE, INVISIBLE, GONE = 0, 4, 8
local SKELETON, SKELETON_DELAY_MS = 1, 180
local ROW_HEIGHT, LABEL_SIZE = "48dp", "14sp"
-- Give shallow branches more separation without taking more width at the deepest levels.
local TREE_INDENTS_DP = { 0, 12, 24, 28, 32 }
local M = {}

local function itemLayout(ripple, moreTint)
    return {
        LinearLayout, id = "row", layout_width = "match", layout_height = "wrap",
        gravity = "center_vertical",
        {
            LinearLayout, id = "contents", layout_width = "0dp", layout_height = "wrap", layout_weight = 1,
            minHeight = ROW_HEIGHT, gravity = "center_vertical", paddingStart = "12dp", paddingEnd = "4dp",
            backgroundResource = ripple, clickable = true, focusable = true,
            {
                AppCompatImageView, id = "disclosure", layout_width = "20dp", layout_height = "24dp",
                importantForAccessibility = 2, visibility = GONE,
            },
            {
                MaterialCheckBox, id = "check", layout_width = "40dp", layout_height = "48dp",
                clickable = false, focusable = false, importantForAccessibility = 2, visibility = GONE,
            },
            {
                MaterialTextView, id = "name", layout_width = "0dp", layout_height = "wrap", layout_weight = 1,
                textSize = LABEL_SIZE, maxLines = 1, ellipsize = "middle", compoundDrawablePadding = "8dp",
            },
        },
        {
            AppCompatImageView, id = "more", styleAttr = "?attr/actionOverflowButtonStyle",
            iconTint = moreTint,
            layout_width = "48dp", layout_height = "48dp", clickable = true, focusable = true,
        },
    }
end

local function skeletonLayout()
    return {
        LinearLayout, id = "placeholder", layout_width = "match", layout_height = "wrap",
        minHeight = ROW_HEIGHT, gravity = "center_vertical", importantForAccessibility = 4,
        descendantFocusability = 0x60000, clickable = false, focusable = false,
        {
            View, id = "placeholderIcon", layout_width = "18dp", layout_height = "18dp",
            layout_marginStart = "3dp", layout_marginEnd = "11dp",
        },
        {
            FrameLayout, layout_width = "0dp", layout_height = "wrap", layout_weight = 3,
            -- Reserve the same font-scaled line box as a real row.
            {
                MaterialTextView, layout_width = "match", layout_height = "wrap",
                textSize = LABEL_SIZE, maxLines = 1, visibility = INVISIBLE,
            },
            {
                View, id = "placeholderLabel", layout_width = "match", layout_height = "10dp",
                layout_gravity = "center_vertical",
            },
        },
        { View, layout_width = "0dp", layout_height = "1dp", layout_weight = 2 },
    }
end

function M.attach(recycler, actions)
    local rows, view = {}, {}
    local scope, settledDirectory, direction, pendingReveal
    local holdingDirectoryRows = false
    local normalAccessibility = recycler.getImportantForAccessibility()
    local S, colors, dp = res.string, this.themeUtil, this.dpToPx
    local ink, muted = colors.getColorOnSurface(), colors.getColorOnSurfaceVariant()
    local moreTint = ColorUtils.blendARGB(muted, colors.getColorOutline(), 0.5)
    local placeholderTint = ColorUtils.blendARGB(colors.getColorBackground(), muted, 0.13)
    local attributes = activity.obtainStyledAttributes({ android.R.attr.selectableItemBackground })
    local layout = itemLayout(attributes.getResourceId(0, 0), moreTint)
    attributes.recycle()
    local placeholder = skeletonLayout()
    local easing = luajava.newInstance "android.view.animation.DecelerateInterpolator"
    local treeAnimator = recycler.getItemAnimator()
    treeAnimator.setSupportsChangeAnimations(false)
    treeAnimator.setAddDuration(120)
    treeAnimator.setRemoveDuration(100)
    treeAnimator.setMoveDuration(150)
    recycler.setItemAnimator(nil)
    local treeMotion = false

    local function canAnimate()
        return ValueAnimator.areAnimatorsEnabled() and recycler.isShown()
    end

    local function setTreeMotion(enabled)
        if treeMotion == enabled then return end
        treeMotion = enabled
        recycler.setItemAnimator(enabled and treeAnimator or nil)
    end

    local function cancelDirectoryMotion()
        recycler.animate().cancel()
        recycler.setTranslationY(0)
        recycler.setAlpha(1)
    end

    local function rounded(radius)
        local shape = GradientDrawable()
        shape.setColor(placeholderTint)
        shape.setCornerRadius(dp(radius))
        return shape
    end

    local function insetFor(item)
        local indent = TREE_INDENTS_DP[math.min((item.depth or 0) + 1, #TREE_INDENTS_DP)]
        return 12 + indent
    end

    local imageLoader = this.getImageLoader()
    local selectedInk, selectedFill = colors.getColorOnPrimaryContainer(), colors.getColorPrimaryContainer()
    local primary, secondary, tertiary = colors.getColorPrimary(), colors.getColorSecondary(), colors.getColorTertiary()
    local iconColor = {
        folder = primary, folder_up = muted, folder_mod = secondary, folder_lib = secondary,
        folder_src = primary, folder_res = tertiary, folder_assets = tertiary, folder_build = tertiary,
        folder_git = secondary, folder_test = secondary, folder_doc = muted, folder_config = muted,
        folder_java = tertiary, folder_hidden = muted,
        file_code = primary, file_c_code = secondary, file_xml = tertiary, file_json = tertiary,
        file_text = muted, file_img = secondary, file_audio = secondary, file_video = secondary,
        file_zip = muted, file_apk = primary, file_java = tertiary, file_dex = tertiary, file_sig = muted,
    }
    local iconSize = dp(24)

    local function iconOf(name, tint)
        local icon = res.drawable(name, tint or iconColor[name] or muted)
        if icon then icon.setBounds(0, 0, iconSize, iconSize) end
        return icon
    end

    local function releaseImage(row)
        local disposable = row.coil_disposable
        row.coil_disposable, row.bind_token = nil, nil
        if disposable then disposable.dispose() end
    end

    local function setRowIcon(row, item)
        local function setIcon(icon)
            row.name.setCompoundDrawablesRelative(icon, nil, nil, nil)
        end
        if item.img ~= "Project" then setIcon(iconOf(item.img)); return end
        setIcon(iconOf("android_studio", secondary))
        if not item.iconRevision then return end
        local token, imageScope = {}, scope
        row.bind_token = token
        row.coil_disposable = imageLoader.enqueue(ImageRequestBuilder(activity)
            .data(item.path .. "/icon.png")
            .memoryCacheKeyExtra("project-icon", item.iconRevision)
            .target(LuaTarget(this, LuaTarget.Listener {
                onStart = function() end,
                onError = function() end,
                onSuccess = function(drawable)
                    if row.bind_token ~= token or scope ~= imageScope then return end
                    drawable.setBounds(0, 0, iconSize, iconSize)
                    setIcon(drawable)
                end,
            })).build())
    end

    local function bindRow(holder, position)
        local row, item = holder.Tag, rows[position + 1]
        if not item then return end
        if item.kind == "skeleton" then
            local inset = insetFor(item) + (item.depth and 20 or 0)
            row.placeholder.setPaddingRelative(math.floor(dp(inset) + 0.5), 0, math.floor(dp(4) + 0.5), 0)
            return
        end
        releaseImage(row)
        local tree, status = item.depth ~= nil, item.kind == "status"
        local selecting, checked, active = actions.rowState(item)
        local highlighted = checked or active
        local branch = tree and item.isDirectory and not status
        local retry = status and item.status == "failed"
        local inset = dp(insetFor(item))
        row.contents.setPaddingRelative(math.floor(inset + 0.5), 0, math.floor(dp(4) + 0.5), 0)
        row.row.setBackgroundColor(highlighted and selectedFill or 0)
        row.contents.setSelected(highlighted)
        row.check.setVisibility(selecting and not item.is_up and VISIBLE or GONE)
        row.check.setChecked(checked)
        row.more.setVisibility(not selecting and not item.is_up and not status and VISIBLE or GONE)
        row.name.setTextColor(highlighted and selectedInk or (status and muted or ink))
        row.name.setMaxLines(status and 3 or 1)
        row.name.setCompoundDrawablesRelative(nil, nil, nil, nil)

        if status then
            local label = retry and (S.editor_folder_failed .. " " .. S.retry) or S.editor_folder_empty
            row.name.setText(label)
            row.contents.setContentDescription(retry and label or nil)
        else
            row.name.setText(item.file_name)
            row.contents.setContentDescription(branch and
                (item.expanded and S.editor_tree_collapse or S.editor_tree_expand):format(item.file_name) or nil)
            row.more.setContentDescription(S.more .. ": " .. item.file_name)
            row.more.setTooltipText(S.more)
            setRowIcon(row, item)
        end

        row.disclosure.setVisibility(branch and VISIBLE or tree and INVISIBLE or GONE)
        local key = Rows.key(item)
        if branch then
            row.disclosure.setImageDrawable(res.drawable("ic_chevron_right", muted))
            local down = recycler.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL and -90 or 90
            local angle = item.expanded and down or 0
            local rotation = row.disclosure.animate()
            rotation.cancel()
            if row.boundScope == scope and row.boundKey == key and row.expanded ~= item.expanded
                and treeMotion and canAnimate() then
                rotation.rotation(angle).setInterpolator(easing).setDuration(140).start()
            else
                row.disclosure.setRotation(angle)
            end
        elseif row.expanded ~= nil then
            row.disclosure.animate().cancel()
            row.disclosure.setRotation(0)
        end
        row.boundScope, row.boundKey, row.expanded = scope, key, item.expanded

        local function liveItem()
            if holdingDirectoryRows or row.boundScope ~= scope or not actions.isCurrent() then return end
            local index = holder.getBindingAdapterPosition()
            local live = rows[index + 1]
            if live and row.boundKey == Rows.key(live) then return live, index end
        end
        row.more.onClick = function()
            local live = liveItem()
            if live and not live.kind and not live.is_up and not actions.rowState(live) then actions.more(live) end
        end
        if not status or retry then
            row.contents.onClick = function()
                local live, index = liveItem()
                if live and (not live.kind or live.status == "failed") then actions.click(live, index) end
            end
        else
            row.contents.setOnClickListener(nil)
        end
        row.contents.setClickable(not status or retry)
        row.contents.setFocusable(not status or retry)
        if not status and not item.is_up then
            row.contents.onLongClick = function()
                local live, index = liveItem()
                if not live or live.kind or live.is_up then return false end
                if actions.rowState(live) then actions.click(live, index) else actions.more(live) end
                return true
            end
        else
            row.contents.setOnLongClickListener(nil)
            row.contents.setLongClickable(false)
        end
    end

    luajava.newInstance("me.zhanghai.android.fastscroll.FastScrollerBuilder", recycler)
        .useMd2Style().setPadding(0, dp(8), dp(2), dp(8)).build()
    local layoutManager = LinearLayoutManager(activity, RecyclerView.VERTICAL, false)
    local adapter = PopupRecyclerAdapter(activity, PopupRecyclerAdapter.PopupCreator {
        getItemCount = function() return #rows end,
        getItemViewType = function(position)
            local item = rows[position + 1]
            return item and item.kind == "skeleton" and SKELETON or 0
        end,
        getPopupText = function(_, position)
            local item = rows[position + 1]
            return item and item.file_name and not item.is_up and utf8.sub(item.file_name, 1, 1) or ""
        end,
        onCreateViewHolder = function(_, viewType)
            local bindings = {}
            local holder = LuaCustRecyclerHolder(loadlayout(viewType == SKELETON and placeholder or layout, bindings))
            if viewType == SKELETON then
                bindings.placeholderIcon.setBackground(rounded(4))
                bindings.placeholderLabel.setBackground(rounded(5))
            end
            holder.Tag = bindings
            return holder
        end,
        onViewRecycled = function(holder)
            local row = holder.Tag
            if not row then return end
            releaseImage(row)
            if row.expanded ~= nil then row.disclosure.animate().cancel() end
            row.boundScope, row.boundKey, row.expanded = nil, nil, nil
        end,
        onBindViewHolder = bindRow,
    })
    recycler.setAdapter(adapter).setLayoutManager(layoutManager)

    function view.submit(value, switched)
        local tree, previous = value.mode == "tree", rows
        local hadScope = scope ~= nil
        if switched then
            scope = {}
            view.cancelReveal()
            cancelDirectoryMotion()
            direction = not tree and Path.direction(settledDirectory, value.directory) or nil
            if tree then settledDirectory = nil end
        end

        if not tree and direction and value.loading and not value.skeleton
            and previous[1] and previous[1].kind == nil then
            -- Keep the already drawn rows until the next directory is ready
            -- or needs a skeleton. These rows belong to the old directory.
            if not holdingDirectoryRows then recycler.setImportantForAccessibility(4) end
            holdingDirectoryRows = true
            return
        end
        local replaceScope = switched or holdingDirectoryRows
        if holdingDirectoryRows then
            holdingDirectoryRows = false
            recycler.setImportantForAccessibility(normalAccessibility)
        end

        rows = value.rows
        if value.skeleton then
            rows = {}
            for slot = 1, 3 do
                rows[slot] = {
                    kind = "skeleton", slot = slot, path = tree and value.root or value.directory,
                    depth = tree and 0 or nil,
                }
            end
        end
        setTreeMotion(tree and not replaceScope and previous[1] ~= nil and previous[1].kind ~= "skeleton"
            and #rows > 0 and canAnimate())
        if replaceScope then
            adapter.notifyDataSetChanged()
            if hadScope then layoutManager.scrollToPositionWithOffset(0, 0) end
        else
            Rows.dispatch(adapter, previous, rows)
        end

        if not tree and not value.loading then
            if value.status ~= "failed" then
                settledDirectory = value.directory
                if direction and #rows > 0 and canAnimate() then
                    recycler.setTranslationY(direction * dp(12))
                    recycler.setAlpha(0.72)
                    recycler.animate().translationY(0).alpha(1).setInterpolator(easing).setDuration(180).start()
                end
            end
            direction = nil
        end
    end

    function view.refresh(position)
        if holdingDirectoryRows then return end
        if position then
            adapter.notifyItemChanged(position)
        elseif #rows > 0 then
            adapter.notifyItemRangeChanged(0, #rows)
        end
    end

    function view.endTreeMotion()
        if treeMotion then treeAnimator.endAnimations() end
    end

    function view.delaySkeleton(callback)
        local runnable = luajava.createProxy("java.lang.Runnable", { run = callback })
        if recycler.postDelayed(runnable, SKELETON_DELAY_MS) then
            return function() recycler.removeCallbacks(runnable) end
        end
    end

    function view.cancelReveal()
        if not pendingReveal then return end
        local runnable = pendingReveal
        pendingReveal = nil
        recycler.removeCallbacks(runnable)
    end

    function view.reveal(index)
        view.cancelReveal()
        local key = Rows.key(rows[index])
        local runnable
        runnable = luajava.createProxy("java.lang.Runnable", { run = function()
            if pendingReveal ~= runnable then return end
            pendingReveal = nil
            if not actions.isCurrent() then return end
            -- A different branch can finish between Locate and the next layout.
            for position, row in ipairs(rows) do
                if Rows.key(row) == key then
                    layoutManager.scrollToPositionWithOffset(position - 1, 0)
                    return
                end
            end
        end })
        pendingReveal = runnable
        recycler.postOnAnimation(runnable)
    end

    function view.dispose()
        view.cancelReveal()
        setTreeMotion(false)
        cancelDirectoryMotion()
        if holdingDirectoryRows then recycler.setImportantForAccessibility(normalAccessibility) end
        scope, rows = nil, {}
        recycler.setAdapter(nil)
    end

    return view
end

return M
