import "android.widget.Button"
import "cards.Flip"

local activity = ui.activity()
local button = Button(activity)
Flip.bind(button, "if 0 then 会进入分支吗？", "会。Lua 中只有 false 和 nil 被判为假，数字 0 和空字符串都为真。")
activity.setContentView(button)
