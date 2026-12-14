local probe = luajava.bindClass "com.nekolaska.ideprobe.ProbeEntry"
-- Check the installed class, never a script left behind by a previous APK.
local enabled, pane = pcall(luajava.bindClass, "com.nekolaska.ideprobe.SoraPane")
if enabled and pane then
  require("SoraProbe").start(pane, probe.describe(activity))
  return
end
activity.setContentView {
  luajava.bindClass "android.widget.TextView",
  layout_width = "match",
  layout_height = "match",
  gravity = "center",
  text = probe.describe(activity),
}
