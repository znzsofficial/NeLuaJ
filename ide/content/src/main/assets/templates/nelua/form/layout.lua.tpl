import "android.widget.LinearLayout"
import "android.widget.TextView"
import "android.widget.EditText"
import "android.widget.Button"

return {
    LinearLayout, id = "page", orientation = "vertical", padding = 24, gap = 12,
    { EditText, id = "name", hint = "请输入姓名", singleLine = true },
    { LinearLayout, orientation = "horizontal", gap = 12,
        { Button, id = "submit", text = "提交", weight = 1 },
        { Button, id = "clear", text = "清空", weight = 1 },
    },
    { TextView, id = "result", text = "" },
}
