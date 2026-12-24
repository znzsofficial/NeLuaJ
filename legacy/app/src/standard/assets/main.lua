activity.setContentView {
  luajava.bindClass "android.widget.TextView",
  layout_width = "match",
  layout_height = "match",
  gravity = "center",
  text = activity.getPackageName(),
  textIsSelectable = true,
}
