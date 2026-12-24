# 独立项目模板与生成器

工程创建由 `mods/project/templates/Generator.lua` 编排。模板源码在
`legacy/app/src/main/assets/templates/`，不再以 `res.string.mcode` / `lcode` 保存。
`res.string` 只负责 IDE 的界面文案；生成工程自己的 `res/string` 仍是正常资源目录。

## 模块边界

- `Registry`：内置模板的稳定 ID、版本和声明清单。
- `Validator`：应用名、包名、主题与模板能力兼容性。
- `Renderer`：参数转义、文件选择和输出清单。
- `FileWriter`：文件系统边界与工程发布。
- `Generator`：预览和生成的公共入口，不持有页面 View。
- `CreateProject.show`：打开 `project_create` 路由，不跨 Activity 传递函数。
- 独立 `projectcreate/CreateProjectActivity`、`Controller`、`Layout`：模板选择、配置、创建前确认与异步生成。`Preview` 用原生 View 表现布局；不执行模板源码或接收输入，点击由整个模板条目处理。
- 完整成功后以 `open_project` / `project_created` 和工程路径回传；从会话入口选择创建后开启会话时返回 `open_agent_new`。首页与编辑器消费 result/pending 并按请求身份去重。编辑器打开前必须通过保存保护，不打开时仅刷新，不切换当前工程。

## 内置模板

- `empty`（空白工程）：一个空布局和直接显示它的入口，兼容 Material 3、动态色、Material Components 和 AppCompat 主题。
- `blank`（空白页面）：标题栏和一行可翻译的示例文字，兼容同样的主题。
- `form`：输入、校验和结果反馈。
- `list`：本地清单，包含新增、完成、删除与持久化。读取失败时隐藏空列表提示，原按钮可重试读取；保存失败保留输入或还原勾选。
- `navigation`：主页面到详情页的参数传递及返回。
- `settings`：开关、单选偏好和重启恢复。读取失败时锁定选项并提供重试；保存失败保留选择，调整选项后清除上次保存提示。
- `webview`：随工程附带的本地网页；默认不需要网络权限、不提供原生 JS 桥接。
- `network_data`（网络数据页）：启动读取[随包 JSON](../../legacy/app/src/main/assets/templates/network_data/files/app/example.json)；提交 HTTPS 地址才联网。工程内的 `request`、`feed`、`state` 模块分别管请求、校验和页面状态。生成的 APK 声明 `INTERNET`。
- `file_transfer`（文件导入与导出）：系统选择器返回 URI，由[文档 I/O 模块](../../legacy/app/src/main/assets/templates/file_transfer/files/app/document_io.lua.tpl)在后台读写。失败或取消保留上次有效预览，另存写入通过校验的原始字节。无需目录或整盘授权；用包含 `saf.pickDocument`／`saf.createDocument` 的本体作 Builder 底包。
- `bottom_tabs`（底部多栏目）：首页、收藏和设置在同一 Activity 内切换。[导航模块](../../legacy/app/src/main/assets/templates/bottom_tabs/files/app/navigation.lua.tpl)管显示、底栏／导航轨和返回；状态模块按工程包名保存选择与偏好。
- `offline_library`（离线资料库）：行级增改和搜索，[数据访问层](../../legacy/app/src/main/assets/templates/offline_library/files/app/repository.lua.tpl)负责绑定 SQL 参数和 SQLite v1 → v2 迁移。数据库放在宿主私有目录，IDE 和独立 APK 各有一份。

进阶模板主推 Material 3/动态色；不支持的主题组合必须在生成前报告错误，不能
静默生成混用组件的工程。每个工程包含 README，说明入口、运行、打包与修改位置。

## 创建流程

1. **选择模板**：主题色 `MaterialCardView` 用模板名和布局缩略图表示用途。空白工程排在空白页面前，两张卡都直接写明产物差异。整张卡片可点击；缩略图直接放在同一表面，窄窗缩减时保留文字。`zh-rTW` 和 `zh-rHK` 都有独立的创建页文案。
2. **配置**：先填写应用名和包名。默认使用 Material 3 且无系统标题栏；模板可以自带工具栏。高级选项包含标题栏、创建后打开、网络权限、调试和附带模块。主题与标题栏对应原有的八种配置。更换模板保留已填写的内容和所选主题；`Validator.themeFamily` 供页面和生成器共同判断，主题不兼容时在控件旁显示状态并禁用继续。
3. **确认**：优先显示应用名、包名和模板，再显示目标目录、主题与权限，文件清单按需展开。提交按钮按去向显示「创建项目」「创建并打开」或「创建并开启会话」。返回配置可继续修改原输入；创建时使用通过确认的快照并重新检查目标，按独占发布规则写入。入口与代码修改位置由生成工程的 README 说明。

地区资源回归直接使用中英日及繁中两地区的文案装配卡片，覆盖此前缺键导致页面构建失败的场景。设备验收见[本批候选包联验](./HOME_VALIDATION.md#本批候选包联验)。

## 生成工程里的页面入口

新生成的清单、偏好设置、双页导航和本地网页使用 `Screen.show(require "res.layout.main")`。正文布局直接返回表，页面外壳由入口组装，首页标题跟随 `init.lua` 的 `app_name`。导航详情页显式传入 `res.string.detail_title`。不会改写已创建的工程，旧版 `Screen.wrap` 入口仍可使用。

空白工程的 `main.lua` 只调用 `activity.setContentView(res.layout.main)`，[生成的布局](../../legacy/app/src/main/assets/templates/empty/files/res/layout/main.lua.tpl)返回一个没有子控件的 `LinearLayout` 表，可直接用布局助手编辑。它不复制[页面工具栏模块](../../legacy/app/src/main/assets/templates/shared/screen.lua.tpl)或文案资源；选择系统标题栏时由主题提供。

Blank 和 Form 的 `main.lua` 显式加载 `res.layout.main`，按钮事件写在入口里。[Blank 布局](../../legacy/app/src/main/assets/templates/blank/files/res/layout/main.lua.tpl)和 [Form 布局](../../legacy/app/src/main/assets/templates/form/files/res/layout/main.lua.tpl)直接返回布局表，布局助手可以直接编辑正文。`Screen.show(layout)` 在显示页面时读取当前主题并组装标题栏；标题默认沿用运行时从 `init.lua` 的 `app_name` 设置的值。需要独立页面标题时传第二个参数。两种模板各带自己的默认文案和中文翻译，具体编辑路径写在生成工程的 README 开头。

Blank 的正文提示直接来自布局和文案，独立预览也可见；应用名显示在标题栏。`show` 的第一个返回值是正文控件表，第二个是外壳 Toolbar（如果有）。Blank 在 NoActionBar 主题下可以用 `Screen.show(layout, nil, false)` 隐藏外壳 Toolbar；从带工具栏的页面切换过来时会先解除原有外壳 Toolbar。仍使用 `return Screen.wrap({ ... })` 的模板布局继续由布局助手识别；`Screen.show` 接收这种布局时沿用已有外壳和 `res.string.app_title`。

## 调用约定

```lua
local Generator = require "mods.project.templates.Generator"
local options = {
  templateId = "blank",
  appName = "MyApp",
  packageName = "com.example.myapp",
  rootPath = "/sdcard/Projects",
  themeName = "Theme_NeLuaJ_Material3_NoActionBar_ActionOverlay",
  useInternet = false,
  debugMode = true,
  modules = {},
}
local preview = Generator.preview(options)
-- 页面展示 preview.files / preview.permissions，再由用户执行创建。
local result = Generator.generate(options)
if not result.ok then
  print(result.message)
end
```

成功结果包含 `ok`、`templateId`、`version`、`projectPath`、`config`、`files`
与 `permissions`。失败结果包含 `phase`、`error`、`message`，必要时包含文件或
暂存目录信息。预览不写工程；生成重新校验当前目标状态，不把旧预览当成写入许可。

创建界面的默认名称查找、预览与生成都通过 `xTask` 的 IO 调度执行，后台任务只使用
已捕获的选项，不读取 View。操作进行中暂时禁用主按钮，预览阶段的连点不会越过确认触发写入。
写入中旋转屏幕，结果只刷新工程列表，不自动打开新工程；页面关闭或 Activity 销毁后丢弃旧回调。
文件写入不通过强制取消中断，让发布和清理流程自然完成。

写入先在独占暂存目录完成，再以独占创建目标目录的方式发布，避免 Android 上
`renameTo` 覆盖空目录。发布失败只回滚本次创建的路径。该流程不是多文件事务：
进程被终止时仍可能留下暂存目录或未完成的目标目录；它们不会被下一次创建静默覆盖。

## 新增模板

1. 在 templates 下创建独立目录，添加 `manifest.lua` 和 `files/`。
2. 清单声明 ID、版本、标题/说明资源键、支持主题族、默认值、权限与文件列表。
3. 在注册表中登记模板，并为创建页补齐英语、日语、简体中文和两份繁体中文资源。
4. 添加真正可运行的示例和 README；源码类绑定放模块顶部，运行时使用显式点语法方法调用。
5. 扩展生成产物测试，并在设备上运行和打包验证。

文件清单格式为 `{ source = "main.lua.tpl", path = "main.lua" }`，源路径默认相对
本模板的 files 目录。`sourceRoot = "shared"` 使用 shared/files；也支持显式的
`templates/shared/` 源路径。`when` 可按 `themeFamily` 和 `systemActionBar` 选择
变体。`raw = true` 表示原样复制。`init.lua` 由生成器统一生成，不在模板中重复输出。

占位符区分完整 Lua 字面量（如 `{{appNameLua}}`）和文档文本（如
`{{appNameText}}`）；Lua 字面量占位符外围不要再加引号。未知占位符、重复输出与
越出目标目录的路径必须拒绝。模板清单属于受信任的内置声明，不是用户插件执行入口。

公共文件与可选工具模块以独立资产复用。生成应用不得依赖 IDE 私有的
`mods.ui.Components` 或其他未复制的模块。已有工程不会因为模板更新而被重写。

选择可选模块时额外生成 `MODULES.md`，说明导入、索引、时间单位和迁移规则。
Array/Strings/TimeMeter/ObjectAnimator 使用显式返回的模块表，加载不改写全局标准库；
旧 Array/Strings 扩展须主动调用 installLegacy。Strings 默认按字面量分割并保留空字段，
Lua pattern 使用 splitPattern，区别于旧版混杂的语义。RxLua 沿用原实现。

## 验证边界

清单和设置写入失败后，仅在回读值仍等于本次尝试写入的值时尝试恢复写前值，仍向页面报告保存失败。这不是跨进程事务，也不保证磁盘故障时能恢复。`TestTemplateBehavior` 模拟了写入返回失败但内存值已变，以及回读时已有其他清单的情况。正常保存后重启进程和其他模板操作见[模拟器验收](./HOME_VALIDATION.md#2026-12-12-本地回归)。

桌面测试应验证生成文件本身的 LuaJ++ 语法、文件清单、资源依赖、参数转义、
主题组合和写入失败恢复。IDE 的 Debug/Release 构建成功，不代表生成的应用已经
通过 Builder 打包与安装验证。

设备验收应对各模板逐一创建、运行、修改、打包并安装，检查主题、字体缩放、
旋转、输入法、返回导航及持久化。没有设备时保留待验状态，不以宿主桩测试代替。

### 2026-12-08 四套模板实测

本体 Debug `legacy/app/build/outputs/apk/debug/app-73-2026-12-08_17_18_21.APK` 已核对四套模板随包文件，SHA-256 `1e58af3df5a4f4389f5212eab2f3347f119981f521d87b37d73f461cf3673aca`。桌面检查 104 个主题／模板组合、生成文件语法与五套语言创建页。

- Android 14 测试 AVD（1.2× 字体、三键）：网络例子离线启动，提交 HTTPS 分别得到有效列表、空列表和请求失败，失败可重试并回到示例；文件模板走完创建、导入、非法 JSON、取消导入／另存、成功另存，核对源文件与副本 SHA-256 一致。
- 底部多栏目在同一 Activity 内完成收藏与设置，横屏变成导航轨，竖屏恢复底栏与选中页；底栏控件边界与三键系统栏不重叠。系统返回先回首页再退出。先走完这项对照，再把模板加入目录。
- 资料库经界面新增、搜索、编辑，进程重启仍读到修改；另用含旧记录的 v1 SQLite 库验证迁移保留内容，新增的分类字段可写。
- 文件导入／导出用新本体底包在 Builder 1.3.1 导出，独立验证 V2／V3 后安装。生成 APK 未声明整盘、读写外部存储或网络权限；系统选择器仍能重新打开副本，超限时保留上一次预览。其余三套已跑生成工程，独立 APK 及实体设备仍按原设备待办验证。

### 发布前操作清单

- 创建前：选不同模板，切换主题，确认不兼容组合有提示；手动修改包名后再改应用名，
  包名不能被自动覆盖；权限与可选模块应与预览清单一致。
- 创建中：选择全部模块，在较慢存储上检查响应；连点创建不能启动重复任务。
  离开创建界面或旋转后，旧任务不得把用户突然带入编辑器。
- 创建失败：验证目录只读、同名目录、写入空间不足，保留输入并提供可重试说明；
  检查失败残留，不得覆盖原有工程。进程中断后不承诺自动删除未完成目录。
- 应用行为：清单和设置重启恢复，详情页和 WebView 正常返回。网络模板检查离线启动、联网成功、空结果及错误重试；导入模板检查 JSON 校验、两个选择器取消和另存后的原文件；底部多栏目检查旋转、状态恢复、系统返回和三键导航避让；资料库检查重启恢复和 v1 数据迁移。
- 独立运行：通过配套 Builder 导出并安装 APK，脱离 IDE 后再运行，而不是仅检查 IDE 内的执行结果。
