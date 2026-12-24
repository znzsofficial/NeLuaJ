# 原生页面入口与响应式布局

2026-12-24 设计决策，供下一轮开发使用。**`LuaDrawable`、`screen.state`、`screen.bind` 均未在新版交付。** 当前可运行示例见[语言手册](../manual/language.md#原生绘制与主题取色)。本页定义设计与验收条件；执行顺序只看[路线图](../DEVELOPMENT_ROADMAP.md#当前工作顺序)。

目标是让熟悉 AndroLua 的人可以直接写 Android 控件，也可以在同一个布局表里选择性绑定几项属性。原生命令、布局表、函数组件共用真实 View、同一份属性规则和页面生命周期。无需引入 Compose、JSX、虚拟树或第三执行后端。工作范围是用户应用的宿主 API，IDE 自身的界面设计保持现状。

## 原生入口收整

**第一批的交付物：一个能直接使用的 `LuaDrawable` 入口、一份按宿主划分的接口对照、原生与协程页的兼容反例。** 只改变推荐写法、候选排序和明确重复的内部实现。旧名称仍可查、可补全、可运行。没有调用证据和迁移路径时保留原实现。

| 用途 | 新原生页首选 | 兼容边界 |
| --- | --- | --- |
| 创建与挂载 | 原生类、`loadlayout(layout, views)` 后自行挂载，或 `screen.show(layout)` | `ui.render`、`ui.inflate`、`ui.loadlayout` 保留各自的返回值、快照与线程语义；一个页面只选一条根挂载路径 |
| 操作控件 | `view.text`、`view.enabled`、`view.onClick`、原生方法 | 按 ID 调用的 `ui.text`、`ui.enabled`、`ui.click`、`ui.update` 等继续服务历史工程与协程页；保留异步投递、事件解除和错误处理 |
| 页面 | `activity`、`screen.title`、`theme.color` 和正常的页面回调 | `ui.activity()`、`ui.setTitle`、`ui.themeColor`、`ui.finish` 等继续保留；切换页面后不能复用旧 Activity |
| 绘制 | 拟增加 `LuaDrawable(fn)`；现有 `ui.drawable(fn)` 已可用 | 共享 [PageDrawable](../../runtime/host/src/android/java/com/nekolaska/ui/PageDrawable.java)，两个入口的参数顺序不同，禁止无条件别名替换 |
| 旧建树与列表 | 新控件优先原生构造；既有列表继续使用已有分页与稳定键 | `ui.root/group/button/label/mount` 等停止扩张。`ui.row/keyedRow/showRows/pages/commitRows` 保留到真实替代完成，回归 [lua-cards](../../samples/lua-cards/README.md) |
| 图片、主题、无障碍 | 直接操作可用的原生能力，保留宿主管理的服务 | 资源解析、选图授权、后台解码、回收、主题变体、播报等不能仅靠替换一个 setter 移除 |

核对 [LuaUi](../../runtime/host/src/android/java/com/nekolaska/ui/LuaUi.java)、[PageEnvironment](../../runtime/host/src/android/java/com/nekolaska/ui/PageEnvironment.java)、[PageController](../../runtime/host/src/android/java/com/nekolaska/ui/PageController.java)、[契约](../ai/api.json)、补全和模板。当前契约有 27 条 `ui.*`，其中 24 条跨两种页面，3 条原生页专用。实际 Java 公开方法更多，契约数不等于可调用面。新建工程的五套模板已经使用原生入口，不为迁移重复改写。逐项确认同名局部变量、同名模块和动态调用，不能用文本替换批量改用户工程。

### 绘制入口

目标写法（待实现）：

```lua
local badge = LuaDrawable(function(canvas, paint, width, height)
    paint:setColor(0xFF2962FF)
    canvas:drawCircle(width / 2, height / 2, height / 3, paint)
end)
views.submit:setBackground(badge)
badge:invalidateSelf()
```

- 原生页按现有 `loadlayout` 的信任与线程边界注册 `LuaDrawable`。这是为迁移保留的便捷构造入口，不引入通用控件全局变量。允许旧式 `function(c, p)` 忽略后两参；视为常见用法兼容，不能承诺所有 Legacy 行为。尺寸取当前 Drawable 的 bounds，局部坐标从零开始。
- 每个实例持有一个可复用的绘图 Paint。与透明度及滤镜使用的内部图层 Paint 分开；不同实例不共享。保留 `ui.drawable(function(canvas, width, height) … end)` 三参语义。不得按回调形参数猜协议。宿主现有实现无需生成 DEX；[自定义 View 实验](10-host-interop.md#受控子类首个验证场景)仍需 D8，两者用途不同。
- 复用同步代理、重入保护及画布保存与恢复，禁止挂起或异步处理借用的画布，保留源码定位。关页销毁代理与闭包，迟到调用不重入旧页面。先保证 `setBackground`，再验证原生属性赋值；布局表能否接受 Drawable 对象须独立检查，不能扩大静态预览执行权限。
- 首批验收：原生 Lite 纯 VM 下，同一页并列测试两参、四参、原三参；两个 Drawable 不串色，重绘复用各自画笔。检查非零 bounds、透明度、异常后恢复、异步拒绝、关页及重开，协程页原接口仍可用。补齐可证实的 IDE 形参提示、光标帮助、迁移手册与 API 契约。若要拆旧库，先按独立职责提取并保留转发，避免一次搬迁整个 `LuaUi`。

## 共享属性规则

以 `TextView.text` 与 `View.enabled` 为首批纵向用例。先把类型身份、声明来源、父类、成员名、描述符、可见性、实例或静态、可写性与转换约束放到 `core/host-contract` 的只读描述中。复用 [JavaSetterRules](../../core/host-contract/src/main/java/com/nekolaska/rules/JavaSetterRules.java) 和 [JavaIntegral](../../core/host-contract/src/main/java/com/nekolaska/rules/JavaIntegral.java)，避免为每种控件复制一份 setter 逻辑。

1. 用 [JavaCatalog](../../ide/editor/src/main/java/com/nekolaska/editor/JavaCatalog.kt)、工程源码声明和依赖索引提供候选。工程类只查元数据；缺少 SDK、权限、档位或声明时保留未知。不同工程、版本和加载器的同名类不得混用。完整 Java 平台替换继续按[平台计划](25-java-platform.md)单独评估。
2. 分清布局属性转换与动态 Java 调用。布局文本、资源引用与 `setText(int)` 不是同一种输入。初值和后续绑定写入应遵守同一条布局规则。静态可证时给出诊断；动态值保留运行时评分与权限检查，不缓存依赖实参数值的重载赢家。
3. 验收同一组初始值与更新值：字符串、布尔、空值、数字边界、资源 ID、不可见成员、同名重载、错误类型。对照 IDE 提示、实际设置结果和异常位置。首批不要求整个 `JavaTypeIndex`、编译直调或所有历史词法消费者完成。

## 推荐的响应式写法

**拟定入口：`screen.state(initial)` 和 `screen.bind(fn)`。** 局部别名让布局表短一些，避免新增 `state`、`bind` 全局名，也不占用用户的 `require("reactive")` 模块路径。首版只在可信原生页面使用；既有无绑定布局的行为保持不变。下面是设计样稿，不能直接在当前包运行。

```lua
import "android.widget.LinearLayout"
import "android.widget.TextView"
import "android.widget.Button"

local state, bind = screen.state, screen.bind

local function Counter(initial)
    local count = state(initial)
    return {
        LinearLayout, orientation = "vertical",
        { TextView, text = bind(function() return tostring(count.value) end) },
        { Button, text = "增加", onClick = function()
            count.value = count.value + 1
        end }
    }
end

screen.show({LinearLayout, orientation = "vertical", Counter(0), Counter(10)})
```

普通 Lua 函数接收参数或属性表并返回布局表。每次构造产生独立闭包和状态，刷新时只重算绑定。首版坚持显式 `bind`，避免把普通表、事件函数、原生对象或资源值误判为订阅。保留 `loadlayout(layout, views)` 与手动调用；入口直接 `return` 布局表不自动挂载。箭头函数可作为已支持表达式的简写，示例不依赖新的赋值箭头、插值或编译器特例。

## 更新与销毁契约

实现归 `runtime/host`。依赖跟踪与批处理可用纯 JVM 假目标测试；Android 适配只负责页面调度、挂载和属性提交。不改普通 Table、元表、Lua VM 指令或 AOT 默认策略。

1. **作用域。** 状态与订阅属于单次页面会话，禁止跨 Globals 使用。父页面、子页面和重建页面互相隔离。普通 Table 内部写入不触发更新；替换对象才触发。标量按 Lua 值比较，对象按身份比较，避免触发自定义 `__eq`。不隐式深度观察。
2. **首次挂载。** 在 [LayoutTable](../../runtime/host/src/main/java/com/nekolaska/ui/LayoutTable.java) 快照前识别显式绑定，计算初值并保留目标节点与属性。经过 [LayoutState](../../runtime/host/src/main/java/com/nekolaska/ui/LayoutState.java) 和原布局校验，真实 View 创建成功后才发布订阅。挂载失败释放临时引用，不能污染下一次挂载。静态预览永不执行表达式，只有动态字段无法预览时保留其它可确定内容。
3. **收集依赖。** 每次同步求值只跟踪实际读取的状态。分支切换时替换依赖集合。禁止挂起、写状态、递归求值和返回任务；失败报告原 Lua 位置。更新失败保留最后一次成功的属性与依赖，允许下一次合法写入恢复，避免自动无限重试。初值失败直接拒绝挂载。
4. **批量更新。** 同一轮 Lua 执行内写入立即可读，按目标属性合并失效。最外层事件结束或 `await` 挂起后，在页面所属线程安全提交；恢复后另算一轮。不等整个异步任务结束才刷新加载状态。同一 Globals 串行，嵌套回调不重入提交。变化后又回到原值时跳过无效写入，限制事件反馈造成的循环。
5. **命令式混用。** 非绑定属性自由赋值。首版绑定属性由状态负责；手动写入不移除订阅，下一次依赖变化时以绑定值为准。若目标可能被外部修改，先核对当前属性，不能只比较上次计算值。首批只覆盖非编辑文本与按钮启用状态，避免覆盖输入法组合文本、选区或撤销历史。
6. **关页。** [OwnerLuaPage](../../runtime/host/src/main/java/com/nekolaska/host/OwnerLuaPage.java) 与 [PageSession](../../runtime/host/src/android/java/com/nekolaska/ui/PageSession.java) 管理生命周期。关闭开始即停止接收 UI 更新，允许既有任务按序清理，释放订阅、排队记录、Lua 根和 View 引用。迟到事件按会话身份丢弃。重建默认重新创建状态，持久化另议。

## 验收与停止条件

| 场景 | 必须看到的结果 |
| --- | --- |
| 两个计数器 | 点击其中一个只更新对应文本，另一个不重算；根、控件和监听器身份不变 |
| 合并和动态分支 | 同轮四次写入只提交最后值；切换依赖后旧状态不触发刷新；相同值不重复设置 |
| 异步刷新 | `loading` 同时管理按钮文案和可用性；等待中显示进度，完成、失败、超时和取消后恢复，离页不回写 |
| 反例 | 拒绝异步绑定、求值写入、循环、非法属性和跨页状态；检查定位、恢复、销毁与再次进入 |
| C2 对照 | 同一份数据和控件分别用命令式与绑定实现。记录代码量、重复 setter、重算次数、页面首次可交互、状态变化到显示、分配和关页残留；分开记录冷启动、热跑和设备 |

首版以 Lite 原生页纯 VM 为基线，不要求生成用户 DEX。若试验需要重建整页、破坏旧接口或造成无法控制的更新循环，保留命令式 C2 样例并暂停推广。按实际用例再评估 `computed`、带清理的 `effect`、显式解绑、条件挂载、输入双向绑定、按 key 的列表、页面重建恢复及 `State<T>` 类型提示。完整自动重组、隐式深度追踪和编译器注入均未排期。
