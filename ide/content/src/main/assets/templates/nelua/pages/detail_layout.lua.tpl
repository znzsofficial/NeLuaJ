import "android.widget.LinearLayout"
import "android.widget.TextView"
import "android.widget.Button"

return {
    LinearLayout, id = "page", orientation = "vertical", padding = 24, gap = 12,
    { TextView, id = "message", text = "暂无消息" },
    { Button, id = "confirm", text = "确认并返回" },
}
