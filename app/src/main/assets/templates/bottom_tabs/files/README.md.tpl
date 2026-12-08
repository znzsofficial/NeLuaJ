# {{appNameText}} · 底部多栏目 / Bottom navigation

- `main.lua`：把样例地点和页面事件连起来。改目录条目时同时核对 `res/string/`。
- `res/layout/{home,saved,settings}.lua`：三个栏目的布局；`res/layout/main.lua` 装配它们和两种 Material 导航。
- `app/navigation.lua`：同一 Activity 内切换可见页面；窄窗使用底栏，达到 600dp 切换到导航轨。系统返回先回首页，再退出此 Activity。
- `app/state.lua`：按工程包名保存当前栏目、收藏和显示偏好。切页和旋转时保留三个页面已有的视图；重启恢复选择和数据。

常规窗口内容避让系统栏，布局不重复增加导航栏内边距。主题和标题来自 `init.lua`；无网络或存储权限。可以在 IDE 运行，或由 Builder 打包安装；独立 APK 的存储和 IDE 运行数据彼此独立。
