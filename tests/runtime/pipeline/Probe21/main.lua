--!nelua
import "android.widget.Button"
import "java.lang.Thread"

return function()
    local activity = ui.activity()
    local button = Button(activity)
    local keys = {}
    keys[button] = "same"
    local function thread()
        local current = Thread.currentThread()
        return current.getName()
    end
    local consume = false
    local calls = 0
    button.setOnLongClickListener(function(v)
        calls += 1
        v.setText("hold " .. thread() .. " " .. keys[v])
        return consume
    end)
    button.setOnClickListener(function(v)
        consume = true
        local handled = v.performLongClick()
        consume = false
        if handled and v == button and calls > 0 then
            v.setText("click " .. thread() .. " " .. keys[v] .. " " .. calls)
        end
    end)
    button.setText("start " .. thread())
    activity.setContentView(button)
end
