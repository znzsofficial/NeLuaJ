package com.nekolaska.config;

import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;
import java.io.IOException;
import java.io.StringReader;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;

/** AAR requirements only. No manifest fragment, resource reference or arbitrary attribute reaches the APK. */
public final class AarManifest {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final Pattern PACKAGE = Pattern.compile("[a-zA-Z_][a-zA-Z_0-9]*(?:\\.[a-zA-Z_][a-zA-Z_0-9]*)*");
    private static final int LIMIT = 64;
    private final Set<String> permissions = new TreeSet<>();
    private final List<Component> components = new ArrayList<>();
    private int minSdk = 1;

    /** All components are private, enabled, and have no filters, children or other attributes. */
    public record Component(String tag, String name) {
        public Component {
            if (!componentTag(tag) || !ProjectClasses.accepts(name))
                throw new IllegalArgumentException("AAR 组件无效：" + tag + " " + name);
        }
    }

    private static boolean componentTag(String tag) {
        return "activity".equals(tag) || "service".equals(tag) || "receiver".equals(tag);
    }

    AarManifest() {}
    public int minSdk() { return minSdk; }
    public Set<String> permissions() { return Collections.unmodifiableSet(permissions); }
    public List<Component> components() { return Collections.unmodifiableList(components); }

    public void check(int projectMinSdk, Set<String> granted) throws IOException {
        if (minSdk > projectMinSdk)
            throw new IOException("AAR 要求 minSdk 至少为 " + minSdk + "，工程当前为 " + projectMinSdk);
        for (String name : permissions) {
            // All standalone templates already declare INTERNET. Never promote other library requests.
            if (!name.equals("android.permission.INTERNET") && !granted.contains(name))
                throw new IOException("AAR 要求工程在 nelua.json 的 permissions 中显式声明权限 " + name);
        }
    }

    /** Extracted by the existing class reader. Never load or initialize third-party classes. */
    record ClassInfo(String parent, int flags, boolean publicNoArgConstructor) {}

    void verifyClasses(Map<String, ClassInfo> classes) throws IOException {
        for (var component : components) {
            String name = component.name();
            ClassInfo leaf = classes.get(name);
            if (leaf == null) throw new IOException("本地库缺少 AAR 组件类：" + name);
            if (!Modifier.isPublic(leaf.flags()) || Modifier.isAbstract(leaf.flags()) || Modifier.isInterface(leaf.flags())
                    || !leaf.publicNoArgConstructor())
                throw new IOException("AAR 组件必须是含 public 无参构造器的公开具体类：" + name);
            String required = switch (component.tag()) {
                case "activity" -> "android.app.Activity";
                case "service" -> "android.app.Service";
                case "receiver" -> "android.content.BroadcastReceiver";
                default -> throw new IOException("未知组件类型：" + component.tag());
            };
            var seen = new HashSet<String>();
            String current = name;
            while (true) {
                if (!seen.add(current)) throw new IOException("AAR 组件类继承循环：" + name);
                String parent = classes.get(current).parent();
                if (required.equals(parent) || required.equals("android.app.Activity") &&
                        Set.of("android.app.ListActivity", "android.app.ExpandableListActivity",
                                "android.preference.PreferenceActivity").contains(parent)) break;
                ClassInfo base = classes.get(parent);
                if (base == null) throw new IOException("无法确认 AAR 组件 " + name + " 继承 " + required + "，父类：" + parent);
                if (Modifier.isInterface(base.flags()) || Modifier.isFinal(base.flags()) ||
                        !Modifier.isPublic(base.flags()) && !packageOf(current).equals(packageOf(parent)))
                    throw new IOException("AAR 组件父类不可继承：" + current + " → " + parent);
                current = parent;
            }
        }
    }

    private static String packageOf(String name) { return name.substring(0, name.lastIndexOf('.')); }

    /** Inspect a single manifest. ProjectLibraries also checks the merged class inventory. */
    public static AarManifest parse(byte[] bytes) throws IOException {
        var manifest = new AarManifest();
        manifest.merge(bytes);
        return manifest;
    }

    String merge(byte[] bytes) throws IOException {
        if (bytes.length > 65536) throw new IOException("AAR 清单超过 64 KiB");
        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        // Parse the same decoded characters we inspected, regardless of the XML encoding declaration.
        if (text.contains("<!DOCTYPE") || text.contains("<!ENTITY") || text.indexOf('\0') >= 0)
            throw new IOException("AAR 清单不支持 DTD、实体或二进制内容");
        var factory = SAXParserFactory.newInstance();
        factory.setNamespaceAware(true);
        try {
            var handler = new Handler();
            factory.newSAXParser().parse(new InputSource(new StringReader(text)), handler);
            return handler.pkg;
        } catch (SAXException | ParserConfigurationException e) {
            throw new IOException("AAR 清单无效：" + e.getMessage(), e);
        }
    }

    private final class Handler extends DefaultHandler {
        int depth;
        String pkg;
        boolean application, insideApplication, sdk;

        @Override public void startElement(String uri, String local, String qName, Attributes attrs) throws SAXException {
            if (!uri.isEmpty()) throw new SAXException("不支持命名空间元素");
            depth++;
            int size = attrs.getLength();
            if (depth == 1 && local.equals("manifest")) {
                pkg = attrs.getValue("", "package");
                // Old library manifests include this library's release metadata. Never copy it into the app.
                String code = attrs.getValue(ANDROID, "versionCode");
                String version = attrs.getValue(ANDROID, "versionName");
                if (size == (pkg == null ? 0 : 1) + (code == null ? 0 : 1) + (version == null ? 0 : 1)
                        && (pkg == null || pkg.length() <= ProjectClasses.MAX_NAME && PACKAGE.matcher(pkg).matches())
                        && (code == null || code.matches("[0-9]{1,10}"))
                        && (version == null || version.length() <= 128 && !version.contains("${"))) return;
            }
            if (depth == 2 && !application && local.equals("application") && size == 0) {
                application = insideApplication = true;
                return;
            }
            if (depth == 2 && !sdk && local.equals("uses-sdk")) {
                String min = attrs.getValue(ANDROID, "minSdkVersion");
                String target = attrs.getValue(ANDROID, "targetSdkVersion");
                // Older AAR manifests include the library's build target. Only the
                // app decides targetSdkVersion; never replace it from this value.
                if (size == 0 || size != (target == null ? 0 : 1) + (min == null ? 0 : 1) ||
                        target != null && !target.matches("[1-9][0-9]?"))
                    throw new SAXException("uses-sdk 仅支持 minSdkVersion 和数字 targetSdkVersion");
                if (min != null) {
                    if (!min.matches("[1-9][0-9]?")) throw new SAXException("minSdkVersion 必须为正整数");
                    minSdk = Math.max(minSdk, Integer.parseInt(min));
                }
                sdk = true;
                return;
            }
            String name = attrs.getValue(ANDROID, "name");
            if (depth == 2 && local.equals("uses-permission") && size == 1 && name != null
                    && name.length() <= ProjectClasses.MAX_NAME && name.contains(".") && PACKAGE.matcher(name).matches()) {
                permissions.add(name);
                if (permissions.size() > LIMIT) throw new SAXException("AAR 权限数量超过 " + LIMIT);
                return;
            }
            if (depth == 3 && insideApplication && componentTag(local)) {
                String enabled = attrs.getValue(ANDROID, "enabled");
                if (size != (enabled == null ? 2 : 3) || enabled != null && !"true".equals(enabled) ||
                        name == null || !"false".equals(attrs.getValue(ANDROID, "exported")))
                    throw new SAXException(local + " 仅允许 android:name、显式 android:exported=\"false\" 和可选 android:enabled=\"true\"");
                if (pkg != null && (name.startsWith(".") || !name.contains(".")))
                    name = pkg + (name.startsWith(".") ? "" : ".") + name;
                if (!ProjectClasses.accepts(name)) throw new SAXException("无效的组件类名：" + name);
                if (components.size() >= LIMIT) throw new SAXException("AAR 组件数量超过 " + LIMIT);
                for (var other : components)
                    if (name.equalsIgnoreCase(other.name())) throw new SAXException("组件声明冲突：" + name);
                components.add(new Component(local, name));
                return;
            }
            throw new SAXException("清单声明不支持：" + local);
        }

        @Override public void endElement(String uri, String local, String qName) {
            if (depth == 2) insideApplication = false;
            depth--;
        }
        @Override public InputSource resolveEntity(String publicId, String systemId) throws SAXException {
            throw new SAXException("禁止外部实体");
        }
        @Override public void processingInstruction(String target, String data) throws SAXException {
            throw new SAXException("禁止清单处理指令");
        }
        @Override public void characters(char[] chars, int start, int length) throws SAXException {
            for (int i = start; i < start + length; i++)
                if (!Character.isWhitespace(chars[i])) throw new SAXException("不支持的清单文本");
        }
    }
}
