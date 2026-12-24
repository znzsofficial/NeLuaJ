import "android.widget.LinearLayout"
import "android.widget.TextView"
import "android.widget.Button"

return {
    LinearLayout, id = "page", orientation = "vertical", padding = 24, gap = 12,
    { TextView, id = "status", text = "等待详情页确认" },
    { Button, id = "openDetail", text = "打开详情" },
}
