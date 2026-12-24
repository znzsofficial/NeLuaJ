import "android.widget.LinearLayout"
import "android.widget.TextView"
import "android.widget.Button"
import "de.hdodenhof.circleimageview.CircleImageView"
import "cards.Deck"

local views = {}
local root = loadlayout({LinearLayout, orientation="vertical", padding=20,
    {CircleImageView, id="progress", layout_width="32dp", layout_height="32dp"},
    {TextView, id="topic", textSize=20},
    {Button, id="card", layout_width="match_parent"},
    {Button, id="advance", text="下一题"}
}, views)
activity.setContentView(root)
Deck.bind(views.card, views.advance, views.topic, views.progress)
