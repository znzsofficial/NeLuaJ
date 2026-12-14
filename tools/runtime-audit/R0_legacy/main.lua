-- Legacy inline layout and dynamic Java access, without template helper modules.
local bind = luajava.bindClass
local controller = bind('androidx.navigation.NavController')(activity)
local animation = bind('com.airbnb.lottie.LottieAnimationView')(activity)
local text = controller.getClass().getSimpleName() .. ' + ' .. animation.getClass().getSimpleName()
activity.setContentView(loadlayout {
  bind 'android.widget.TextView', text = text, gravity = 'center',
  layout_width = 'match_parent', layout_height = 'match_parent',
})
