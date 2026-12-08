bindClass = luajava.bindClass;
this.dynamicColor()

ColorUtil = luajava.newInstance("github.daisukiKaffuChino.utils.LuaThemeUtil",activity)
MDC_R = bindClass "com.google.android.material.R"
Compat_R = bindClass "androidx.appcompat.R"

ColorPrimary = ColorUtil.getColorPrimary() --这个 loadlayout 和 mods 都要用，所以直接全局la

local MotionEvent = bindClass "android.view.MotionEvent"
local ViewConfiguration = bindClass "android.view.ViewConfiguration"
local System = bindClass "java.lang.System"
local MaterialAlertDialogBuilder = bindClass "com.google.android.material.dialog.MaterialAlertDialogBuilder"
old_res = res
local Copy = require "activities.layouthelper.LayoutHelperStrings"
local TypedValue = bindClass("android.util.TypedValue")
local ProgressBarDialog = require "mods.functions.ProgressBarDialog"
LayoutHelperActivity = {
  data = { current_view = "", current_layout_table = "" },
}

activity.setTitle(old_res.string.layout_helper)
.getSupportActionBar()
.setDisplayShowHomeEnabled(true)
.setDisplayHomeAsUpEnabled(true)

LayoutHelperActivity.data.this_file,LayoutHelperActivity.data.this_project_lua_dir = ...
package.path=package.path..";"..LayoutHelperActivity.data.this_project_lua_dir.."/?.lua;"
local load_dialog = ProgressBarDialog()

this.delay(1,function()

  try

    LayoutHelperActivity.mods = require "activities.layouthelper.LayoutHelperActivity$1"
    LayoutHelperActivity.method = require "activities.layouthelper.LayoutHelperActivity$2"
    LayoutHelperActivity.event = require "activities.layouthelper.LayoutHelperActivity$3"
    res = require "activities.layouthelper.LayoutHelperActivity$res"
    local loadLegacyLayout = require "activities.layouthelper.LayoutHelperActivity$legacyloadlayout"

    local file_content = loadfile(LayoutHelperActivity.data.this_file)()
    activity.setContentView(loadLegacyLayout(file_content,{}))
    LayoutHelperActivity.data.current_layout_table=file_content

   catch(e)

    MaterialAlertDialogBuilder(activity)
    .setTitle(old_res.string.tip)
    .setMessage(e)
    .setPositiveButton(android.R.string.ok,nil)
    .setNegativeButton(android.R.string.cancel,nil)
    .setOnDismissListener(function()
      activity.finish(true)
    end)
    .show()

   finally

    load_dialog.dismiss()

  end

end)

local touchDownTime = 0
local touchDownX = 0
local touchDownY = 0
local touchMoved = false
local tapTimeout = 250
local touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop()
local touchSlopSquare = touchSlop ^ 2

function onViewTouch(v,e)

  if e.getAction() == MotionEvent.ACTION_DOWN then

    touchDownTime = System.currentTimeMillis()
    touchDownX = e.getRawX()
    touchDownY = e.getRawY()
    touchMoved = false
    LayoutHelperActivity.mods.setSelectForeground(v)
    LayoutHelperActivity.data.current_view = v

   elseif e.getAction() == MotionEvent.ACTION_UP then

    local dx = e.getRawX() - touchDownX
    local dy = e.getRawY() - touchDownY
    local isTap = not touchMoved and (System.currentTimeMillis() - touchDownTime) <= tapTimeout and (dx * dx + dy * dy) <= touchSlopSquare
    if isTap then
      LayoutHelperActivity.mods.showEditViewDialog(v)
    end

    v.setForeground(nil)

   elseif e.getAction() == MotionEvent.ACTION_MOVE then

    local dx = e.getRawX() - touchDownX
    local dy = e.getRawY() - touchDownY
    if dx * dx + dy * dy > touchSlopSquare then
      touchMoved = true
      LayoutHelperActivity.mods.setCancelSelectForeground(v)
    end

  end
  return true
end

--[[ AbsoluteLayout  ]]

local dm=activity.getResources().getDisplayMetrics()

function dp(n)
  return TypedValue.applyDimension(1,n,dm)
end

local dn=dp(1)
local lastX=0
local lastY=0
local vx=0
local vy=0
local vw=0
local vh=0
local zoomX=false
local zoomY=false
local lp

function to(n)
  return string.format("%ddp",n//dn)
end

function onAbsoluteLayoutChildViewTouch(v,e)
  local curr=v.Tag
  LayoutHelperActivity.data.current_view=v
  local ry=e.getRawY()--获取触摸绝对Y位置
  local rx=e.getRawX()--获取触摸绝对X位置
  if e.getAction() == MotionEvent.ACTION_DOWN then
    lp=v.getLayoutParams()
    vy=v.getY()--获取视图的Y位置
    vx=v.getX()--获取视图的X位置
    lastY=ry--记录按下的Y位置
    lastX=rx--记录按下的X位置
    vw=v.getWidth()--记录控件宽度
    vh=v.getHeight()--记录控件高度
    if vw-e.getX()<20 then
      zoomX=true--如果触摸右边缘启动缩放宽度模式
     elseif vh-e.getY()<20 then
      zoomY=true--如果触摸下边缘启动缩放高度模式
    end

   elseif e.getAction() == MotionEvent.ACTION_MOVE then
    --lp.gravity=Gravity.LEFT|Gravity.TOP --调整控件至左上角
    if zoomX then
      lp.width=(vw+(rx-lastX))--调整控件宽度
     elseif zoomY then
      lp.height=(vh+(ry-lastY))--调整控件高度
     else
      lp.x=(vx+(rx-lastX))--移动的相对位置
      lp.y=(vy+(ry-lastY))--移动的相对位置
    end
    v.setLayoutParams(lp)--调整控件到指定的位置
    --v.Parent.invalidate()
   elseif e.getAction() == MotionEvent.ACTION_UP then
    if (rx-lastX)^2<100 and (ry-lastY)^2<100 then
      LayoutHelperActivity.mods.showEditViewDialog(LayoutHelperActivity.data.current_view)
     else
      curr.layout_x=to(v.getX())
      curr.layout_y=to(v.getY())
      if zoomX then
        curr.layout_width=to(v.getWidth())
       elseif zoomY then
        curr.layout_height=to(v.getHeight())
      end
    end
    zoomX=false--初始化状态
    zoomY=false--初始化状态
  end
  return true
end
--[[ AbsoluteLayout ]]

local copy = function(str)
  activity.getSystemService(this.CLIPBOARD_SERVICE).setText(str)
end

local finish = function()
  activity.finish(true)
end

local copy_dialog = MaterialAlertDialogBuilder(activity)
.setTitle(old_res.string.layout_helper_legacy)
.setMessage(old_res.string.layout_helper_legacy_hint)
.setPositiveButton(Copy.showSnippet,function()
  local ok, output = pcall(LayoutHelperActivity.mods.dumpLayouttable, LayoutHelperActivity.data.current_layout_table)
  local dialog = MaterialAlertDialogBuilder(activity)
    .setTitle(old_res.string.layout_helper_legacy)
    .setMessage(tostring(output))
    .setNegativeButton(android.R.string.cancel, nil)
  if ok then
    dialog.setPositiveButton(old_res.string.copy, function()
      copy(output)
      finish()
    end)
  end
  local shown = dialog.show()
  local message = shown.findViewById(android.R.id.message)
  if message then message.setTextIsSelectable(true) end
end)
.setNegativeButton(old_res.string.exit,finish)

local function close()
  if type(LayoutHelperActivity.data.current_layout_table) ~= "table" then finish(); return end
  copy_dialog.show()
end

this.addOnBackPressedCallback(close)
function onOptionsItemSelected(m)
  if m.getItemId() == android.R.id.home then
    close()
    return true
  end
end
