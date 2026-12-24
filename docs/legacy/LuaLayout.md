# LuaLayout 实现思路与后续方案

## 1. 定位

`LuaLayout` 把 **Lua 布局表** 转成 Android `View` 树，是 AndroLua / NeLuaJ+ 的核心 UI 桥接。

本文将当前实现与后续方案分开；方案不作为验收承诺。维护约束和验证命令统一见 [MAINTENANCE.md](./MAINTENANCE.md)。下文 `res/` 相对 `legacy/app/src/main/assets/`。

```lua
-- 布局表：第 1 个元素是 View 类，字符串键是属性，数字键是子节点
return {
  LinearLayout,
  orientation = "vertical",
  layout_width = "match",
  layout_height = "match",
  { MaterialTextView, id = "title", text = "Hello", textSize = "16sp" },
}
```

入口：

| 路径 | 说明 |
|------|------|
| `LuaLayout(context).load(table [, env [, LayoutParamsClass]])` | Java/Kotlin 直接调用 |
| `loadlayout(table)` | 注入 Globals 的 `org.luaj.android.loadlayout` |
| `res.layout.xxx` | `res` 模块内部也会 `new LuaLayout` |

公开 API 包名保持 **`com.androlua.LuaLayout`**，实现细节在 **`com.nekolaska.layout`**。

---

## 2. 整体流程

```
load(layout, env, paramsClass)
  │
  ├─ layout[1] → View 类或 View 构造函数（必须）
  ├─ LayoutViewFactory.create → 构造 View（含 style/theme）
  ├─ LayoutParamsApplier.create → 默认 WRAP；保留自定义构造器
  │
  ├─ for each key, value in layout:
  │     ├─ key 为 int > 1 → 按实际父容器构造子 View（或设置 AdapterView.adapter）
  │     └─ key 为 string
  │           ├─ padding / margin → 收集间距
  │           ├─ layout_* → LayoutParamsApplier
  │           └─ View 属性 → 专用处理 / 缓存 setter / 同一 View 的 JavaInstance
  │
  ├─ applyMargins(layout, params)
  ├─ view.LayoutParams = params
  └─ applyPadding(layout, hostView)
```

要点：

1. **专用键优先**：复杂语义（尺寸单位、枚举、MDC）不交给反射盲设。
2. **padding / margin 延后统一写**：收集原值，在应用间距时解析一次；单边设置保留其他边。
3. **未知属性报错**：`LayoutReflection.canSetJavaProperty` 拦住拼写错误，避免 `JavaInstance.set` 静默写内部 Map。
4. **错误不中断整表**：单属性 `sendError` 后继续解析其它键（尽量出半残 UI + 日志）。

---

## 3. 模块拆分（当前）

```
legacy/app/src/main/java/com/androlua/LuaLayout.kt -- 编排 + 专用属性 when
legacy/app/src/main/java/com/nekolaska/layout/
  LayoutEnums.kt                   -- 枚举分表、sizeTokens、relativeRules
  LayoutValueParser.kt             -- 字符串→尺寸/颜色/枚举/布尔
  LayoutParamsApplier.kt           -- layout_*、margin、padding、behavior
  LayoutViewFactory.kt             -- theme/style 构造 View
  LayoutReflection.kt              -- 属性可写集合、Method 缓存
  LayoutTint.kt                    -- TintColor / iconTint 按控件类型分发
  LayoutSrcLoader.kt               -- src / @drawable / Coil
  LayoutTextSupport.kt             -- TextView / TextInputLayout 文字与提示代理
  LayoutSchema.kt                  -- 布局工具的属性描述与适用条件
  LayoutEditorSource.kt            -- 布局助手 树节点与源码范围、字面量局部修改
  LayoutStringSource.kt            -- 按预览语言静态定位项目字符串声明
  LayoutTools.kt                   -- Agent 查询与检查入口
ide/editor/src/main/java/com/nekolaska/layout/
  LayoutSource.kt                  -- 有限静态布局表读取，不执行源码
```

| 模块 | 职责 |
|------|------|
| **Enums** | `gravity` / `inputType` / `imeOptions` / `visibility`… 分表；`match`/`wrap`；RelativeLayout rules |
| **ValueParser** | `"16dp"`、`"?attr/colorPrimary"`、`"#RRGGBB"`、`a\|b` 位或；主题 attr 实例级缓存 |
| **ParamsApplier** | 构造实际父容器的参数；`layout_width/height/weight/gravity`；Start/End；padding/margin 合并 |
| **ViewFactory** | 无 style 快路径；四参构造缓存；`ContextThemeWrapper` 缓存 |
| **Reflection** | 每 Class 扫一次 setXxx/fields；`getMethod` 缓存 |
| **Tint** | ImageView / CompoundButton / ProgressBar / Material* / EditText 背景下划线；`iconTint` 仅图标 |
| **SrcLoader** | `src`：Bitmap/Drawable 同步；`@drawable` / `@android:drawable` / `drawable/`；首次异步图片请求才获取 Coil |
| **TextSupport** | TextView / TIL：`hint` 外层浮动标签、`textColor`/`hintTextColor`、`singleLine` 等；TIL 内层 EditText 代理 |

---

## 4. 关键设计决策

### 4.1 枚举按属性分表

旧实现单一 `toint` HashMap，`inherit`、`none` 等后写覆盖先写。现改为：

```text
toValue(str, attr?) → enumMapForAttr(attr) 优先 → sizeTokens → 尺寸/颜色/数字
```

`gravity = "center|end"` 在 gravity 表内 OR；未知 token `sendMsg` 提示。

### 4.2 layout_* 与 margin 字段名

Android `MarginLayoutParams` 字段是 **`leftMargin`**，不是 `marginLeft`。  
`layout_marginLeft` 在 `applyMargins` 末尾写入 `leftMargin`。  
单边只写出现的边，避免 `setMargins(16,0,0,0)` 清掉其它边。

只有 `layout_*` 写父容器的参数；`layoutDirection`、`layoutTransition` 等走 View setter。子项参数按实际父控件类型解析，即使父控件来自 Lua 函数；常用参数直接构造，自定义参数继续走已有的构造入口。`AbsoluteLayout` 的 `layout_x`／`layout_y` 写四参构造得到的参数，`CoordinatorLayout` 的 `layout_anchorGravity` 复用 gravity 枚举表。

### 4.3 专用键 vs 反射

| 类型 | 例子 | 原因 |
|------|------|------|
| 必须专用 | `textSize`、`padding*`、`visibility`、`inputType` | 单位/枚举/API 组合 |
| 图片专用 | `src` → `LayoutSrcLoader` | 资源引用 + Coil + 与 `res.drawable` 对齐 |
| MDC 专用 | `radius`、`cardElevation`、`stroke*`、`Checked` | 类型分支 + 正确 API |
| 历史别名 | `TintColor`、`DividerHeight` | 工程存量布局 |
| 通用反射 | `typeface`、`textIsSelectable`、多数 setXxx | 优先调用 Java setter，必要时经 JavaInstance 写入 |

`textSize`：裸数字按 **sp→px**；带 `sp`/`dp` 走 `toValue`；调用 `setTextSize(PX, px)`。

`contentDescription` 和 `tooltipText` 按原样传给控件，例如 `"debug | release"`、`"Progress 100%"`，也可直接传 Java `CharSequence`。

多行输入框用 `inputType = "textMultiLine"`（可与其他输入标志组合）。若模式切换会重置行数上下限，在 `loadlayout` 返回后设置 `setMinLines` / `setMaxLines`；聊天输入区由此最多显示四行，仍可继续输入。

`android:fontFamily` 是 XML 属性，`TextView` 没有 `setFontFamily`。Lua 布局表可用 `typeface = Typeface.MONOSPACE`（先绑定 `android.graphics.Typeface`），由 `setTypeface(Typeface)` 应用。

普通属性优先写外层 View；外层没有可写属性时，可回退到文本容器的内层 `EditText`。直接 setter 未匹配时，JavaInstance 继续写同一个 View，并复用已转换的尺寸、枚举等字符串值。

`scaleType` 和 `ellipsize` 支持已有字符串写法以及对应的 Android 枚举对象。`WebView` 可用 `url` 指定加载地址；若自定义控件已经提供可写的 `url` 属性，沿用其属性写入。

### 4.3.1 `src` / `@drawable`（LayoutSrcLoader）

与 **`res.drawable` 解析顺序对齐**（`org.luaj.android.res`）：

```
src 值
  ├─ Bitmap          → jset ImageBitmap
  ├─ Drawable        → ImageView.setImageDrawable / 否则 ImageDrawable
  ├─ 资源引用字符串
  │     "@drawable/name" | "drawable/name" | "@android:drawable/name"
  │       1) R 同步：app 包 name → ic_name；android 包仅 name
  │          ContextCompat.getDrawable + mutate → setImageDrawable
  │       2) 工程 assets 位图（png/jpg/…）→ Coil 异步
  │       3) 工程 res/drawable/name.lua → 同步
  │       4) 失败 → LuaError（不静默）
  └─ 其它 string（路径 / URL）→ Coil 异步
```

要点：

| 项 | 说明 |
|----|------|
| **着色** | `@drawable/…` **不**带颜色；布局另写 `iconTint` / `TintColor`，或改用 `res.drawable(name, color)` |
| **`ic_` 候选** | 与 `res` 相同：`name` 未命中再试 `ic_name`（便于 `save` → `ic_save.xml`） |
| **ImageView** | Drawable 路径一律 `setImageDrawable`，避免 `jset("ImageDrawable")` 属性名歧义 |
| **trim** | 字符串去空白；空串忽略 |
| **缓存** | 工程位图路径 miss 记 `MISS`，避免反复扫盘 |

用户文档：`res/doc/module_loadlayout.html`（src 专节）、`layout_reference.html` §4。

### 4.4 未知属性

`JavaInstance.set` 找不到 setter 时会静默写入内部 Map。  
通用路径在赋值前：

```text
LayoutReflection.canSetJavaProperty(viewClass, key) → 否则 LuaError → sendError
```

例外：`onXxx` 监听器放行（走 setOnXxxListener 约定）。

### 4.5 性能要点

- 无 `theme`/`style*`：直接 `viewClass.call(context)`，不解析资源。
- 四参构造：`getConstructor` 结果按 Class 缓存，无四参的类不反复失败。
- 主题 wrapper：同 resId 复用 `ContextThemeWrapper`。
- 属性可写：每 Class 一次 methods/fields 扫描。
- Method 反射：`ConcurrentHashMap` + `NO_METHOD` 占位；单参 setter 缓存 key 用字符串拼接。
- `?attr`：缓存挂在 **Layout 实例**（随 Activity 主题，不放 companion 全局）。
- **margin/padding**：主循环顺带标记 `needsMargins`/`needsPadding`，无则跳过二次扫表。
- **`getEditText`**：按 Class 缓存 Method。
- **`gravity` 等 `|` 枚举**：手写切分，避免 `split` 中间 List。
- 专用键 `when` 优先：热属性不进 `canSetJavaProperty`。

### 4.6 仍偏贵的路径（预期）

| 路径 | 说明 |
|------|------|
| `layout.next` 全表遍历 | 每控件 O(属性数)；无法避免 |
| 通用属性 `canSet` 首次 | 扫 Class methods 一次后缓存 |
| `view[key]=` / `jcall` | JavaInstance 元表，比直接 Kotlin 调用慢 |
| Adapter 列表项反复 load | 每行重建 View 树；应用层应复用 / 简化 item 表 |
| Coil `src`（路径/URL/工程位图） | 异步解码，不占主线程解析时间 |
| `@drawable` R 命中 | 同步 `getDrawable`，无 Coil |

---

## 5. 与文档 / 工程约定

应用内文档（应与实现同步）：

- `res/doc/layout_style.html` — **style / theme 写法（用户向唯一入口）**
- `res/doc/module_loadlayout.html` — 主文（用法、`src`；style 链到上者）
- `res/doc/layout_reference.html` — 属性速查
- `res/doc/MaterialTextField.html` — 输入框组件 + style 名表
- `res/doc/module_res.html` — `res.drawable` 等
- `res/doc/md3_design.html`、`color_api.html`

布局颜色：优先 `"?attr/color…"`；运行时 int 用 `themeUtil`。  

**style 构造（LayoutViewFactory）** — 与 `layout_style.html` 一致，解析后按序尝试：

| 顺序 | 条件 | 构造 |
|------|------|------|
| 1 | 有 `styleRes` 且类有四参 | `(Context, attrs, styleAttr, styleRes)` |
| 2 | 有 `styleRes`、无四参 | 三参第三参 = `styleRes`（`MaterialTextField` 等） |
| 3 | 有 `styleAttr` | 三参第三参 = `styleAttr` |
| 4 | 回退 | 单参 `(Context)`（可先 `theme` → `ContextThemeWrapper`） |

`style=` 兼容：`?attr`/`@attr` → styleAttr；`@style`/数字 style id → styleRes。  
`theme` 只包装 Context，不作 style overlay。
系统样式属性写作 `?android:attr/name`，在 Android 资源包查找；`?attr/name` 使用应用资源包。

---

## 6. 已知限制

1. **ConstraintLayout `layout_constraint*`**：未系统支持，落入通用 LP 字段路径，多数会 canSet 失败或无效。  
2. **id 顺序**：`layout_below = "title"` 要求 `title` 已在表中更早出现。  
3. **属性错误不中断**：半残 UI + 日志，调试时需看 log。  
4. **`commonLayoutParamKeys`**：跳过校验的字段若写错仍可能静默。  
5. **Coil `src`（非 R 路径）**：异步回调依赖 `isAttachedToWindow` / `post`，极端时序仍可能丢图；**R 同步路径无此问题**。  
6. **`@drawable` 不着色**：与 `res.drawable(name, color)` 不同；忘记 `iconTint` 时可能像「有热区无色图」（取决于 vector 默认 fill）。  
7. **id**：现用 `View.generateViewId()`，不再使用 `0x7f000000` 手写计数。  
8. **style 与构造签名**：标准 View 四参把 style 放第 4 参；`MaterialTextField` 仅三参且第 3 参为 style 资源 id。工厂按「有无四参」自动分流；Widget style 走 `style`/`styleRes`，主题叠加走 `theme`。
9. **hint（TextInputLayout）**：`LayoutTextSupport.setHint` 写外层浮动标签，并清空内部 EditText.hint，避免双层提示。

---

## 7. 静态工具现状与后续可能的修改方案

### 7.0 已落地：AI 查询与有限静态检查

- `com.nekolaska.layout.LayoutSchema` 描述专用属性、别名、单位与控件/父容器条件，枚举复用 `LayoutEnums`；反射能力复用 `LayoutReflection`，父容器 LP 查询复用 `LayoutParamsApplier`。
- `LayoutTools.describe` / `checkFile` 由 Agent 的 `layout_describe` / `layout_check` 调用。后者先编译 LuaJ++，再用 `LayoutSource` 做受限字面量表读取，不执行源码或创建 View。
- 未知动态值、自定义控件、适配器模板及未描述反射属性明确返回 unknown；诊断包含节点路径与可获得的行列。128 KiB 输入和诊断/节点上限避免无界分析。
- 原始 `LuaLayout.load` 不接入自动预检，也不改变容错、引用顺序或绑定行为。布局助手试改后的预览通过独立钩子拒绝加载错误；通用的严格加载模式仍待后续实施。
- 编写规范与工具边界见 `res/doc/layout_ai.md`；静态规则完成不代表真机/视觉验收。

### 7.0.1 布局助手复用生产加载器

从编辑器打开「布局助手」后，先静态识别布局；点「运行工程预览」才执行项目 Lua 和资源脚本。首次加载成功且有安全匹配的可编辑节点时直接进入编辑。可以从画布或可搜索、折叠的控件树选择控件。属性表支持文本、尺寸、图片源、ID、部分父容器规则和组合枚举；可以定位到同一版本的源码行。

直接返回的布局表、LuaJ++ 裸表、`local layout = {...}; return layout` 和内置模板的 `Screen.wrap(...)` 支持局部编辑。局部变量写法允许在前面声明简单局部量或 `luajava.bindClass` 类名别名；布局表须在声明后直接返回同一变量。重新赋值、修改表、经其他变量返回或更复杂的控制流程保持只读。静态识别只编译、读取源码；类名别名须与实际 View 类一致。

可定位的静态分页也进入控件树。属性表达式、导入布局、不支持的控件属性和不能确定的源码声明会分别提示原因。源码定位只对运行时匹配成功、能对应原文件版本的节点开放。明确的字面量子表支持添加、删除、上下移动和复制节点源码；有歧义的索引或注释会拒绝结构操作。绝对布局子项可以拖动、缩放，抬手只记一次撤销。字符串和注释保留 Unicode，不能可靠分词的源码支持预览。

`LayoutDocument.lua` 管理版本化源码和编辑历史，`LayoutEditorSource.kt` 按静态范围修改，不把 Lua 运行表重新序列化。`LayoutPreviewTree.lua` 把同一组操作应用到运行表副本，`LayoutEditSession.lua` 管理选择、手势及画布发布。点底栏「保存到源文件」直接回到编辑器，也可先「查看差异」。父编辑器核对原标签、缓冲内容和磁盘版本，通过现有保存协调器发布。忙时可以重试；已提交但尚未同步的文件只重试载入。正常保存作为一笔可撤销的源编辑。

`LayoutHelperActivity$loadlayout.lua` 只接现代工作区，调用正式 `LuaLayout.loadDecorated`。资源表、预览的 `src`、背景、`res.view` 使用同一工程根；可复制的 Drawable 候选使用独立实例。预览先收集基线诊断；无关的旧错误不阻止本次合法改动，新增诊断或本次属性失败会保留原画布。普通 `load` 保留原来的告警策略。异步图片结果不参与同步预览诊断。

预览在工程根使用正式 `res` 读取地区语言、颜色、尺寸、复数及其他资源；构建画布时临时使用该表，工具界面继续读取应用资源。改属性或撤销重做时，`LayoutPreviewPosition.lua` 按节点保存滚动及可识别的分页位置，在新画布完成布局后恢复。适配器自行管理的列表内容不迁移。

`LayoutDraftStore.lua` 将未提交草稿原子写入应用私有目录，按文件与启动票据记录。重建或重新打开文件时可在版本一致的前提下恢复操作、附近历史和输入。源文件已变化可复制草稿后合并。提交前先保留草稿，父编辑器确认落盘后才清理对应票据；回传或写入失败不会提前清除它。

「兼容编辑」每次先确认，再用旧 Lua 加载器和资源表运行当前文件。剪贴板导出不写文件。待旧主题、同名资源、旧适配器及真机手势通过对照，再退役旧入口。MCP 的 `layout_check` 仍只做静态检查。

布局助手先应用动态配色，再用本页的主题叠加清除 `actionBarPopupTheme`，然后取得 ActionBar。Material 3 默认的弹出菜单主题会重新指定背景色；清除该叠加后，右上角菜单继承当前页面的色板。

`TestLayoutPreview` 覆盖预览适配和节点映射；`LayoutPreviewTest` 执行真实 Kotlin 加载方法并用平台替身验证属性和钩子。属性的源码范围和版本发布有单独行为回归。主题、图片、触摸选择／拖动和实际视觉仍需真机验收。

### 7.0.2 首次编辑与草稿恢复

能安全重建的源码布局首次进入「点选控件」，优先保留可编辑的选区，否则选有可写属性的控件。属性面板先显示控件类名、ID 和写回能力，按「内容」「尺寸与间距」组织常用项。纯预览或复用已有 View 实例的布局默认留在预览，可进入控件树检查。「测试交互」使用同一画布，可操作预览控件，但不执行布局表里声明的事件回调。运行工程预览本身仍要先由用户确认执行项目 Lua。

- 窄窗口可拖动画布和属性栏之间的分隔柄，短按可在常用比例间切换。两栏均有最小高度，调整后记忆比例；键盘打开时优先留空间给属性栏，过矮时暂时只显示属性，收键盘后恢复默认或手调比例。宽窗口继续左右分栏。调整比例只重新排版，不执行工程 Lua。
- `res.string.key` 或 `res.string["key"]` 仍以表达式保留。点属性行的「打开文案资源」可定位到当前语言的唯一字面量赋值，语言文件没有该键时查初始化文件 `res/string/init.lua`。找不到明确来源时保留当前工作区；跳转前保留未保存的布局草稿，父编辑器核对原标签、源码和目标文件版本。
- 「高级属性」可编辑行距、无障碍描述、提示、布局阅读方向、滚动区填充、卡片阴影和可勾选状态，按控件、值类型和源码范围开放；其他未知键在原文件中保留。
- 当前字段要「应用到预览」或取消后，才能切换控件、模式或操作历史。校验失败留在字段旁。可写入口只有存在已应用的改动时才显示「保存到源文件」；独立入口可复制候选。「查看差异」只检查，不另设提交。

成功恢复的草稿优先使用原模式与选区。未提交的属性输入和候选历史一起恢复；预览或字段恢复失败时仍可复制原草稿。另一票据的草稿只在新草稿成功落盘或用户明确弃置后按原记录清理。试改失败保持当前画布；普通加载与预览同样跳过含非法值的整组边距。「保存到源文件」是主动作，「查看差异」按需使用；保存时会保留标签，已落盘却未刷新的文件还可选择载入较新的磁盘版本，未保存的编辑器输入先留作草稿。`TestLayoutWorkspace`、`TestLayoutPreview` 验证首次编辑和草稿保护，设备操作见[联验清单](./HOME_VALIDATION.md#本批候选包联验)。

当前首次预览和确认属性后的画布重建均同步执行。先用实际布局记录首次预览、连续改值、键盘出现时选区与保存的表现；有可复现的卡顿再定位并优化相应阶段。旧构造顺序、同名资源、适配器和手势对照通过前，保留兼容入口与旧资源加载路径。

下面各节为后续候选方案，不表示已经实现。

### 7.1 短期（低风险）

| 项 | 说明 |
|----|------|
| 专用键继续收口 | 更多 Text 属性走 LayoutTextSupport |
| 未知 `\|` flag | 已有 sendMsg；可改为 debug_mode 才提示，或收集到一次汇总 |
| 单测 | `toValue` 分表、`toLayoutSize`、`applyPadding` 单边不互清、MaterialTextField 代理 |

### 7.2 中期

| 项 | 说明 |
|----|------|
| ConstraintLayout | 专用 `layout_constraint*` 映射到 ConstraintSet 或 LayoutParams 字段 |
| 属性 when 再拆 | `LayoutAttributeApplier` 承接 `applyAttribute`，主类只剩 `load` 循环 |
| RecyclerView 项 | 复用同一 `LuaLayout` 实例时注意 id/ids map 是否应 reset 或分作用域 |
| 严格模式 | SharedData / debug_mode 下未知属性改为抛错中断，便于 CI |

### 7.3 长期 / 可选

| 项 | 说明 |
|----|------|
| 编译期布局 | 把布局表预编译为字节码或 View 工厂，减少运行时解析 |
| Compose 桥 | 若产品线扩展，另开桥接层，不硬塞进 LuaLayout |
| 预览迁移收尾 | 真机验证默认共用加载路径；确认兼容后再考虑移除显式 legacy 实现，受控 AI 预览仍另行设计 |

### 7.4 不建议

- 再回到全局单一 `toint` 表。  
- 对未知属性全面静默（已付出成本做报错，勿回退）。  
- 在 companion 全局缓存主题色（多 Activity / 动态色会串）。

---

## 8. 修改时检查清单

- [ ] 专用键是否 `return`/`continue`，避免落入通用赋值  
- [ ] 尺寸是否走 `toLayoutSize` / `toDimensionPx`，勿把 `"16dp"` 当字符串塞进 int 字段  
- [ ] margin/padding 是否只改指定边  
- [ ] 枚举是否进 **对应** 分表  
- [ ] 更新 `res/doc/module_loadlayout.html` / `layout_reference.html`（含 `src` / `@drawable`）  
- [ ] `src` 改动时同步 `LayoutSrcLoader` 与 `res.drawable` 顺序是否仍对齐  
- [ ] 工程内存量布局（`res/layout/*.lua`、`vConsole`）冒烟  
- [ ] 运行文档清单检查、`TestLayoutTools` 和相关 Kotlin 单测；静态诊断通过后仍需真机检查视觉、主题和生命周期（命令见维护入口）

---

## 9. 参考文件

```
legacy/app/src/main/java/com/androlua/LuaLayout.kt
legacy/app/src/main/java/com/nekolaska/layout/*.kt
ide/editor/src/main/java/com/nekolaska/layout/LayoutSource.kt
legacy/app/src/main/java/org/luaj/android/loadlayout.kt
legacy/app/src/main/assets/res/doc/module_loadlayout.html
legacy/app/src/main/assets/res/doc/layout_reference.html
```
