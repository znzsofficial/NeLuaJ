import "android.widget.LinearLayout"
import "android.widget.TextView"

return {
    LinearLayout, id = "page", orientation = "vertical", padding = 24, gap = 12,
    { TextView, id = "title", text = {{appNameLua}}, textSize = 24, bold = true },
}
