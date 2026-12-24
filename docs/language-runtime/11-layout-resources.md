# 布局、资源与文档生成

[开发总览](08-framework.md) · [当前用户手册](../manual/language.md) · [Sora 与 IDE 迁移](12-ide-tools.md)

本页负责 A、B、G 和 E 中的布局提示。目标是让同一份属性定义回答三个问题：布局能否运行、编辑时能提示什么、手册应列出哪些用法。

## 控件与属性

Material 表单的 TextInputLayout 有一个输入槽，接受一个 EditText 兼容子项。布局助手按显式 ID 在外框与输入框之间切换，不把组件内部自动生成的子树列为工程控件。可在外框配置 hint、helperText、error、counterEnabled、counterMaxLength、prefixText、suffixText。ListView 使用 onItemClick 或 onItemLongClick，回调参数为 parent、view、position、id。

[原生布局入口](../manual/language.md#从布局取得真实控件)只在同步实验页开放。ui.loadlayout(layout, views) 复用现有布局解析、主题、渲染和图片装载，完成渲染后向空表一次发布真实 View，页面自行挂载返回根。渲染器和编辑器使用同一 Kind 映射，区分外层滚动根与 ID 指向的容器。原生根与控件方法表不能在同一页面重复挂载。

同步模板顶层的 loadlayout 是同一挂载入口的别名。布局助手按工程配置和草稿展示控件类型、ID 与可复制的引用。复制时采用模板约定的 views 表，用户改名后需相应调整。Lua 关键字 ID 使用下标形式。

`ui.inflate(layout)` 和 `ui.render(layout)` 共享一次挂载。前者由 [WidgetHandles](../../runtime/host/src/main/java/com/nekolaska/ui/WidgetHandles.java) 为有 ID 的节点生成页面局部方法表，方法范围、参数和说明来自 [ViewMethod](../../core/host-contract/src/main/java/com/nekolaska/layout/ViewMethod.java)。Sora 与布局参考读取相同定义。控件对象不跨页传递，不要求 trustedJava。

getText 读取页面快照，setText 先发布新值再向主线程排队。输入框的快照和 onText 共用监听器。写入版本未应用前，旧输入不会覆盖新值。页面关闭后拒绝继续调用。这里只处理页面绑定，不能替代原生 View 的全部方法、同步测量或全局 Activity。

当前 [LayoutSpec](../../core/host-contract/src/main/java/com/nekolaska/layout/LayoutSpec.java) 校验 Column、Row、Box、Text、Button、Input、CheckBox、Switch、Image、PhotoView 和 List。[LayoutTable](../../runtime/host/src/main/java/com/nekolaska/ui/LayoutTable.java) 将 VM 数据转成独立快照，[静态预览](../../ide/editor/src/android/java/com/nekolaska/editor/NeLuaLayoutPreview.kt) 只读取编辑缓冲中的字面量。两者共用 [Android 渲染器](../../runtime/host/src/android/java/com/nekolaska/layout/LayoutRenderer.java)。

可信原生页可从 `loadlayout` 输出表按 ID 取得真实容器，再构造原生控件并 `addView`。例如[原生滑块](../manual/language.md#原生滑块与多方法监听器)中的 Box 属于静态树，SeekBar 由页面持有，静态编辑器只操作 Box 和其声明过的子树。直接构造和从静态布局取得的控件都可按公开方法提示属性与事件。

### 当前实现与后续任务

类布局以 [LayoutClass](../../core/host-contract/src/main/java/com/nekolaska/layout/LayoutClass.java) 的完整类名、控件角色与属性签名为准，依赖范围由 RuntimeProfile 控制。MaterialSwitch、MaterialRadioButton、MaterialAutoCompleteTextView 分别复用开关、复选、输入规则。LinearProgressIndicator 和 CircularProgressIndicator 不接收子项，先设置范围和模式，再写进度。常用属性和单位见[用户手册](../manual/language.md#material-控件与属性)。

[LayoutSpec.Property](../../core/host-contract/src/main/java/com/nekolaska/layout/LayoutSpec.java) 提供可用条件、值校验和单位说明。[布局辅助](../../ide/editor/src/main/java/com/nekolaska/editor/LayoutAssistance.kt) 在单一静态返回表里按控件和父项补全未填写属性。实时警告仅用于 `res/layout/` 下的文件，覆盖不适用属性、值范围和重复 ID。可确定唯一匹配、值合法且目标键未占用时，拼写建议只修改键名。跳过动态布局和计算键。

- [ ] 父容器尺寸默认值已由 Kind.defaultSize 共享给渲染与提示。继续补主题默认值描述。
- [x] Android 层按控件注册创建与赋值逻辑，布局参数由父容器解释。注册表初始化时检查重复及遗漏。
- [ ] 在属性和 ID 诊断基础上增加控件名补全、ID 跨文件引用与光标跳转。
- [x] 从控件与属性定义生成[布局属性参考](../manual/layout-reference.md)，在 JVM 上核对示例和每种父子组合。
- [ ] 按真实页面需求补齐列表复用与状态更新。

| 编辑场景 | 预期结果 |
| --- | --- |
| 在 Row 输入 `ga`，再换成 Box | 前者提示 `gap`，后者不提示 |
| 把 `textColor` 写成 `textColour` | Sora 浮窗指出错误字段并提供可确认的修复 |
| 重复 ID，前面含中文和 emoji | 从第二处跳回首次声明，光标位置准确 |
| 布局里出现函数调用或 require | 预览说明限制，不执行脚本、不发起网络请求、不申请权限 |
| 编辑未保存布局并快速切换文件 | 只显示当前修订的结果，不写盘，不覆盖旧助手草稿 |

### 组件和状态

已有布局表、原生控件和 `ui.update`。下一步按[原生入口与属性约定](26-native-ui.md#共享属性规则)对齐初值和更新语义。在 C2 前验证普通函数组件与[显式单向绑定](26-native-ui.md#更新与销毁契约)，原型尚未实现。列表保留分页和稳定键，重绑、空状态、错误重试与滚动恢复按真实工程推进。

## 资源与图片

本地 AAR 的 AarValues 将可直接转换为 NeLua 字面量的 string、color 和 dimen 按库及限定生成命名分片。IDE 在冻结快照前与工程资源表和 assets 合并，重名报错。内置与独立运行均读取合并后的 ResourceArchive。原始归档只作为编译输入。

原生资源由 resource-linker 共享链接。独立导出在所选模板上分配条目，保留模板 ID 并校验签名后文件。内置运行在 API 30 以上的页面挂载单独的 0x7e 资源包。PhoneBuild 在 ECJ 和 D8 前从本次链接结果生成工程及 AAR 的 R 类，校验依赖引用的字段。样式数组与索引来自同一组已分配属性，避免使用库发布时的临时常量。采用 ARSCLib，未集成完整 AAPT2。

[工程资源用法](../manual/language.md#工程资源)涵盖字符串、颜色、尺寸和图片别名。静态布局使用 `@类型/名称`，页面逻辑可访问 `res.string.title` 等值。以下实现由预览、内置运行和独立 APK 共享。

strings、colors、dimens、images、themes、styles 均支持 `类型.分片.json`。分片名匹配 `[a-z][a-z0-9_-]{0,31}`。同限定目录、同类型按键合并，样式按属性合并。重复定义即报错并指出两个来源文件。原文件路径保留在资源归档中，默认定义定位使用 `ResourceCatalog.defaultSource`，不可从键名拼接主表路径。边界见 [ResourceFragmentsTest](../../runtime/host/src/test/java/com/nekolaska/layout/ResourceFragmentsTest.java)。

- [ResourceCatalog](../../core/host-contract/src/main/java/com/nekolaska/layout/ResourceCatalog.java) 只解析 UTF-8 扁平 JSON。键使用 1–64 位 ASCII 标识符，拒绝重复键、缺少默认值、跨变体更换尺寸单位和非法图片路径。按首选语言地区、语言、默认三级查找，每级先尝试对应夜间值。页面创建时捕获当前配置。
- [ResourceArchive](../../core/host-contract/src/main/java/com/nekolaska/layout/ResourceArchive.java) 将排序后的资源表封装为保留文件 `assets/nelua.values`。单表不超过 64 KiB，最多 128 表、原始数据合计 512 KiB。归档作为一个文件计入[工程快照](09-project-build.md#文件与工程身份)，不改变 Builder 的资源搬运协议。图片仍在 assets 下，不重复封装。没有资源表的工程无需生成归档。
- IDE 预览在后台读取保存的资源表和当前布局缓冲，交付前检查编辑版本。Sora 的候选缓存只用于提示，运行与打包重新读取并校验文件版本。静态布局中可确定的引用按属性类型、单位及各变体值域检查，动态表达式留到运行时。
- [LayoutImages](../../runtime/host/src/android/java/com/nekolaska/layout/LayoutImages.java) 为一次静态渲染持有图片绑定。预览只从当前工程读取普通文件，运行时使用快照或 APK 资源。后台串行解码 PNG、JPEG、WebP。同路径合并，布局内复用最多 16 个路径，优先淘汰未绑定的图片，每张编码数据至多 4 MiB，普通图采样上限 262,144 像素，最多两条 PhotoView 路径可用 1,048,576 像素。工程快照内共享 4 MiB、至多 32 项的解码缓存，按路径与采样规格区分。临时选择图片不跨页缓存。换图时解绑旧目标，关闭时取消任务并拒绝迟到结果。PhotoView 支持双指、双击、拖动和复位。

主题只允许颜色、尺寸别名，样式通过属性白名单校验。每个属性独立回退，显式布局属性优先。见[主题与图片示例](../manual/language.md#布局样式与图片缩放)。ui.theme 在页面原树上重新解析变体并更新变化的属性。ui.update 校验后按 ID 更新部分属性，List 复用分页适配器和行视图。ui.keyedRow 为普通行提供稳定键，ui.showRows(id, 0) 尝试恢复同一页面内的首个可见行和偏移。分页行 ID 按当前分页会话内的绝对位置确定。仍待补字体、高清分块、同帧合并和页面重建后的滚动恢复。

继续用[计数器模板](../../ide/content/src/main/assets/templates/nelua/files/layout.lua.tpl)和[卡片工程](../../samples/lua-cards/README.md)验证。应用启动图标及 APK 遮罩预览由[构建线](09-project-build.md#构建与分发)维护。

### 仍需补齐的界面行为

静态预览和运行时共用 LayoutTheme。未指定前景时，LayoutPalette 按父背景与当前背景合成色选择文字、输入提示、按钮和列表高亮行配色。显式 textColor 优先，例如 Input 设置 `textColor="@color/ink"` 后应在 values-night 提供配套的 ink。背景图、平台光标和系统控件的所有交互状态仍需单独检查。

## 文档同步

| 来源 | 生成或维护的内容 | 如何发现漂移 |
| --- | --- | --- |
| 布局属性定义 | [控件、父项、默认尺寸、属性和资源](../manual/layout-reference.md) | [LayoutReferenceTest](../../runtime/host/src/test/java/com/nekolaska/layout/LayoutReferenceTest.java) 对照当前页面、解析矩阵和示例 |
| [TaskApi](../../language/frontend/src/main/kotlin/com/nekolaska/language/TaskApi.kt) 与宿主注册项 | 名称、参数、返回、错误和异步限制 | 对照补全候选、运行时入口及正反例 |
| [开发者手册](../manual/README.md) 和 [AI 参考](../ai/README.md) | IDE 帮助页、复制内容及搜索目录 | [生成器](../../tools/render-nelua-help.ps1) 的 `-Check`、文档清单和目录可检索测试 |

### 更新布局属性参考

[生成器](../../runtime/host/src/test/java/com/nekolaska/layout/LayoutReference.java) 直接遍历 `LayoutSpec.Kind` 和 `LayoutSpec.Property`，用 `ResourceCatalog` 读取示例样式。新增属性时在生成器的 `example` 中提供一个合法值。由仓库根目录执行下列命令，使用 JDK 21，无需 Android 宿主 JAR。

```powershell
pwsh -File tools/with-test-temp.ps1 ./gradlew.bat :runtime-host:renderLayoutReference
pwsh -File tools/with-test-temp.ps1 ./gradlew.bat :runtime-host:test --tests com.nekolaska.layout.LayoutReferenceTest
```

只有第一条命令写入 Markdown。第二条核对已保存的文档，逐项验证根控件和各父控件下的属性组合，用 JVM 运行示例并交给页面布局解析器。Android 渲染与触摸行为另做设备验证。

这份属性参考独立于两份 IDE 内置帮助页。任务 API 的自动对照仍待补齐。旧版 API 保留在旧文档，不向新版代码助手推荐。
