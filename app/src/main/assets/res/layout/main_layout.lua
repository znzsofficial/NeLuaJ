import "com.androlua.EnhancedLuaEditor";
import "com.androlua.LuaCodeMinimapView";
import "android.widget.LinearLayout";
import "android.widget.FrameLayout";
import "android.widget.HorizontalScrollView";
import "androidx.appcompat.widget.AppCompatImageView"
import "androidx.appcompat.widget.AppCompatEditText"
import "androidx.coordinatorlayout.widget.CoordinatorLayout";
import "androidx.drawerlayout.widget.DrawerLayout";
import "androidx.recyclerview.widget.RecyclerView";
import "androidx.swiperefreshlayout.widget.SwipeRefreshLayout";
import "com.google.android.material.appbar.AppBarLayout"
import "com.google.android.material.appbar.MaterialToolbar"
import "com.google.android.material.divider.MaterialDivider";
import "com.google.android.material.tabs.TabLayout"
import "com.google.android.material.textview.MaterialTextView"
import "com.google.android.material.button.MaterialButton"
--import "vinx.material.textfield.MaterialTextField"

local UI = require "mods.ui.Components"
local ColorUtil = this.themeUtil

local attributes = activity.obtainStyledAttributes({ android.R.attr.selectableItemBackgroundBorderless })
local rippleRes = attributes.getResourceId(0, 0)
attributes.recycle()

local ColorBackground = ColorUtil.getColorBackground()
local ColorPrimary = ColorUtil.getColorPrimary()
local ColorOnSurfaceVar = ColorUtil.getColorOnSurfaceVariant()
local ColorOnSurface = ColorUtil.getColorOnSurface()
local ColorPrimaryContainer = ColorUtil.getColorPrimaryContainer()
local ColorOnPrimaryContainer = ColorUtil.getColorOnPrimaryContainer()

local function iconButton(id, drawableName, tint, desc)
  return {
    AppCompatImageView,
    id = id,
    layout_width = "48dp",
    layout_height = "48dp",
    padding = "12dp",
    src = res.drawable(drawableName, tint),
    BackgroundResource = rippleRes,
    clickable = true,
    focusable = true,
    contentDescription = desc,
    tooltipText = desc,
  }
end

local function moreButton(id, desc)
  return {
    AppCompatImageView,
    id = id,
    styleAttr = "?attr/actionOverflowButtonStyle",
    layout_width = "48dp",
    layout_height = "48dp",
    clickable = true,
    focusable = true,
    contentDescription = desc,
    tooltipText = desc,
  }
end

-- DrawerLayout keeps its own direct child while TabletMode moves the file pane.
local function fileDrawer(content)
  content.layout_width = "match"
  return {
    FrameLayout, id = "file_drawer_host", layout_gravity = "start",
    layout_width = "280dp", layout_height = "match", backgroundColor = ColorBackground,
    content,
  }
end

return {
  CoordinatorLayout;
  layout_height = "match";
  layout_width = "match";
  id = "coordinatorLayout";
  {
    LinearLayout;
    gravity = "center";
    layout_height = "fill";
    layout_width = "fill";
    orientation = "vertical";
    {
      AppBarLayout;
      layout_height = "wrap";
      layout_width = "match";
      id = "appBar",
      {
        MaterialToolbar;
        layout_height = "64dp";
        layout_width = "match";
        BackgroundColor = ColorBackground,
        id = "mToolBar";
      };
      {
        LinearLayout,
        id = "mSearch",
        layout_width = "match",
        layout_height = "wrap",
        orientation = "vertical",
        visibility = 8,
        paddingStart = "12dp",
        paddingEnd = "4dp",
        backgroundColor = ColorUtil.getColorSurfaceContainerLow(),
        {
          LinearLayout,
          id = "search_query_row",
          layout_width = "match",
          layout_height = "wrap",
          gravity = "end|center_vertical",
          {
            LinearLayout,
            id = "search_query_entry",
            layout_width = "0dp",
            layout_height = "wrap",
            layout_weight = 1,
            gravity = "center_vertical",
            {
              AppCompatEditText,
              id = "mSearchEdit",
              layout_width = "0dp",
              layout_height = "wrap",
              layout_weight = 1,
              minHeight = "48dp",
              background = 0,
              singleLine = true,
              textSize = "15sp",
              hint = res.string.search_hint,
              imeOptions = "actionSearch",
            },
            {
              MaterialTextView,
              id = "search_count",
              layout_width = "wrap",
              layout_height = "wrap",
              layout_marginStart = "4dp",
              maxWidth = "64dp",
              singleLine = true,
              ellipsize = "end",
              textSize = "12sp",
              text = "0/0",
              textColor = ColorOnSurfaceVar,
            },
          },
          {
            LinearLayout,
            layout_width = "wrap",
            layout_height = "wrap",
            iconButton("search_up", "s_up", ColorOnSurface, res.string.editor_search_previous),
            iconButton("search_down", "s_down", ColorOnSurface, res.string.editor_search_next),
            moreButton("search_options", res.string.editor_search_options),
            iconButton("search_close", "close", ColorOnSurface, res.string.editor_search_close),
          },
        },
        {
          LinearLayout,
          id = "search_replace_row",
          layout_width = "match",
          layout_height = "wrap",
          gravity = "end|center_vertical",
          visibility = 8,
          {
            AppCompatEditText,
            id = "mReplaceEdit",
            layout_width = "0dp",
            layout_height = "wrap",
            layout_weight = 1,
            minHeight = "48dp",
            background = 0,
            singleLine = true,
            textSize = "15sp",
            hint = res.string.replace_hint,
          },
          {
            LinearLayout,
            layout_width = "wrap",
            layout_height = "wrap",
            {
              MaterialButton,
              id = "search_replace_one",
              styleAttr = "?attr/borderlessButtonStyle",
              layout_width = "wrap",
              layout_height = "wrap",
              minHeight = "48dp",
              text = res.string.replace,
              allCaps = false,
            },
            {
              MaterialButton,
              id = "search_replace_all",
              styleAttr = "?attr/borderlessButtonStyle",
              layout_width = "wrap",
              layout_height = "wrap",
              minHeight = "48dp",
              text = res.string.replace_all,
              allCaps = false,
            },
          },
        },
      },
      {
        LinearLayout,
        id = "editorFunctionRow",
        layout_width = "match",
        layout_height = "wrap",
        gravity = "center_vertical",
        {
          MaterialButton,
          id = "editorLayoutAction",
          styleAttr = "?attr/materialButtonTonalStyle",
          layout_width = "wrap",
          layout_height = "wrap",
          layout_marginStart = "8dp",
          layout_marginEnd = "4dp",
          minHeight = "48dp",
          maxWidth = "144dp",
          allCaps = false,
          text = res.string.layout_helper,
          tooltipText = res.string.layout_helper,
          visibility = 8,
        },
        {
          HorizontalScrollView,
          horizontalScrollBarEnabled = false,
          layout_width = "0dp",
          layout_height = "wrap",
          layout_weight = 1,
          {
            LinearLayout,
            layout_width = "wrap",
            id = "mFunctionTab",
          },
        },
      },
      {
        LinearLayout,
        id = "editorTabRow",
        layout_width = "match",
        layout_height = "wrap",
        gravity = "center_vertical",
        visibility = 8,
        {
          TabLayout,
          id = "mTab",
          layout_height = "48dp",
          layout_width = "0dp",
          layout_weight = 1,
          TabMode = 0,
          BackgroundColor = ColorBackground,
          Elevation = "0dp",
        },
        {
          MaterialTextView,
          id = "editor_save_state",
          layout_width = "wrap",
          layout_height = "wrap",
          layout_marginStart = "4dp",
          layout_marginEnd = "12dp",
          maxWidth = "104dp",
          maxLines = 2,
          ellipsize = "end",
          textSize = "12sp",
          visibility = 8,
        },
      },
      {
        MaterialDivider,
        layout_width = "fill",
        layout_height = "1dp";
      },
    };
    {
      DrawerLayout;
      id = "drawer";
      layout_height = "0dp";
      layout_weight = 1;
      layout_width = "match_parent";
      {
        -- Main editor; an expanded window can attach the file pane at the start.
        LinearLayout;
        layout_height = "fill";
        layout_width = "fill";
        orientation = "horizontal";
        id = "workspace";
        {
          LinearLayout;
          gravity = "center";
          layout_height = "fill";
          layout_width = "0dp";
          layout_weight = 1;
          orientation = "vertical";
          id = "editor_content";
          {
            HorizontalScrollView,
            horizontalScrollBarEnabled = false,
            layout_width = "match",
            visibility = 8,
            id = "select_hint_scroll",
            {
              LinearLayout,
              layout_width = "match",
              id = "select_hint_bar",
            },
          },
          {
            LinearLayout,
            layout_width = "match",
            layout_height = "0dp",
            layout_weight = 1,
            {
              FrameLayout,
              layout_width = "0dp",
              layout_height = "match",
              layout_weight = 1,
              {
                EnhancedLuaEditor;
                layout_height = "fill";
                layout_width = "fill";
                id = "mLuaEditor";
              };
              {
                LinearLayout;
                id = "editor_empty_state";
                layout_width = "match";
                layout_height = "match";
                orientation = "vertical";
                gravity = "center";
                backgroundColor = ColorBackground;
                padding = "24dp";
                {
                  MaterialTextView,
                  id = "editor_empty_title";
                  layout_width = "wrap",
                  layout_height = "wrap",
                  text = res.string.no_file,
                  textSize = "18sp",
                  textColor = ColorOnSurface,
                  gravity = "center",
                };
                {
                  MaterialTextView,
                  id = "editor_empty_hint";
                  layout_width = "wrap",
                  layout_height = "wrap",
                  text = res.string.no_file_hint,
                  textSize = "14sp",
                  textColor = ColorOnSurfaceVar,
                  gravity = "center",
                  layout_marginTop = "8dp",
                  layout_marginBottom = "16dp",
                };
                {
                  MaterialButton,
                  id = "open_drawer_btn";
                  layout_width = "wrap";
                  layout_height = "wrap";
                  text = res.string.open_file_drawer,
                };
              };
            };
            {
              MaterialDivider,
              layout_width = "1dp",
              layout_height = "fill",
              id = "minimap_divider",
              visibility = 8,
            },
            {
              LuaCodeMinimapView,
              layout_width = "52dp",
              layout_height = "fill",
              id = "mCodeMinimap",
              visibility = 8,
            };
          };

          {
            MaterialDivider,
            layout_width = "fill",
            layout_height = "1dp";
          },
          {
            LinearLayout,
            visibility = 8,
            backgroundColor = ColorUtil.getColorSurface(),
            layout_width = "match",
            layout_height = "wrap",
            {
              MaterialTextView,
              id = "error_Text",
              layout_width = "match",
              layout_height = "wrap",
            }
          },
          {
            HorizontalScrollView,
            horizontalScrollBarEnabled = false,
            layout_width = "match",
            backgroundColor = ColorBackground,
            {
              LinearLayout,
              layout_width = "match",
              id = "ps_bar",
            },
          },
        };
      };

      fileDrawer {
        LinearLayout;
        backgroundColor = ColorBackground;
        orientation = "horizontal";
        layout_height = "match";
        id = "head";
        {
          LinearLayout;
          orientation = "vertical";
          layout_width = "0dp";
          layout_height = "match";
          layout_weight = 1;
          {
            LinearLayout,
            id = "fileNormalBar",
            orientation = "horizontal",
            layout_width = "match",
            layout_height = "wrap",
            minHeight = "48dp",
            gravity = "center_vertical",
            paddingStart = "12dp",
            paddingEnd = "4dp",
            {
              MaterialTextView,
              id = "filePaneTitle",
              layout_width = "0dp",
              layout_height = "wrap",
              layout_weight = 1,
              layout_marginTop = "4dp",
              layout_marginBottom = "4dp",
              layout_marginEnd = "8dp",
              maxLines = 2,
              ellipsize = "end",
              textSize = "14sp",
              textStyle = "bold",
              textColor = ColorOnSurface,
            },
            iconButton("btnFileNew", "add", ColorPrimary, res.string.add),
            UI.iconButton {
              id = "btnFileLocate",
              icon = res.drawable("ic_locate_file"),
              description = res.string.editor_reveal_file,
              props = {
                layout_width = "48dp",
                layout_height = "48dp",
                visibility = 8,
              },
            },
            moreButton("btnFileMore", res.string.editor_file_options),
          },
          {
            LinearLayout,
            id = "fileSelectBar",
            orientation = "horizontal",
            layout_width = "match",
            layout_height = "wrap",
            minHeight = "48dp",
            gravity = "center_vertical",
            paddingLeft = "2dp",
            paddingRight = "2dp",
            BackgroundColor = ColorPrimaryContainer,
            visibility = 8, -- GONE
            iconButton("btnFileCancelSel", "close", ColorOnPrimaryContainer, res.string.media_cancel_select),
            {
              MaterialTextView,
              id = "fileSelectionCount",
              layout_width = "0dp",
              layout_height = "wrap",
              layout_weight = 1,
              maxLines = 2,
              ellipsize = "end",
              textColor = ColorOnPrimaryContainer,
              textSize = "14sp",
            },
            iconButton("btnFileSelectAll", "ic_select_all", ColorOnPrimaryContainer, res.string.media_select_all),
            moreButton("btnFileSelectionMore", res.string.more),
          },
          {
            LinearLayout,
            id = "fileListStatusBar",
            layout_width = "match",
            layout_height = "wrap",
            paddingStart = "12dp",
            paddingEnd = "8dp",
            gravity = "center_vertical",
            visibility = 8,
            {
              MaterialTextView,
              id = "fileListStatus",
              layout_width = "0dp",
              layout_height = "wrap",
              layout_weight = 1,
              textSize = "14sp",
              textColor = ColorOnSurfaceVar,
            },
            {
              MaterialButton,
              id = "fileListRetry",
              styleAttr = "?attr/borderlessButtonStyle",
              layout_width = "wrap",
              layout_height = "wrap",
              minHeight = "48dp",
              text = res.string.retry,
              allCaps = false,
              visibility = 8,
            },
          },
          {
            SwipeRefreshLayout;
            layout_width = "match_parent";
            layout_height = "0dp";
            layout_weight = 1;
            id = "swipeRefresh";
            ProgressBackgroundColorSchemeColor = ColorBackground,
            ColorSchemeColors = { ColorUtil.getColorPrimary() },
            {
              RecyclerView,
              layout_width = "match_parent",
              layout_height = "match_parent",
              id = "mRecycler",
            },
          };
          {
            LinearLayout,
            id = "filetab",
            orientation = "vertical",
            layout_width = "match",
            layout_height = "wrap",
            paddingStart = "12dp",
            paddingEnd = "12dp",
            visibility = 8,
            {
              MaterialDivider,
              layout_width = "match",
              layout_height = "1dp",
              dividerColor = ColorUtil.getColorOutlineVariant(),
            },
            {
              LinearLayout,
              orientation = "horizontal",
              layout_width = "match",
              layout_height = "wrap",
              minHeight = "48dp",
              gravity = "center_vertical",
              UI.button {
                id = "btnFileAncestors",
                text = "…",
                variant = "text",
                props = {
                  layout_width = "48dp",
                  paddingStart = "4dp",
                  paddingEnd = "4dp",
                  singleLine = true,
                  textSize = "18sp",
                  contentDescription = res.string.editor_path_ancestors,
                  tooltipText = res.string.editor_path_ancestors,
                  visibility = 8,
                },
              },
              UI.button {
                id = "btnFileParent",
                variant = "text",
                props = {
                  maxWidth = "72dp",
                  paddingStart = "4dp",
                  paddingEnd = "4dp",
                  singleLine = true,
                  ellipsize = "end",
                  visibility = 8,
                },
              },
              {
                AppCompatImageView,
                id = "fileBreadcrumbSeparator",
                layout_width = "12dp",
                layout_height = "16dp",
                layout_marginEnd = "4dp",
                src = res.drawable("ic_chevron_right", ColorOnSurfaceVar),
                importantForAccessibility = 2,
                visibility = 8,
              },
              {
                MaterialTextView,
                id = "fileCurrentDirectory",
                layout_width = "0dp",
                layout_height = "wrap",
                layout_weight = 1,
                layout_marginTop = "4dp",
                layout_marginBottom = "4dp",
                maxLines = 2,
                ellipsize = "end",
                textSize = "14sp",
                textStyle = "bold",
                textColor = ColorOnSurface,
              },
            },
          },
        };
        {
          MaterialDivider,
          id = "side_divider",
          layout_width = "1dp",
          layout_height = "fill",
          visibility = 8,
        };
      }
    };
  };
}
