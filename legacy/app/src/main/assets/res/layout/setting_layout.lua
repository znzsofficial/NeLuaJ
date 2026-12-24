import "android.widget.*"
import "android.widget.ScrollView"
import "androidx.appcompat.widget.AppCompatImageView"
import "com.google.android.material.textview.MaterialTextView"
import "com.google.android.material.divider.MaterialDivider"
import "com.google.android.material.card.MaterialCardView"
import "com.google.android.material.materialswitch.MaterialSwitch"
local View = luajava.bindClass "android.view.View"
local themeUtil = this.themeUtil
local primaryColor = themeUtil.getColorPrimary()
local onSurfaceColor = themeUtil.getColorOnSurface()
local onSurfaceVarColor = themeUtil.getColorOnSurfaceVariant()
local surfaceColor = themeUtil.getColorSurface()
local surfaceContainerColor = themeUtil.getColorSurfaceContainer()
local rippleAttrs = activity.obtainStyledAttributes({ android.R.attr.selectableItemBackground })
local rippleRes = rippleAttrs.getResourceId(0, 0)
rippleAttrs.recycle()

local function tintedIcon(name)
    local d = nil
    pcall(function()
        d = res.drawable(name, primaryColor)
    end)
    if d == nil then
        pcall(function() d = res.drawable(name, onSurfaceVarColor) end)
    end
    return d
end

local function leadingIcon(iconName)
    if not iconName then return nil end
    return {
        AppCompatImageView,
        layout_width = "24dp",
        layout_height = "24dp",
        layout_marginRight = "16dp",
        src = tintedIcon(iconName),
    }
end

-- MD3 分组标题
local sectionTitle = function(text, iconName)
    local row = {
        LinearLayout,
        layout_width = "match",
        layout_height = "wrap",
        gravity = "center_vertical",
        paddingLeft = "24dp",
        paddingRight = "24dp",
        paddingBottom = "12dp",
        paddingTop = "24dp",
    }
    if iconName then
        row[#row + 1] = {
            AppCompatImageView,
            layout_width = "18dp",
            layout_height = "18dp",
            layout_marginRight = "8dp",
            src = tintedIcon(iconName),
        }
    end
    row[#row + 1] = {
        MaterialTextView,
        text = text,
        textSize = "14sp",
        textStyle = "bold",
        letterSpacing = 0.02,
        textColor = primaryColor,
    }
    return row
end

-- MD3 颜色项：tag = SharedData 键；title 可选（默认显示 tag）
local colorItem = function(tag, title, subtitle, iconName)
    local row = {
        LinearLayout,
        layout_width = "match",
        layout_height = "wrap",
        tag = tag,
        minimumHeight = "64dp",
        id = tag .. "Item",
        clickable = true,
        focusable = true,
        backgroundResource = rippleRes,
        gravity = "center_vertical",
        paddingLeft = "16dp",
        paddingRight = "16dp",
        paddingTop = "12dp",
        paddingBottom = "12dp",
    }
    local lead = leadingIcon(iconName)
    if lead then row[#row + 1] = lead end
    row[#row + 1] = {
        LinearLayout,
        orientation = "vertical",
        layout_width = "0dp",
        layout_weight = 1,
        layout_height = "wrap",
        {
            MaterialTextView,
            textSize = "16sp",
            id = tag .. "ColorTitle",
            text = title or tag,
            textColor = onSurfaceColor,
        },
        {
            MaterialTextView,
            textSize = "13sp",
            text = subtitle or "",
            layout_marginTop = "4dp",
            textColor = onSurfaceVarColor,
            Visibility = subtitle and 0 or 8,
        },
    }
    row[#row + 1] = {
        View,
        id = tag .. "Circle",
        layout_width = "32dp",
        layout_height = "32dp",
        layout_marginLeft = "12dp",
    }
    return row
end

-- MD3 设置项（纯文字，带副标题）
local settingItem = function(id, title, subtitle, iconName)
    local row = {
        LinearLayout,
        layout_width = "match",
        layout_height = "wrap",
        id = id,
        minimumHeight = "64dp",
        clickable = true,
        focusable = true,
        backgroundResource = rippleRes,
        gravity = "center_vertical",
        paddingLeft = "16dp",
        paddingRight = "16dp",
        paddingTop = "14dp",
        paddingBottom = "14dp",
    }
    local lead = leadingIcon(iconName)
    if lead then row[#row + 1] = lead end
    row[#row + 1] = {
        LinearLayout,
        orientation = "vertical",
        layout_width = "0dp",
        layout_weight = 1,
        layout_height = "wrap",
        {
            MaterialTextView,
            textSize = "16sp",
            text = title,
            textColor = onSurfaceColor,
        },
        {
            MaterialTextView,
            textSize = "13sp",
            text = subtitle or "",
            id = id .. "Desc",
            layout_marginTop = "4dp",
            textColor = onSurfaceVarColor,
            Visibility = subtitle and 0 or 8,
        },
    }
    return row
end

-- MD3 开关设置项
local switchItem = function(id, title, subtitle, iconName)
    local row = {
        LinearLayout,
        layout_width = "match",
        layout_height = "wrap",
        id = id,
        contentDescription = title .. (subtitle and (". " .. subtitle) or ""),
        minimumHeight = "48dp",
        clickable = true,
        focusable = true,
        backgroundResource = rippleRes,
        gravity = "center_vertical",
        paddingLeft = "16dp",
        paddingRight = "16dp",
        paddingTop = "12dp",
        paddingBottom = "12dp",
    }
    local lead = leadingIcon(iconName)
    if lead then row[#row + 1] = lead end
    row[#row + 1] = {
        LinearLayout,
        orientation = "vertical",
        layout_width = "0dp",
        layout_weight = 1,
        layout_height = "wrap",
        {
            MaterialTextView,
            textSize = "16sp",
            text = title,
            textColor = onSurfaceColor,
        },
        {
            MaterialTextView,
            textSize = "13sp",
            text = subtitle or "",
            layout_marginTop = "4dp",
            textColor = onSurfaceVarColor,
            Visibility = subtitle and 0 or 8,
        },
    }
    row[#row + 1] = {
        MaterialSwitch,
        id = id .. "Switch",
        layout_marginLeft = "12dp",
        clickable = false,
        focusable = false,
    }
    return row
end

local divider = function(inset)
    return {
        MaterialDivider,
        layout_marginLeft = inset or "56dp",
        layout_marginRight = "16dp",
        layout_marginTop = "4dp",
        layout_marginBottom = "4dp",
    }
end

local card = function(...)
    return {
        MaterialCardView,
        layout_width = "match",
        layout_height = "wrap",
        layout_marginLeft = "20dp",
        layout_marginRight = "20dp",
        radius = "16dp",
        CardElevation = 0,
        strokeWidth = 0,
        CardBackgroundColor = surfaceContainerColor,
        {
            LinearLayout,
            orientation = "vertical",
            layout_width = "match",
            layout_height = "wrap",
            ...
        }
    }
end

local themeItem = function()
    return {
        LinearLayout,
        layout_width = "match",
        layout_height = "wrap",
        id = "ThemeColorItem",
        clickable = true,
        focusable = true,
        backgroundResource = rippleRes,
        gravity = "center_vertical",
        paddingLeft = "16dp",
        paddingRight = "16dp",
        paddingTop = "14dp",
        paddingBottom = "14dp",
        {
            AppCompatImageView,
            layout_width = "24dp",
            layout_height = "24dp",
            layout_marginRight = "16dp",
            src = tintedIcon("dashboard"),
        },
        {
            LinearLayout,
            orientation = "vertical",
            layout_width = "0dp",
            layout_weight = 1,
            {
                MaterialTextView,
                textSize = "16sp",
                text = res.string.theme_color,
                textColor = onSurfaceColor,
            },
            {
                MaterialTextView,
                textSize = "13sp",
                id = "ThemeColorDesc",
                layout_marginTop = "4dp",
                text = res.string.theme_color_follow_system,
                textColor = onSurfaceVarColor,
            },
        },
        {
            View,
            id = "ThemeColorCircle",
            layout_width = "32dp",
            layout_height = "32dp",
            layout_marginLeft = "12dp",
        },
    }
end

return {
    ScrollView,
    id = "SettingsScroll",
    layout_width = "match",
    layout_height = "match",
    fillViewport = true,
    backgroundColor = surfaceColor,
    {
        LinearLayout,
        orientation = "vertical",
        layout_width = "match",
        layout_height = "wrap",
        paddingBottom = "32dp",

        {
            MaterialTextView,
            text = res.string.home_tab_settings,
            textSize = "28sp",
            textColor = onSurfaceColor,
            layout_width = "match",
            layout_height = "wrap",
            paddingLeft = "20dp",
            paddingRight = "20dp",
            paddingTop = "16dp",
            paddingBottom = "4dp",
        },

        -- ── 外观 ──
        sectionTitle(res.string.appearance, "dashboard"),
        card(
            themeItem(),
            divider(),
            switchItem("TabletModeItem", res.string.tablet_mode, res.string.tablet_mode_desc, "layout_helper")
        ),

        -- ── 编辑器 ──
        sectionTitle(res.string.editor, "code"),
        card(
            settingItem("FunctionBarItem", res.string.function_bar, res.string.function_bar_desc, "dashboard"),
            divider(),
            settingItem("SymbolBarItem", res.string.symbol_bar, res.string.symbol_bar_desc, "format"),
            divider(),
            switchItem("SymbolBarTwoRowsItem", res.string.symbol_bar_two_rows, res.string.symbol_bar_two_rows_desc, "format"),
            divider(),
            settingItem("SymbolBarTextSizeItem", res.string.symbol_bar_text_size, res.string.symbol_bar_text_size_desc, "format"),
            divider(),
            settingItem("FunctionTabTextSizeItem", res.string.function_tab_text_size, res.string.function_tab_text_size_desc, "format"),
            divider(),
            switchItem("EditorMagnifierItem", res.string.editor_magnifier, res.string.editor_magnifier_desc, "search"),
            divider(),
            switchItem("EditorWordWrapItem", res.string.editor_word_wrap, res.string.editor_word_wrap_desc, "format"),
            divider(),
            switchItem("EditorWhitespaceItem", res.string.editor_show_whitespace, res.string.editor_show_whitespace_desc, "format"),
            divider(),
            switchItem("EditorActionModeCommentItem", res.string.editor_actionmode_comment, res.string.editor_actionmode_comment_desc, "format"),
            divider(),
            settingItem("EditorTabSpacesItem", res.string.editor_tab_spaces, res.string.editor_tab_spaces_desc, "format"),
            divider(),
            switchItem("CodeMinimapItem", res.string.code_minimap, res.string.code_minimap_desc, "article"),
            divider(),
            settingItem("MinimapCodeAlphaItem", res.string.minimap_code_alpha, res.string.minimap_code_alpha_desc, "article")
        ),

        sectionTitle(res.string.sora_editor, "code"),
        card(
            switchItem("SoraLineNumbersItem", res.string.sora_line_numbers, res.string.sora_line_numbers_desc),
            divider("16dp"),
            switchItem("SoraCurrentLineItem", res.string.sora_current_line, res.string.sora_current_line_desc),
            divider("16dp"),
            switchItem("SoraIndentGuidesItem", res.string.sora_indent_guides),
            divider("16dp"),
            switchItem("SoraBracketsItem", res.string.sora_brackets),
            divider("16dp"),
            switchItem("SoraUseTabsItem", res.string.sora_use_tabs, res.string.sora_use_tabs_desc),
            divider("16dp"),
            settingItem("SoraLineSpacingItem", res.string.sora_line_spacing, ""),
            divider("16dp"),
            settingItem("SoraCursorWidthItem", res.string.sora_cursor_width, ""),
            divider("16dp"),
            settingItem("SoraBlinkPeriodItem", res.string.sora_blink_period, ""),
            divider("16dp"),
            settingItem("SoraCompletionDelayItem", res.string.sora_completion_delay, ""),
            divider("16dp"),
            settingItem("SoraAdviceItem", res.string.sora_advice, ""),
            divider("16dp"),
            switchItem("SoraCursorAnimationItem", res.string.sora_cursor_animation, res.string.sora_cursor_animation_desc),
            divider("16dp"),
            switchItem("SoraScalableItem", res.string.sora_scalable),
            divider("16dp"),
            switchItem("SoraScrollFlingItem", res.string.sora_scroll_fling),
            divider("16dp"),
            switchItem("SoraOverScrollItem", res.string.sora_over_scroll)
        ),

        -- ── 调试 ──
        sectionTitle(res.string.debug, "bug_report"),
        card(
            settingItem("RunKeyModeItem", res.string.run_key_mode, res.string.run_key_mode_desc, "play"),
            divider(),
            settingItem("RunWindowModeItem", res.string.run_window_mode, res.string.run_window_mode_desc, "dashboard"),
            divider(),
            settingItem("CustomApp", res.string.debug_app, res.string.settings_debug_app_summary, "android_studio")
        ),

        sectionTitle(res.string.editor_highlight_color, "format"),
        card(
            colorItem("BaseWord", res.string.hl_baseword, nil, "code"),
            divider(),
            colorItem("KeyWord", res.string.hl_keyword, nil, "code"),
            divider(),
            colorItem("String", res.string.hl_string, nil, "article"),
            divider(),
            colorItem("UserWord", res.string.hl_userword, nil, "code"),
            divider(),
            colorItem("Comment", res.string.hl_comment, nil, "format"),
            divider(),
            colorItem("Global", res.string.hl_global, nil, "code"),
            divider(),
            colorItem("Local", res.string.hl_local, nil, "code"),
            divider(),
            colorItem("Upval", res.string.hl_upval, nil, "code"),
            divider(),
            colorItem("SoraNumber", res.string.hl_sora_number, nil, "code"),
            divider(),
            colorItem("SoraFunction", res.string.hl_sora_function, nil, "code"),
            divider(),
            colorItem("SoraOperator", res.string.hl_sora_operator, nil, "code"),
            divider(),
            colorItem("SoraReference", res.string.hl_sora_reference, nil, "code"),
            divider(),
            switchItem("EditorCustomCaretItem", res.string.editor_custom_caret, res.string.editor_custom_caret_desc, "format"),
            {
                MaterialDivider,
                id = "Caret_LightDivider",
                layout_marginLeft = "56dp",
                layout_marginRight = "16dp",
                layout_marginTop = "4dp",
                layout_marginBottom = "4dp",
            },
            colorItem("Caret_Light", res.string.caret_color_light, nil, "format"),
            {
                MaterialDivider,
                id = "Caret_DarkDivider",
                layout_marginLeft = "56dp",
                layout_marginRight = "16dp",
                layout_marginTop = "4dp",
                layout_marginBottom = "4dp",
            },
            colorItem("Caret_Dark", res.string.caret_color_dark, nil, "format"),
            divider(),
            colorItem("MinimapMask", res.string.minimap_mask_desc, nil, "article"),
            divider(),
            colorItem("MinimapBg", res.string.minimap_bg_desc, nil, "article")
        ),

        -- ── 关于 ──
        sectionTitle(res.string.about, "info"),
        card(
            settingItem("AboutItem", "NeLuaJ+", this.getVersionName("unknown"), "info"),
            divider(),
            settingItem("CopyrightItem", res.string.copyright_title, res.string.copyright, "menu_book")
        ),
    },
}
