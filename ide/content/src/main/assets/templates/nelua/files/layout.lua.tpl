import "android.widget.LinearLayout"
import "android.widget.TextView"
import "android.widget.Button"

return {
    LinearLayout, id = "page", orientation = "vertical", padding = 24, gap = 12,
    { TextView, id = "title", text = {{appNameLua}}, textSize = 24, bold = true },
    { TextView, id = "value", text = "0", textSize = 32 },
    { Button, id = "increment", text = "+1" },
}
