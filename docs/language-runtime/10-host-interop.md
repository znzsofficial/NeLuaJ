# 应用宿主、异步服务与 Java 桥

[开发总览](08-framework.md) · [异步任务契约](04-async.md) · [运行时实现](../../runtime/host/README.md)

原生页先查 [L4 构造、重载与监听器](#l4-与-c1-接续边界)、[属性读取与菜单形参](#原生属性读取与菜单形参)、[C1 系统事件](15-android-pages.md#c1-返回与宿主转发)和 [L5 异步函数组](04-async.md#原生页面的-taskgather)。默认协程页的控件队列与代理归属见下文。

## 页面归属

下表描述默认协程页面。取得 Activity 不改变 Lua 所在线程。第二十一批引入的[原生页](15-android-pages.md#同步页面实验)由 `OwnerLuaPage` 在主线程执行同步入口和可恢复事件，两者的事件调度不能混用。

第十九批提供两种入口。普通页面通过 `ui.setTitle`、`ui.toast` 和 `ui.finish` 投递主线程操作。可信工程可显式调用 `ui.activity()` 取得本页真实 Activity，关闭后不再交付。已有引用不能撤回，使用者负责避免跨页持有。类过滤只约束显式 Java 类解析与原生构造，不拦截已授权对象的反射能力。内置运行和签名进程共享 IDE 的 UID。

`ui.nativeView(parent, id, className)` 复用已挂载布局、控件表和命令队列。只允许公开、具体、带公开 Context 构造器的 View，已声明父节点限 Column、Row、Box，静态和动态节点共用数量上限。检查通过后在主线程构造，后续 ui.text、ui.click 等命令按队列顺序访问。构造错误走页面错误出口。动态对象不会写入已交付的 Lua 布局表。页面重建后须重新创建。

| 所有者 | 保留的能力 | 要拆出的职责 |
| --- | --- | --- |
| 应用 | [LuaRuntime](../../runtime/host/src/main/java/com/nekolaska/modules/LuaRuntime.java) 创建页面与 Worker，共享不可变模块包和类加载器 | 把资源、工程身份、日志和服务注册从具体 LuaApplication 中分离。应用级缓存不持有页面和控件 |
| 页面 | [LuaScreenActivity](../../runtime/host/src/android/java/com/nekolaska/ui/LuaScreenActivity.java) 与 LuaPage 管理当前状态、控件和任务 | 页面上下文持有绑定、权限、导航和可取消请求。Activity 传递 Android 生命周期，服务只接收所需能力 |
| 页面任务 | 同页共享闭包、Table 和 Java 对象身份，按状态串行进入 Lua | 明确暂停、恢复、取消和清理顺序。阻塞 IO 不占用页面执行线程 |
| 独立 Worker | 独立 Lua 状态和模块缓存 | 传递允许复制的数据；拒绝跨状态传递闭包、控件和页面代理 |

[PageRequests](../../runtime/host/src/main/java/com/nekolaska/ui/PageRequests.java) 为子页面、权限、文件选择、导出和外部 Activity 共用一个等待位置，由 PageResults 分配单调递增的请求码。回传时检查类型和编号，取消后不复用旧码。页面不可交互、占用或编号用尽时返回 busy。重建只恢复子页面标识和未取走的标量结果，不恢复旧 Lua 回调或系统对话框请求。

页面冷任务的名称与签名在 [TaskApi](../../language/frontend/src/main/kotlin/com/nekolaska/language/TaskApi.kt) 维护，编译器和 Sora 共享。宿主通过 LuaAsync 创建与 Task.request 相同的请求，AsyncApplicationTest 枚举所有快捷方法对照实际请求键与多返回值。权限同时检查工程声明与安装清单。文件选择交付临时 content URI。PageDocuments 仅允许读取本页最近选择的 16 个不同 URI，file.read 限 UTF-8 文本 256 KiB，ui.image 复用有界图片解码。页面关闭时取消读取并清空许可记录，不持久授权。

入口加载和启动失败仍由宿主终止运行并回传错误。普通控件事件、任务回调和子页失败由当前页面报告，避免一次异常直接关闭整个页面。普通点击按原任务队列交付，队列满时报告拒绝，不保证无限接收。

## 接口与类重写

当前 [TrustedJava](../../runtime/core/src/main/java/org/luajvm/bind/TrustedJava.java) 提供显式 Java 调用和接口代理。[PageJavaContext](../../runtime/core/src/main/java/com/nekolaska/runtime/PageJavaContext.java) 按页面管理代理。底层存在 override 入口，页面宿主仍拒绝普通类和抽象类重写。

[FormEvents](../../runtime/host/src/android/java/com/nekolaska/ui/FormEvents.java) 在主线程管理输入框与开关的监听器，交给页面代理的参数只有字符串快照和布尔值。程序回写不触发变化事件。页面线程在重绑、解绑时释放对应代理的 Lua 引用，其他共享同一闭包的绑定继续有效。

[PageChanges](../../runtime/host/src/main/java/com/nekolaska/host/PageChanges.java) 按绑定 ID 合并待处理的状态变化。一个 ID 至多一个回调执行中、一个最新值待处理。队列饱和后由任务完成通知重新调度，不能用变化回调统计输入次数。解绑后尚未开始的旧回调失效，已开始的回调仍遵循页面任务的取消规则。

| 调用形态 | 当前边界 | 下一步验证 |
| --- | --- | --- |
| 单方法接口和多方法表 | 绑定时检查抽象签名及处理器。多方法表按名分派，同名重载共用函数。原生属性和显式 setter 可绑定同一张表；未注册的默认方法会明确报错 | 评估按完整签名分派和默认方法的 Android 兼容范围 |
| 外部 void 事件 | 按注册实例投递。[java.releaseProxy](../../runtime/core/README.md#页面接口代理) 可分别解除共享闭包的代理，排队事件交付前复核归属 | 设备验证 Activity 重建、事件源注销和迟到事件 |
| 同步返回 | 默认协程页要求正在执行所属状态；原生页在所属主线程进入。需要立即返回值的接口拒绝异步处理器和不匹配的返回类型 | 继续验证重入、异常传播和 Android 触摸事件 |
| 类重写 | [自绘 View 构建期原型](#受控子类首个验证场景)已接通，仅一个固定父类和方法 | 独立安装、通用父类元数据和抽象方法检查尚未完成 |

Java 重载匹配对 Lua 函数优先选择可代理的单抽象方法接口，同分需显式指定签名。单参数、无返回值的实例 `setOn…Listener` 成功替换或清空后释放此前自动创建的代理。显式 `java.proxy` 可能由多个对象共用，仍由调用方管理。嵌套 setter 以最后成功安装或清空的代理为准。原生页的[显式异步事件](15-android-pages.md#原生异步事件的验收约定)在接受事件时固定处理函数，并在启动前复核注册。

**同步回调先于通用 override。** 触摸、长按、测量和绘制都需要即时结果或主线程行为。禁止让 UI 线程等待一个同时等待 UI 的 Lua 任务。无法安全处理的签名应在绑定时明确拒绝。用嵌套 Java 调用、跨页触发、销毁竞态和异常验证。

同步实验由宿主为 View.OnLongClickListener 注册独立接收者，以执行 Android 14 起长按消费后附加的默认触感反馈查询。仅适用于不依赖代理状态、不回调抽象方法的接口默认实现。未注册的接口仍不支持默认方法，不能将额外查询再次分派给 Lua 长按函数。

同步页写入 onClick、onLongClick 时，通过 JavaObject 查找单参数监听器 setter，沿用显式方法调用的单抽象方法转换、绑定所有权和释放逻辑。读取和写入属性继续复用字段与 get/is/set 方法。Sora 根据控件实际拥有的 setter 提示常用简写。未证明存在 setter 的动态成员不承诺可写到原生控件。

### 原生属性读取与菜单形参

[JavaSetterRules](../../core/host-contract/src/main/java/com/nekolaska/rules/JavaSetterRules.java) 共享 `getX`、`isX` 的命名与反算，保留空键与 `class` 特例。[JavaObject](../../runtime/core/src/main/java/org/luajvm/bind/JavaObject.java) 的普通属性读取仍先看字段与同名方法，集合按原规则取键；只有查不到 `getX` 这一方法名才查 `isX`。例如只有 `getX(int)` 时不能假定 `isX()` 会被调用。属性读取的 CharSequence 转 Lua 字符串，显式方法调用保持原规则。

[JavaCatalog](../../ide/editor/src/main/java/com/nekolaska/editor/JavaCatalog.kt) 在受限签名目录内按需建立 getter 索引。原生页输入点号前缀可发现只读属性；已知集合键、静态冲突和不明确的签名不据此推断。实例属性链可继续解析到下一次调用。工程源码定义跳转区分读、写、同名字段与显式方法。静态分析只覆盖目录能证明的签名，不能保证对象非空、动态子类没有遮蔽或复杂源码继承信息完整。

菜单回调参数类型由 [ApplicationNames](../../language/frontend/src/main/kotlin/com/nekolaska/language/ApplicationNames.kt) 的声明元数据提供。使用原稿绑定与 UTF-16 位置，检查顶层同步声明、固定形参数量、全局写入及局部重赋。残句沿用补全恢复结果，不向编译入口放行临时词元。见[定向验收](06-validation.md#l4-属性读取与菜单形参)。

### L4 与 C1 接续边界

原生页优先沿用 `Button(activity)`、`label.text = value`、`label:setText(value)` 与 `button.onClick = function(view) … end`。列表详情样例见 [ProbeL4](../../tests/runtime/pipeline/ProbeL4/main.lua)。

- [JavaIntegral](../../core/host-contract/src/main/java/com/nekolaska/rules/JavaIntegral.java) 共享整数范围和浮点转换成本。`3` 和 `3.0` 的 Lua 标签不同；浮点精度损失或截断的惩罚仍可参与选择。编辑器对已完成的字面量参数排序，不能用排序结果推断唯一返回类型。单签名直接转换与多重载先评分的行为保持独立。
- [JavaSetterRules](../../core/host-contract/src/main/java/com/nekolaska/rules/JavaSetterRules.java) 共享属性名、监听器名和签名形态。静态目录只查看允许的平台类及工程索引，不加载工程代码。简单属性写入按公开字段、普通 setter 的顺序查找；找不到可证实的目标时保留动态行为。赋值只取首值，普通调用末参数仍按 Lua 规则展开。
- 事件简写在同名重载中只考虑单接口参数、固定长度、实例 `void setOn…Listener`。非监听器重载不会干扰 `nil` 解绑。多个接口仍可能产生歧义；显式方法调用保留完整候选。原生页简写仅在接口与处理方法明确时提供回调参数提示，遮蔽、重赋值和使用不明时不推断。

[JavaObject](../../runtime/core/src/main/java/org/luajvm/bind/JavaObject.java) 已缓存绑定方法、访问类别和 getter/setter，[JavaMethod](../../runtime/core/src/main/java/org/luajvm/bind/JavaMethod.java) 复用符合条件的方法包装。一般反射调用经 [InvokeSupport](../../runtime/core/src/main/java/org/luajvm/bind/InvokeSupport.java)。[CompiledJavaCall](../../runtime/core/src/main/java/org/luajvm/bind/CompiledJavaCall.java) 的特化只覆盖部分 JDK 调用。原生页面的 `OWNER_AUTO` 有主线程限制，[首批测量](06-validation.md#l4-原生列表与动态桥)显示缓存命中后，重载选择仍有成本。值域、精度及接口归属均可能影响选择，暂不缓存重载结果，未新增受守卫直调。

[C1 返回](15-android-pages.md#注册与消费)和[菜单](15-android-pages.md#菜单与工具栏事件)同步分派。[PageController.onActivityResult](../../runtime/host/src/android/java/com/nekolaska/ui/PageController.java) 按类型与请求码区分[外部 Activity](15-android-pages.md#通用外部-activity-结果)、导出、文档选择和工程子页。权限结果走 `onRequestPermissionsResult`。这些请求共用页面结果槽，组合等待不会增加槽位。

### 受控子类首个验证场景

**L4 实验，已做[内置交互与导出编译对照](06-validation.md#l4-受控绘制-view)。** [ProbeDraw](../../tests/runtime/pipeline/ProbeDraw/main.lua) 用第一行实验注释指定工程类名和绘制方法。Lua 调用 `MeterView(activity, function(view, canvas) … end)`，通过 `invalidate()` 请求重绘。此入口用于验证单个场景，未纳入稳定语言、AI 契约和自动补全，不冻结 `override` 或 `super` 语法。

- [DrawViewContract](../../core/host-contract/src/main/java/com/nekolaska/rules/DrawViewContract.java) 只接受 `main.lua` 首行、带包名的合法工程类、Android SDK 的 `View(Context)` 与 `onDraw(Canvas)`。由 IDE 快照与 PhoneBuild 分别检查，构建模式另存 owner 标志，避免把 `jvmModules: []` 误当作协程页。缺少信任、非原生页、非法签名和同名类拒绝生成。只固定这一组 SDK 描述符，尚未统一 JavaCatalog、JavaPlatformTypes 和依赖来源。
- [DrawViewEmitter](../../compiler/android/src/hybrid/java/com/nekolaska/compiler/DrawViewEmitter.java) 直接发射 Java 8 Class。公开 final 子类构造器先调用父构造器，每次进入 protected `onDraw` 先调用父方法一次。类随工程类进入 D8、`nelua.classes`、代码摘要和同一轮加载器。Lua 入口仍由 VM 执行。内部无 D8 版明确失败。
- [ViewFrame](../../runtime/host/src/android/java/com/nekolaska/ui/ViewFrame.java) 防止绘制回调重入，成对保存和恢复画布。`Painter` 使用 `SynchronousCallback`，同步桥禁止挂起和延迟排队，解绑随页面关闭。普通 `BiConsumer` 仍允许异步事件，不能替代 Painter。Canvas 只在本次回调期间有效，可信工程不得保存或交给异步代码。代理约束无法阻止用户自行保存对象。
- 后续把同一工程纳入独立安装和升级测试。验证前保留工程 Java 对照，暂不扩大到 Adapter、任意父类、触摸覆写或动态生成。扩大范围时按以下条件复核：

1. 在构建期确定可访问父类、构造器、一个可重写实例方法和明确的父类调用目标。先验证描述符、生成类名、DEX 归属、重复类与类加载器边界。元数据保留 SDK、Runtime、工程依赖来源，IDE 分析不执行用户代码。
2. 比较构造时机、父方法调用次数、同步回调、异常定位、页面销毁和重建。拒绝非法覆写、挂起式同步回调和未受支持的签名；缺少生成能力时给出明确诊断。保留原生页面 VM 语义及权限隔离。
3. 用同一工程检查内置与独立应用，明确哪些构建路径需要 D8。验证通过后再评估列表 Adapter 的抽象方法集、复用和解绑。若成本或兼容性不合适，保留工程 Java 对照并记录阻塞点，不推迟 C2/C3。

[JavaCallRules.Owner](../../core/host-contract/src/main/java/com/nekolaska/rules/JavaCallRules.java) 的六个 JDK 类型限定受守卫直调；动态桥、编辑器候选和可继承父类各有适用范围。保留按实参值选择重载的语义。下面是早期迁移样本和扩展条件。

1. 统一构造器、字段和方法候选的可见性、参数数量、数值转换及精确签名规则。IDE 静态分析共享判定规则，禁止执行工程代码。同步补齐数组、集合、对象身份和类加载器隔离测试。
2. 以 [ChatUI](../../legacy/app/src/main/assets/mods/agent/ChatUI.lua) 的滚动监听器与 [LayoutEditSession](../../legacy/app/src/main/assets/activities/layouthelper/LayoutEditSession.lua) 的 FrameLayout 为迁移样本。检查父构造器、重载、抽象方法完整性、返回值和父类调用。拒绝 final 类以及 final、private、static 方法重写。
3. 静态可确定的声明优先评估构建期生成。动态生成需另测类加载、缓存失效和资源释放。待调用约定稳定后再接入 Sora 方法列表、实现模板和签名诊断。`override`、`self`、`super` 的具体写法尚未定案。

## 任务与数据

| 现有入口 | 后续范围 | 失败样例 |
| --- | --- | --- |
| [PageTasks](../../runtime/host/src/main/java/com/nekolaska/host/PageTasks.java)、[原生页事件](../../runtime/host/README.md#原生页面事件) | 已有 `Task.delay` 和 [task、xTask 迁移路径](04-async.md#从-task-和-xtask-迁移页面脚本)。周期、防抖和节流按需评估 | 取消时已排队、正在 IO、即将交付，均不得重复通知 |
| [HttpRequests](../../runtime/host/src/main/java/com/nekolaska/http/HttpRequests.java) | 保留已支持的 GET 与可恢复错误。仅对允许重试的请求重试，再评估上传、下载和流式响应 | 断网、超时、关闭响应体、重试期间离页。失败后页面仍可操作 |
| JSON | 确定 null 与 nil、空数组与空对象、大整数、深度限制、循环和错误位置 | 往返不丢字段或精度，非法输入不导致页面结束 |
| [LuaHost](../../runtime/host/src/android/java/com/nekolaska/ui/LuaHost.java) 与 [ProjectText](../../runtime/host/src/main/java/com/nekolaska/ui/ProjectText.java) | 区分只读工程资源、应用私有文件、键值存储与用户授权文档 | 路径越界、撤销授权、写入失败和取消。保留旧数据，避免中断已开始的提交 |

优先用 JVM 验证数据和调度契约。涉及 Android 主线程、权限或控件行为时，和[真实页面迁移](12-ide-tools.md#迁移顺序)一起验证。
