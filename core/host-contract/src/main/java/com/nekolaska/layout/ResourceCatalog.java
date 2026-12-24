package com.nekolaska.layout;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Immutable project resources. Configuration is chosen per lookup, not captured at build time. */
public final class ResourceCatalog {
    public static final int MAX_FILE = 65536, MAX_TOTAL = 524288;
    private static final Pattern PATH = Pattern.compile(
            "res/values((?:-[a-z]{2,3}(?:-[A-Z]{2})?)?(?:-night)?)/(strings|colors|dimens|images|themes|styles)" +
            "(?:\\.([a-z][a-z0-9_-]{0,31}))?\\.json");
    private static final Pattern KEY = Pattern.compile("[A-Za-z_][A-Za-z_0-9]{0,63}");
    private static final Pattern COLOR = Pattern.compile("#[a-fA-F0-9]{6}(?:[a-fA-F0-9]{2})?");
    private static final Pattern DIMEN = Pattern.compile("[1-9][0-9]{0,9}(dp|sp)");
    private static final Pattern STYLE_NUMBER = Pattern.compile("[0-9]{1,4}");
    private final Map<String,Entry> entries = new TreeMap<>();
    private final Map<String,Map<LayoutSpec.Property,Entry>> styles = new TreeMap<>();
    private final Set<String> names = new TreeSet<>();
    private int fragments;

    private record Variant(String path, Object value) {}

    private static final class Entry {
        final Map<String,Variant> variants = new LinkedHashMap<>();
        final String path, unit;
        Entry(String path, String unit) {
            this.path = path;
            this.unit = unit;
        }

        Object match(String qualifier, boolean night) {
            Variant value = night ? variants.get(qualifier + "-night") : null;
            if (value == null) value = variants.get(qualifier);
            return value != null ? value.value() : null;
        }

        void add(String qualifier, String file, String key, Object value, Strings json) {
            Variant first = variants.putIfAbsent(qualifier, new Variant(file, value));
            if (first != null) throw json.error("重复资源 " + key +
                    (file.equals(first.path()) ? "" : "，与 " + first.path() + " 冲突"));
        }

        void requireDefault(String ref) {
            if (!variants.containsKey(""))
                throw new IllegalArgumentException(path + "：缺少默认资源 " + ref);
        }
    }

    private ResourceCatalog() {}

    public static boolean accepts(String path) { return path != null && PATH.matcher(path).matches(); }

    public static ResourceCatalog parse(Map<String,byte[]> files) {
        if (files.size() > ResourceArchive.MAX_FILES) throw new IllegalArgumentException("资源表超过 128 个");
        ResourceCatalog catalog = new ResourceCatalog();
        int remaining = MAX_TOTAL;
        // Check primary tables first. A fragment never overrides a definition in another file.
        List<String> ordered = new ArrayList<>(files.keySet());
        ordered.sort(Comparator.comparingInt((String p) -> p.indexOf('.') == p.lastIndexOf('.') ? 0 : 1)
                .thenComparing(Comparator.naturalOrder()));
        for (String path : ordered) {
            Matcher match = PATH.matcher(path);
            if (!match.matches()) throw new IllegalArgumentException(path + "：无效的资源路径");
            if (match.group(3) != null) catalog.fragments++;
            byte[] data = files.get(path);
            if (data == null || data.length > MAX_FILE || (remaining -= data.length) < 0)
                throw new IllegalArgumentException(path + "：资源文件缺失或超过大小限制");
            try {
                String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
                catalog.read(path, match, new Strings(text));
            } catch (CharacterCodingException e) {
                throw new IllegalArgumentException(path + "：需要 UTF-8", e);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(path + "：" + e.getMessage(), e);
            }
        }
        catalog.checkLinks();
        catalog.names.addAll(catalog.entries.keySet());
        catalog.names.addAll(catalog.styles.keySet());
        return catalog;
    }

    // Keep the graph acyclic: styles -> theme tokens -> ordinary resources.
    // Check all qualifiers even if this device never selects them.
    private void checkLinks() {
        entries.forEach((ref, entry) -> {
            entry.requireDefault(ref);
            if (!ref.startsWith("?")) return;
            String unit = themeUnit(entry.variants.get(""));
            for (Variant alias : entry.variants.values()) {
                if (!Objects.equals(themeUnit(alias), unit))
                    throw new IllegalArgumentException(alias.path() + "：" + ref + " 尺寸单位不一致");
            }
        });
        Set<String> checked = new HashSet<>();
        styles.forEach((style, fields) -> fields.forEach((property, entry) -> {
            String key = style + "." + property;
            entry.requireDefault(key);
            for (Variant variant : entry.variants.values()) {
                Object value = variant.value();
                if (value instanceof String ref && LayoutSpec.Property.referenceType(ref) != null &&
                        checked.add(property + ":" + ref)) {
                    try { validate(ref, property); }
                    catch (IllegalArgumentException e) {
                        throw new IllegalArgumentException(variant.path() + "：" + key + " " + e.getMessage(), e);
                    }
                }
            }
        }));
    }

    private String themeUnit(Variant alias) {
        try { return require((String) alias.value()).unit; }
        catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException(alias.path() + "：" + failure.getMessage(), failure);
        }
    }

    private void read(String path, Matcher match, Strings json) {
        String qualifier = match.group(1);
        String type = switch (match.group(2)) {
            case "strings" -> "@string/";
            case "colors" -> "@color/";
            case "dimens" -> "@dimen/";
            case "images" -> "@drawable/";
            case "themes", "styles" -> match.group(2);
            default -> throw new AssertionError();
        };
        json.expect('{');
        if (!json.take('}')) {
            do {
                String key = json.string();
                json.expect(':');
                String raw = json.string(), ref = type + key;
                if (type.equals("themes") || type.equals("styles")) {
                    int dot = key.indexOf('.');
                    if (dot < 1 || !KEY.matcher(key.substring(0, dot)).matches() ||
                            !KEY.matcher(key.substring(dot + 1)).matches()) throw json.error("无效的资源键 " + key);
                    String group = key.substring(0, dot), field = key.substring(dot + 1);
                    if (type.equals("styles")) {
                        LayoutSpec.Property property = LayoutSpec.Property.named(field);
                        Object literal = styleValue(property, raw, key, json);
                        Entry style = styles.computeIfAbsent("@style/" + group,
                                ignored -> new EnumMap<>(LayoutSpec.Property.class))
                                .computeIfAbsent(property, ignored -> new Entry(path, null));
                        style.add(qualifier, path, key, literal, json);
                        continue;
                    }
                    ref = "?" + group + "/" + field;
                    if (!(group.equals("color") || group.equals("dimen")) || !raw.startsWith("@" + group + "/"))
                        throw json.error(key + " 需要同类颜色或尺寸引用");
                } else if (!KEY.matcher(key).matches()) throw json.error("资源名称无效");
                Object value = raw;
                String unit = null;
                if (type.equals("@dimen/")) {
                    Matcher size = DIMEN.matcher(raw);
                    if (!size.matches()) throw json.error(ref + " 需要正整数 dp 或 sp");
                    unit = size.group(1);
                    long amount = Long.parseLong(raw.substring(0, raw.length() - 2));
                    if (amount > Integer.MAX_VALUE) throw json.error(ref + " 尺寸过大");
                    value = (int) amount;
                } else if (type.equals("@color/") && !COLOR.matcher(raw).matches()) {
                    throw json.error(ref + " 需要 #RRGGBB 或 #AARRGGBB");
                } else if (type.equals("@drawable/") && !ImageAsset.valid(raw)) {
                    throw json.error(ref + " 需要有效的 assets/ 图片路径");
                }
                Entry entry = entries.get(ref);
                if (entry == null) entries.put(ref, entry = new Entry(path, unit));
                if (!Objects.equals(unit, entry.unit)) throw json.error(ref + " 尺寸单位不一致");
                entry.add(qualifier, path, ref, value, json);
            } while (json.take(','));
            json.expect('}');
        }
        if (json.peek() != -1) throw json.error("资源对象后存在多余文本");
    }

    private static Object styleValue(LayoutSpec.Property property, String raw, String key, Strings json) {
        if (property == null) throw json.error("未知属性 " + key);
        switch (property) {
            case padding, gap, width, height, weight, textSize, bold, textColor, background, scale -> {}
            default -> throw json.error("不支持的样式属性 " + key);
        }
        if (LayoutSpec.Property.referenceType(raw) != null || property.accepts(raw)) return raw;
        if (raw.equals("true") || raw.equals("false")) {
            Boolean value = Boolean.valueOf(raw);
            if (property.accepts(value)) return value;
        } else if (STYLE_NUMBER.matcher(raw).matches()) {
            Integer value = Integer.valueOf(raw);
            if (property.accepts(value)) return value;
        }
        throw json.error(key + " 需要 " + property.detail);
    }

    public Set<String> references() { return Collections.unmodifiableSet(names); }

    public int fragmentCount() { return fragments; }

    /** Stable default definition for editor navigation. A composite style may span several files. */
    public String defaultSource(String ref) {
        Entry entry = entries.get(ref);
        if (entry != null) return entry.variants.get("").path();
        Map<LayoutSpec.Property,Entry> fields = styles.get(ref);
        if (fields == null) return null;
        return fields.values().iterator().next().variants.get("").path();
    }

    public Map<String,Object> style(String ref, String locale, boolean night) {
        Map<LayoutSpec.Property,Entry> fields = styles.get(ref);
        if (fields == null) throw new IllegalArgumentException("未找到样式 " + ref);
        Map<String,Object> result = new LinkedHashMap<>();
        fields.forEach((property, entry) -> result.put(property.name(), select(entry, locale, night)));
        return Collections.unmodifiableMap(result);
    }

    /** Validate every variant before packaging, including ones not selected on the developer's device. */
    public void validate(String ref, LayoutSpec.Property property) {
        String type = LayoutSpec.Property.referenceType(ref);
        if (type == null || !type.equals(property.resourceType()))
            throw new IllegalArgumentException(property + " 不支持 " + ref);
        if (type.equals("style")) {
            if (!styles.containsKey(ref)) throw new IllegalArgumentException("未找到样式 " + ref);
            return;
        }
        if (ref.startsWith("?")) {
            Set<Object> checked = new HashSet<>();
            for (Variant alias : require(ref).variants.values())
                if (checked.add(alias.value())) validate((String) alias.value(), property);
            return;
        }
        resolve(ref, "", false, property.resourceUnit());
        for (Variant variant : entries.get(ref).variants.values())
            if (!property.accepts(variant.value()))
                throw new IllegalArgumentException(ref + " 存在不符合 " + property + " 范围的值");
    }

    public Set<String> images() {
        Set<String> paths = new TreeSet<>();
        entries.forEach((ref, entry) -> {
            if (ref.startsWith("@drawable/"))
                for (Variant item : entry.variants.values()) paths.add((String) item.value());
        });
        return Collections.unmodifiableSet(paths);
    }

    public Object resolve(String ref, String locale, boolean night) {
        return resolve(ref, locale, night, null);
    }

    private Entry require(String ref) {
        Entry entry = entries.get(ref);
        if (entry == null) throw new IllegalArgumentException("未找到资源 " + ref);
        return entry;
    }

    public Object resolve(String ref, String locale, boolean night, String unit) {
        Entry entry = effective(ref, locale, night);
        if (unit != null && !unit.equals(entry.unit))
            throw new IllegalArgumentException(ref + " 需要 " + unit);
        return select(entry, locale, night);
    }

    /** Preserve the selected dimension's original unit, including theme aliases. */
    public String display(String ref, String locale, boolean night) {
        Entry entry = effective(ref, locale, night);
        return select(entry, locale, night).toString() + (entry.unit == null ? "" : entry.unit);
    }

    private Entry effective(String ref, String locale, boolean night) {
        Entry entry = require(ref);
        return ref.startsWith("?") ? require((String) select(entry, locale, night)) : entry;
    }

    private static Object select(Entry entry, String locale, boolean night) {
        if (locale != null && !locale.isEmpty()) {
            Locale tag = Locale.forLanguageTag(locale.replace('_', '-'));
            String language = "-" + tag.getLanguage();
            if (!tag.getCountry().isEmpty()) {
                Object regional = entry.match(language + "-" + tag.getCountry(), night);
                if (regional != null) return regional;
            }
            Object translated = entry.match(language, night);
            if (translated != null) return translated;
        }
        return entry.match("", night);
    }

    /** Flat string dictionary only. No platform JSON dependency or recursive descent. */
    private static final class Strings {
        final String text;
        int offset;
        Strings(String text) {
            this.text = text;
            if (text.startsWith("\uFEFF")) offset++;
        }

        IllegalArgumentException error(String message) {
            return new IllegalArgumentException("第 " + (offset + 1) + " 个字符：" + message);
        }

        int peek() {
            while (offset < text.length() && " \r\n\t".indexOf(text.charAt(offset)) >= 0) offset++;
            return offset == text.length() ? -1 : text.charAt(offset);
        }

        boolean take(char c) {
            if (peek() != c) return false;
            offset++;
            return true;
        }

        void expect(char c) {
            if (!take(c)) throw error("需要 " + c);
        }

        char next() {
            if (offset == text.length()) throw error("字符串未结束");
            return text.charAt(offset++);
        }

        String string() {
            expect('"');
            StringBuilder out = new StringBuilder();
            boolean high = false;
            for (;;) {
                char c = next();
                if (c == '"' && !high) return out.toString();
                if (c < 32) throw error("非法控制字符");
                if (c == '\\') c = escape();
                if (high != Character.isLowSurrogate(c)) throw error("无效 Unicode 字符");
                high = Character.isHighSurrogate(c);
                out.append(c);
            }
        }

        private char escape() {
            char escaped = next();
            int simple = "\"\\/bfnrt".indexOf(escaped);
            if (simple >= 0) return "\"\\/\b\f\n\r\t".charAt(simple);
            if (escaped != 'u') throw error("无效 JSON 转义");
            int code = 0;
            for (int i = 0; i < 4; i++) {
                char c = next();
                int digit = Character.digit(c, 16);
                if (c > 127 || digit < 0) throw error("无效 Unicode 转义");
                code = code * 16 + digit;
            }
            return (char) code;
        }
    }
}
