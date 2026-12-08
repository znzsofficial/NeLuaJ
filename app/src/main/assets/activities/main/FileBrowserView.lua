---@diagnostic disable: undefined-global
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
local VISIBLE, INVISIBLE, GONE = 0, 4, 8
-- Give shallow branches more separation without taking more width at the deepest levels.
local TREE_INDENTS_DP = { 0, 12, 24, 28, 32 }
local M = {}

local function itemLayout(ripple, moreTint)
    return {
        LinearLayout, id = "row", layout_width = "match", layout_height = "wrap",
        gravity = "center_vertical",
        {
            LinearLayout, id = "contents", layout_width = "0dp", layout_height = "wrap", layout_weight = 1,
            minHeight = "48dp", gravity = "center_vertical", paddingStart = "12dp", paddingEnd = "4dp",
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
                textSize = "14sp", maxLines = 1, ellipsize = "middle", compoundDrawablePadding = "8dp",
            },
        },
        {
            AppCompatImageView, id = "more", styleAttr = "?attr/actionOverflowButtonStyle",
            iconTint = moreTint,
            layout_width = "48dp", layout_height = "48dp", clickable = true, focusable = true,
        },
    }
end

function M.attach(recycler, actions)
    local rows, view = {}, {}
    local S, colors, dp = res.string, this.themeUtil, this.dpToPx
    local ink, muted = colors.getColorOnSurface(), colors.getColorOnSurfaceVariant()
    local moreTint = ColorUtils.blendARGB(muted, colors.getColorOutline(), 0.5)
    local attributes = activity.obtainStyledAttributes({ android.R.attr.selectableItemBackground })
    local layout = itemLayout(attributes.getResourceId(0, 0), moreTint)
    attributes.recycle()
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
        if row.coil_disposable then row.coil_disposable.dispose() end
        row.coil_disposable, row.bind_token = nil, nil
    end

    local function setRowIcon(row, item)
        local function setIcon(icon)
            row.name.setCompoundDrawablesRelative(icon, nil, nil, nil)
        end
        if item.img ~= "Project" then setIcon(iconOf(item.img)); return end
        setIcon(iconOf("android_studio", secondary))
        local token = {}
        row.bind_token = token
        row.coil_disposable = imageLoader.enqueue(ImageRequestBuilder(activity)
            .data(item.path .. "/icon.png")
            .target(LuaTarget(this, LuaTarget.Listener {
                onStart = function() end,
                onError = function() end,
                onSuccess = function(drawable)
                    if row.bind_token ~= token then return end
                    drawable.setBounds(0, 0, iconSize, iconSize)
                    setIcon(drawable)
                end,
            })).build())
    end

    local function bindRow(holder, position)
        local row, item = holder.Tag, rows[position + 1]
        releaseImage(row)
        if not item then return end
        local tree, status = item.depth ~= nil, item.kind == "status"
        local selecting, checked, active = actions.rowState(item)
        local highlighted = checked or active
        local branch = tree and item.isDirectory and not status
        local retry = status and item.status == "failed"
        local indent = TREE_INDENTS_DP[math.min((item.depth or 0) + 1, #TREE_INDENTS_DP)]
        local inset = dp(12 + indent)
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
            local label = item.status == "loading" and S.home_loading
                or retry and (S.editor_folder_failed .. " " .. S.retry) or S.editor_folder_empty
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
        if branch then
            row.disclosure.setImageDrawable(res.drawable(item.expanded and "s_down" or "ic_chevron_right", muted))
        end

        local function isCurrent()
            return rows[position + 1] == item and actions.isCurrent()
        end
        local function showMore()
            if not status and not item.is_up and isCurrent() then actions.more(item) end
        end
        row.more.onClick = showMore
        if not status or retry then
            row.contents.onClick = function() if isCurrent() then actions.click(item, position) end end
        else
            row.contents.setOnClickListener(nil)
        end
        row.contents.setClickable(not status or retry)
        row.contents.setFocusable(not status or retry)
        if not status and not item.is_up then
            row.contents.onLongClick = function()
                if not isCurrent() then return false end
                if selecting then actions.click(item, position) else showMore() end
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
        getItemViewType = function() return 0 end,
        getPopupText = function(_, position)
            local item = rows[position + 1]
            return item and item.file_name and not item.is_up and utf8.sub(item.file_name, 1, 1) or ""
        end,
        onCreateViewHolder = function()
            local bindings = {}
            local holder = LuaCustRecyclerHolder(loadlayout(layout, bindings))
            holder.Tag = bindings
            return holder
        end,
        onViewRecycled = function(holder) if holder.Tag then releaseImage(holder.Tag) end end,
        onBindViewHolder = bindRow,
    })
    recycler.setAdapter(adapter).setLayoutManager(layoutManager)

    function view.replace(nextRows)
        rows = nextRows
        adapter.notifyDataSetChanged()
    end

    function view.refresh(position)
        if position then adapter.notifyItemChanged(position) else adapter.notifyDataSetChanged() end
    end

    function view.reveal(index)
        layoutManager.scrollToPositionWithOffset(index - 1, 0)
    end

    return view
end

return M
