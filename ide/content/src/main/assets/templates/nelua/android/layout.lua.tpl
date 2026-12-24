import "android.widget.LinearLayout"
import "android.widget.TextView"
import "android.widget.Button"

return {
    LinearLayout, orientation = "vertical", padding = 24, gap = 12,
    { TextView, id = "title", text = {{appNameLua}}, textSize = 24, bold = true },
    { TextView, id = "result", text = "点击按钮，试试一秒计时。", textSize = 18 },
    { Button, id = "submit", text = "开始计时" },
}
