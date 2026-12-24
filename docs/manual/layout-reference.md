# NeLua 布局属性参考

<!-- 由 :runtime-host:renderLayoutReference 生成，更新方法见本目录 README.md -->

在新工程的 `res/layout/` 下新建一个 Lua 布局，粘贴下面的代码并打开预览。左侧显示“姓名”，右侧的输入框占用剩余宽度。预览、内置运行和导出应用共用这套布局规则。

```lua
return {"Row", padding = 16, gap = 8,
    {"Text", text = "姓名"},
    {"Input", id = "name", hint = "请输入姓名", weight = 1}
}
```

## 控件

布局表第一项是区分大小写的控件名。子项按顺序写在后面，每项也是一张布局表。所有控件都可设置 `id`、`style`、`padding`。

| 控件 | 可放子项 | 除通用属性外可设置的属性 |
| --- | --- | --- |
| `Column` | 是 | `gap`、`background` |
| `Row` | 是 | `gap`、`background` |
| `Box` | 是 | `background` |
| `Text` | 否 | `text`、`textSize`、`bold`、`textColor`、`background`、`enabled` |
| `Button` | 否 | `text`、`textSize`、`bold`、`textColor`、`enabled` |
| `Input` | 否 | `text`、`textSize`、`bold`、`textColor`、`hint`、`singleLine`、`enabled` |
| `CheckBox` | 否 | `text`、`textSize`、`bold`、`textColor`、`checked`、`enabled` |
| `Switch` | 否 | `text`、`textSize`、`bold`、`textColor`、`checked`、`enabled` |
| `Image` | 否 | `background`、`enabled`、`src`、`description`、`scale` |
| `PhotoView` | 否 | `background`、`enabled`、`src`、`description`、`scale` |
| `List` | 否 | `enabled` |

## 控件对象

用 `local views = ui.inflate(layout)` 渲染一次，随后按 ID 访问，例如 `views.name.getText()`。每页只能选择一次 inflate 或 render。方法使用点号，回调不传入 Android View。

| 方法 | 适用控件 | 说明 |
| --- | --- | --- |
| `getText()` | Text、Button、Input、CheckBox、Switch | 读取当前文本快照，返回 String |
| `setText(value)` | Text、Button、Input、CheckBox、Switch | 设置文字并更新快照 |
| `setError(message)` | Text、Button、Input、CheckBox、Switch | 显示错误，传 nil 或空串清除 |
| `requestFocus()` | 全部 | 请求输入焦点 |
| `setEnabled(enabled)` | 全部 | 启用或禁用控件 |
| `setOnClickListener(handler)` | Column、Row、Box、Text、Button、Input、CheckBox、Switch、Image、PhotoView | 绑定无参点击回调，传 nil 解绑 |

## 子项尺寸

下表的属性写在子项上。根控件不能使用这些属性。`match` 填满父容器，`wrap` 按内容测量。显式宽高优先，`weight` 按比例分配主轴的剩余空间。

| 父控件 | 子项可额外设置 | 默认宽 × 高 | 有 `weight` 时默认宽 × 高 |
| --- | --- | --- | --- |
| `Column` | `width`、`height`、`weight` | `match` × `wrap` | `match` × `0` |
| `Row` | `width`、`height`、`weight` | `wrap` × `wrap` | `0` × `wrap` |
| `Box` | `width`、`height` | `wrap` × `wrap` | — |

## 属性值与资源

`id` 必须在布局中唯一，以英文字母或下划线开头，后续可加数字。尺寸直接写整数，单位见表。在 `dimens.json` 中使用带单位的正整数字符串，例如 `"18sp"`。图片路径指向工程内的实际文件。

| 属性 | 值与范围 | Lua 示例值 | 资源与主题引用 | 可写进样式 |
| --- | --- | --- | --- | --- |
| `id` | 标识符（1–64 个字符） | `"title"` | — | — |
| `style` | @style/名称 | `"@style/Heading"` | `@style/名称` | — |
| `padding` | 0–512 dp | `16` | `@dimen/名称`、`?dimen/名称`（dp） | 是 |
| `gap` | 0–512 dp | `8` | `@dimen/名称`、`?dimen/名称`（dp） | 是 |
| `width` | 0–4096 dp 或 match / wrap | `"match"` | `@dimen/名称`、`?dimen/名称`（dp） | 是 |
| `height` | 0–4096 dp 或 match / wrap | `"wrap"` | `@dimen/名称`、`?dimen/名称`（dp） | 是 |
| `weight` | 1–100 | `1` | — | 是 |
| `text` | String | `"标题"` | `@string/名称` | — |
| `textSize` | 1–128 sp | `18` | `@dimen/名称`、`?dimen/名称`（sp） | 是 |
| `bold` | Boolean | `true` | — | 是 |
| `textColor` | #RRGGBB / #AARRGGBB | `"#24354D"` | `@color/名称`、`?color/名称` | 是 |
| `background` | #RRGGBB / #AARRGGBB | `"#FFF4F6FA"` | `@color/名称`、`?color/名称` | 是 |
| `hint` | String | `"请输入姓名"` | `@string/名称` | — |
| `singleLine` | Boolean | `true` | — | — |
| `checked` | Boolean | `false` | — | — |
| `enabled` | Boolean | `true` | — | — |
| `src` | assets/…（PNG / JPEG / WebP） | `"assets/logo.png"` | `@drawable/名称` | — |
| `description` | String | `"应用图标"` | `@string/名称` | — |
| `scale` | fit / crop / center | `"fit"` | — | 是 |

`@` 引用资源，`?` 引用主题别名。在 `res/values/styles.json` 中用 `{"Heading.textSize":"18","Heading.bold":"true"}` 定义样式，在 `Text` 上写 `style = "@style/Heading"`。布局显式赋值优先，合并后的属性仍须适用于当前控件及父项。

未知属性、重复 ID、单位不符或找不到资源时，先按报错路径检查当前控件，再检查父容器和引用的样式。详见[工程资源](language.md#工程资源)和[布局样式与图片缩放](language.md#布局样式与图片缩放)。
