package com.nekolaska.layout;

import com.nekolaska.layout.LayoutSpec.Kind;
import com.nekolaska.layout.LayoutSpec.Property;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Map;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Test-side documentation generator. Depends only on the same schema used by the renderer. */
public final class LayoutReference {
    private LayoutReference() {}

    static final String EXAMPLE = """
            return {"Row", padding = 16, gap = 8,
                {"Text", text = "姓名"},
                {"Input", id = "name", hint = "请输入姓名", weight = 1}
            }
            """;
    static final String STYLE = "{\"Heading.textSize\":\"18\",\"Heading.bold\":\"true\"}";

    // Illustrations only. The parser, never this switch, determines where each value works.
    static Object example(Property property) {
        return switch (property) {
            case id -> "title";
            case style -> "@style/Heading";
            case padding -> 16;
            case gap -> 8;
            case width -> "match";
            case height -> "wrap";
            case weight -> 1;
            case text -> "标题";
            case textSize -> 18;
            case bold, singleLine, enabled -> true;
            case textColor -> "#24354D";
            case background -> "#FFF4F6FA";
            case hint -> "请输入姓名";
            case checked -> false;
            case src -> "assets/logo.png";
            case description -> "应用图标";
            case scale -> "fit";
        };
    }

    private static EnumSet<Property> allowed(Kind kind, Kind parent) {
        var fields = EnumSet.allOf(Property.class);
        fields.removeIf(property -> !property.allowed(kind, parent));
        return fields;
    }

    // The compact parent table is only valid while each container adds the same
    // fields to every child. Refuse to hide a future child-specific restriction.
    private static EnumSet<Property> extra(Kind parent) {
        EnumSet<Property> extra = null;
        for (Kind kind : Kind.values()) {
            var fields = allowed(kind, parent);
            var base = allowed(kind, null);
            if (!fields.containsAll(base))
                throw new IllegalStateException(parent + " restricts " + kind + " fields");
            fields.removeAll(base);
            if (extra != null && !fields.equals(extra))
                throw new IllegalStateException(parent + " requires per-child layout documentation");
            extra = fields;
        }
        return extra;
    }

    private static String names(EnumSet<Property> fields) {
        return fields.isEmpty() ? "—" : fields.stream().map(p -> "`" + p + "`").collect(Collectors.joining("、"));
    }

    private static String size(Kind parent, int weight) {
        return "`" + parent.defaultSize(true, weight) + "` × `" + parent.defaultSize(false, weight) + "`";
    }

    private static String references(Property property) {
        String type = property.resourceType();
        if (type == null) return "—";
        String theme = "?" + type + "/名称";
        String alias = type.equals(Property.referenceType(theme)) ? "、`" + theme + "`" : "";
        String unit = property.resourceUnit();
        return "`@" + type + "/名称`" + alias + (unit == null ? "" : "（" + unit + "）");
    }

    // Styles have a narrower contract than layout tables. Probe the public parser
    // with each valid literal instead of maintaining another allowlist.
    private static boolean inStyle(Property property, Object value) {
        String json = "{\"Sample." + property + "\":\"" + value + "\"}";
        try {
            var catalog = ResourceCatalog.parse(Map.of("res/values/styles.json", json.getBytes(UTF_8)));
            return value.equals(catalog.style("@style/Sample", "", false).get(property.name()));
        } catch (IllegalArgumentException rejected) {
            return false;
        }
    }

    static String render() {
        var common = EnumSet.allOf(Property.class);
        for (Kind kind : Kind.values()) common.retainAll(allowed(kind, null));
        var page = new StringBuilder("""
                # NeLua 布局属性参考

                <!-- 由 :runtime-host:renderLayoutReference 生成，更新方法见本目录 README.md -->

                在新工程的 `res/layout/` 下新建一个 Lua 布局，粘贴下面的代码并打开预览。左侧显示“姓名”，右侧的输入框占用剩余宽度。预览、内置运行和导出应用共用这套布局规则。

                ```lua
                """).append(EXAMPLE).append("""
                ```

                ## 控件

                布局表第一项是区分大小写的控件名。子项按顺序写在后面，每项也是一张布局表。所有控件都可设置""")
                .append(' ').append(names(common)).append("。\n\n")
                .append("| 控件 | 可放子项 | 除通用属性外可设置的属性 |\n| --- | --- | --- |\n");
        for (Kind kind : Kind.values()) {
            var fields = allowed(kind, null);
            fields.removeAll(common);
            page.append("| `").append(kind).append("` | ").append(kind.container() ? "是" : "否")
                    .append(" | ").append(names(fields)).append(" |\n");
        }
        page.append("""

                ## 控件对象

                用 `local views = ui.inflate(layout)` 渲染一次，随后按 ID 访问，例如 `views.name.getText()`。每页只能选择一次 inflate 或 render。方法使用点号，回调不传入 Android View。

                | 方法 | 适用控件 | 说明 |
                | --- | --- | --- |
                """);
        for (ViewMethod method : ViewMethod.values()) {
            var kinds = EnumSet.allOf(Kind.class);
            kinds.removeIf(kind -> !method.allowed(kind));
            String scope = kinds.size() == Kind.values().length ? "全部" :
                    kinds.stream().map(Kind::name).collect(Collectors.joining("、"));
            page.append("| `").append(method.signature).append("` | ").append(scope)
                    .append(" | ").append(method.detail).append(" |\n");
        }
        page.append("""

                ## 子项尺寸

                下表的属性写在子项上。根控件不能使用这些属性。`match` 填满父容器，`wrap` 按内容测量。显式宽高优先，`weight` 按比例分配主轴的剩余空间。

                | 父控件 | 子项可额外设置 | 默认宽 × 高 | 有 `weight` 时默认宽 × 高 |
                | --- | --- | --- | --- |
                """);
        for (Kind kind : Kind.values()) if (kind.container()) {
            var fields = extra(kind);
            page.append("| `").append(kind).append("` | ").append(names(fields))
                    .append(" | ").append(size(kind, 0)).append(" | ")
                    .append(fields.contains(Property.weight) ? size(kind, 1) : "—").append(" |\n");
        }
        page.append("""

                ## 属性值与资源

                `id` 必须在布局中唯一，以英文字母或下划线开头，后续可加数字。尺寸直接写整数，单位见表。在 `dimens.json` 中使用带单位的正整数字符串，例如 `"18sp"`。图片路径指向工程内的实际文件。

                | 属性 | 值与范围 | Lua 示例值 | 资源与主题引用 | 可写进样式 |
                | --- | --- | --- | --- | --- |
                """);
        for (Property property : Property.values()) {
            Object value = example(property);
            if (!property.accepts(value)) throw new IllegalStateException("Invalid example for " + property);
            String literal = value instanceof String ? "\"" + value + "\"" : value.toString();
            page.append("| `").append(property).append("` | ").append(property.detail)
                    .append(" | `").append(literal).append("` | ").append(references(property))
                    .append(" | ").append(inStyle(property, value) ? "是" : "—").append(" |\n");
        }
        return page.append("""

                `@` 引用资源，`?` 引用主题别名。在 `res/values/styles.json` 中用 `%s` 定义样式，在 `Text` 上写 `style = "@style/Heading"`。布局显式赋值优先，合并后的属性仍须适用于当前控件及父项。

                未知属性、重复 ID、单位不符或找不到资源时，先按报错路径检查当前控件，再检查父容器和引用的样式。详见[工程资源](language.md#工程资源)和[布局样式与图片缩放](language.md#布局样式与图片缩放)。
                """.formatted(STYLE)).toString();
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 1) throw new IllegalArgumentException("Expected output Markdown file");
        Files.writeString(Path.of(args[0]), render(), UTF_8);
    }
}
