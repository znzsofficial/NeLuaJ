package com.nekolaska.layout;

import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Pattern;

/** One AAR's literal values, projected into the NeLua catalog. No Android resource IDs are linked. */
public final class AarValues {
    private static final Pattern PATH = Pattern.compile(
            "res/values((?:-[a-zA-Z0-9+]+){0,24})/[A-Za-z0-9_][A-Za-z0-9_.-]{0,119}\\.xml");
    private static final Pattern PORTABLE = Pattern.compile("(?:-[a-z]{2,3}(?:-r[A-Z]{2})?)?(?:-night)?");
    private static final Pattern KEY = Pattern.compile("[A-Za-z_][A-Za-z_0-9]{0,63}");
    private static final Pattern HEADER = Pattern.compile(
            "<\\?xml\\s+version\\s*=\\s*(['\"])1\\.0\\1(?:\\s+encoding\\s*=\\s*(['\"])(?i:UTF-8)\\2)?" +
            "(?:\\s+standalone\\s*=\\s*(['\"])(?:yes|no)\\3)?\\s*\\?>");
    private static final Pattern COLOR = Pattern.compile("#(?:[a-fA-F0-9]{3,4}|[a-fA-F0-9]{6}|[a-fA-F0-9]{8})");
    private static final Pattern DIMEN = Pattern.compile("([1-9][0-9]{0,9})(?:\\.0+)?(dp|dip|sp)");
    private record Definition(String source, String value) {}
    private final String library, suffix;
    private final Set<String> inputs = new HashSet<>();
    private final Map<String,Map<String,Definition>> tables = new TreeMap<>();
    private int remaining = ResourceCatalog.MAX_TOTAL;
    private boolean failed;

    public AarValues(String libraryId) {
        if (libraryId == null || libraryId.isEmpty() || libraryId.length() > 240)
            throw new IllegalArgumentException("AAR 标识无效");
        library = libraryId;
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(libraryId.getBytes(StandardCharsets.UTF_8));
            StringBuilder id = new StringBuilder(".aar_");
            for (int i = 0; i < 12; i++) id.append(Integer.toHexString(256 | (hash[i] & 255)), 1, 3);
            suffix = id + ".json";
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    /** Only a strict UTF-8 character stream reaches SAX. Never pass it a filename or system ID. */
    public void accept(String path, byte[] content) {
        if (failed) throw new IllegalArgumentException(library + "：此前的资源读取未完成");
        failed = true;
        try {
            var match = PATH.matcher(path);
            if (!match.matches())
                throw new IllegalArgumentException("不支持的资源目录或 XML 文件名");
            if (inputs.size() >= ResourceArchive.MAX_FILES || !inputs.add(path.toLowerCase(Locale.ROOT)))
                throw new IllegalArgumentException("资源表过多或路径重复");
            if (content.length > ResourceCatalog.MAX_FILE || (remaining -= content.length) < 0)
                throw new IllegalArgumentException("资源 XML 超出大小限制");
            String xml = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
            if (xml.startsWith("\uFEFF")) xml = xml.substring(1);
            // Android's SAX providers do not uniformly support the JAXP security features.
            // Reject DTDs before parsing, including internal entity expansion. XML names are case-sensitive.
            if (xml.contains("<!DOCTYPE") || xml.contains("<!ENTITY") || xml.indexOf(0) >= 0 ||
                    xml.startsWith("<?xml") && !HEADER.matcher(xml).lookingAt())
                throw new IllegalArgumentException("仅接受无 DTD、无实体声明的 UTF-8 XML 1.0");
            String qualifier = match.group(1);
            // Native values XML is retained verbatim for Android linking. Device
            // qualifiers like car must never become language variants in NeLua.
            String dir = PORTABLE.matcher(qualifier).matches() && !qualifier.startsWith("-car")
                    ? "res/values" + qualifier.replaceFirst("-r(?=[A-Z])", "-") + "/" : null;
            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setValidating(false);
            factory.newSAXParser().parse(new InputSource(new StringReader(xml)), new Reader(path, dir));
            failed = false;
        } catch (IOException | SAXException | ParserConfigurationException | IllegalArgumentException ex) {
            throw new IllegalArgumentException(library + "：" + path + "：" + ex.getMessage(), ex);
        }
    }

    private final class Reader extends DefaultHandler {
        private final String path, dir;
        private final StringBuilder body = new StringBuilder();
        private String type, key;
        private int depth;
        Reader(String path, String dir) { this.path = path; this.dir = dir; }

        @Override public InputSource resolveEntity(String publicId, String systemId) throws SAXException {
            throw new SAXException("禁止外部实体");
        }
        @Override public void processingInstruction(String target, String data) throws SAXException {
            throw new SAXException("不支持 XML 处理指令");
        }
        @Override public void startElement(String uri, String localName, String name, Attributes attributes)
                throws SAXException {
            if (++depth == 1) {
                if (!"resources".equals(localName) || !uri.isEmpty())
                    throw new SAXException("需要 resources 根元素");
                return;
            }
            key = null;
            if (depth > 16) throw new SAXException("资源嵌套过深");
            if (depth != 2 || dir == null || !uri.isEmpty()) return;
            boolean item = "item".equals(localName);
            type = item ? attributes.getValue("type") : localName;
            key = attributes.getValue("name");
            if (key == null || !KEY.matcher(key).matches() ||
                    !("string".equals(type) || "color".equals(type) || "dimen".equals(type))) key = null;
            body.setLength(0);
        }

        @Override public void characters(char[] text, int start, int length) throws SAXException {
            if (depth == 2 && key != null) body.append(text, start, length);
            else if (depth <= 1) for (int i = start; i < start + length; i++)
                if (!Character.isWhitespace(text[i])) throw new SAXException("资源表含多余文本");
        }

        @Override public void endElement(String uri, String localName, String name) throws SAXException {
            if (--depth != 1 || key == null) return;
            String table = dir + type + "s" + suffix;
            if (!ResourceCatalog.accepts(table)) throw new SAXException("资源限定符不受支持");
            var values = tables.computeIfAbsent(table, ignored -> new TreeMap<>());
            if (tables.size() > ResourceArchive.MAX_FILES) throw new SAXException("生成的资源表过多");
            String value = literal(type, body.toString());
            var previous = values.putIfAbsent(key, new Definition(path, value));
            if (previous != null) throw new SAXException("重复资源 @" + type + "/" + key + "，与 " + previous.source() + " 冲突");
        }
    }

    private static String literal(String type, String raw) {
        String value = raw.trim();
        if ("string".equals(type)) {
            // Android gives quotes, whitespace, escapes and format specifiers special meaning.
            // Accept only text that has identical literal semantics in both formats.
            if (value.equals(raw) && !value.startsWith("@") && !value.startsWith("?") && !value.contains("  ") &&
                    !value.contains("%") && !value.contains("\"") && !value.contains("'") && !value.contains("\\") &&
                    value.chars().noneMatch(c -> c < 32)) return value;
        } else if ("color".equals(type) && COLOR.matcher(value).matches()) {
            if (value.length() > 5) return value;
            StringBuilder expanded = new StringBuilder("#");
            for (int i = 1; i < value.length(); i++) expanded.append(value.charAt(i)).append(value.charAt(i));
            return expanded.toString();
        } else if ("dimen".equals(type)) {
            var size = DIMEN.matcher(value);
            if (size.matches() && Long.parseLong(size.group(1)) <= Integer.MAX_VALUE)
                return size.group(1) + ("sp".equals(size.group(2)) ? "sp" : "dp");
        }
        return null;
    }

    /** The caller merges all returned tables with project values before validating defaults and references. */
    public Map<String,byte[]> finish() {
        if (failed) throw new IllegalArgumentException(library + "：资源读取未完成");
        Map<String,byte[]> result = new LinkedHashMap<>();
        int budget = ResourceCatalog.MAX_TOTAL;
        for (var table : tables.entrySet()) {
            StringJoiner json = new StringJoiner(",", "{", "}");
            // KEY and literal() exclude every JSON delimiter requiring escaping.
            String defaultPath = "res/values/" + table.getKey().substring(table.getKey().lastIndexOf('/') + 1);
            var defaults = tables.getOrDefault(defaultPath, Map.of());
            table.getValue().forEach((key, value) -> {
                var base = defaults.get(key);
                if (base == null || base.value() == null || value.value() == null) return;
                if (defaultPath.endsWith("dimens" + suffix) &&
                        base.value().endsWith("sp") != value.value().endsWith("sp")) return;
                json.add("\"" + key + "\":\"" + value.value() + "\"");
            });
            if (json.length() == 2) continue;
            byte[] encoded = json.toString().getBytes(StandardCharsets.UTF_8);
            if (encoded.length > ResourceCatalog.MAX_FILE || (budget -= encoded.length) < 0)
                throw new IllegalArgumentException(library + "：合并资源过大 " + table.getKey());
            result.put(table.getKey(), encoded);
        }
        return Collections.unmodifiableMap(result);
    }
}
