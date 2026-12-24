package com.nekolaska.config;

import com.nekolaska.layout.RuntimeProfile;
import org.json.JSONException;
import org.json.JSONObject;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Predicate;

/** Shared by the IDE, phone packager and standalone Android host. Never reads project files. */
public final class ProjectConfig {
    public static final int MAX_BYTES = 65536;
    // The runtime APK's uses-sdk is the floor. A project may raise it but cannot
    // make the runtime compatible with an older Android version.
    public static final int MIN_SDK = 26, DEFAULT_TARGET_SDK = 34, MAX_TARGET_SDK = 36;
    public final String appName, packageName, versionName, icon;
    public final int minSdk, targetSdk;
    public final String orientation;
    /** Requested value only. Newer Android versions may enforce this independently. */
    public final boolean edgeToEdge;
    public final long versionCode;
    public final RuntimeProfile runtime;
    public final Map<String,String> pages, endpoints;
    public final boolean trustedJava;
    public final boolean experimentalSyncUi;
    public final Set<String> permissions;
    public final List<String> jvmModules;
    public final boolean automaticJvm;
    public final ModuleSelection selection;
    // INTERNET already belongs to every template. Normal permissions only require
    // manifest declaration. Special access and background location are outside this flow.
    public static final String FINE = "android.permission.ACCESS_FINE_LOCATION";
    public static final String COARSE = "android.permission.ACCESS_COARSE_LOCATION";
    public static final List<String> NORMAL_PERMISSIONS = Collections.unmodifiableList(Arrays.asList(
            "android.permission.ACCESS_NETWORK_STATE", "android.permission.ACCESS_WIFI_STATE",
            "android.permission.VIBRATE", "android.permission.WAKE_LOCK",
            "android.permission.CHANGE_NETWORK_STATE", "android.permission.MODIFY_AUDIO_SETTINGS",
            "android.permission.CHANGE_WIFI_STATE", "android.permission.CHANGE_WIFI_MULTICAST_STATE",
            "android.permission.NFC", "android.permission.USE_BIOMETRIC",
            "android.permission.RECEIVE_BOOT_COMPLETED", "android.permission.SET_WALLPAPER",
            "android.permission.SET_WALLPAPER_HINTS", "android.permission.REQUEST_COMPANION_RUN_IN_BACKGROUND",
            "android.permission.FOREGROUND_SERVICE", "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
            "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK", "android.permission.FOREGROUND_SERVICE_LOCATION",
            "android.permission.FOREGROUND_SERVICE_CAMERA", "android.permission.FOREGROUND_SERVICE_MICROPHONE",
            "android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE", "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION",
            "android.permission.HIGH_SAMPLING_RATE_SENSORS", "android.permission.TRANSMIT_IR",
            "android.permission.BLUETOOTH", "android.permission.BLUETOOTH_ADMIN"));
    public static final List<String> DANGEROUS_PERMISSIONS = Collections.unmodifiableList(Arrays.asList(
            "android.permission.CAMERA", "android.permission.RECORD_AUDIO",
            "android.permission.POST_NOTIFICATIONS", COARSE, FINE,
            "android.permission.READ_CONTACTS", "android.permission.WRITE_CONTACTS",
            "android.permission.READ_CALENDAR", "android.permission.WRITE_CALENDAR",
            "android.permission.ACTIVITY_RECOGNITION", "android.permission.BLUETOOTH_CONNECT",
            "android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_ADVERTISE",
            "android.permission.NEARBY_WIFI_DEVICES", "android.permission.READ_MEDIA_IMAGES",
            "android.permission.READ_MEDIA_VIDEO", "android.permission.READ_MEDIA_AUDIO",
            "android.permission.ACCESS_MEDIA_LOCATION", "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.BODY_SENSORS", "android.permission.READ_PHONE_STATE",
            "android.permission.READ_PHONE_NUMBERS", "android.permission.CALL_PHONE"));
    public static final List<String> OPTIONAL_PERMISSIONS;
    static {
        var all = new ArrayList<>(DANGEROUS_PERMISSIONS);
        all.addAll(NORMAL_PERMISSIONS);
        OPTIONAL_PERMISSIONS = Collections.unmodifiableList(all);
    }

    /** Earliest supported device API for a permission already checked against this allowlist. */
    public static int permissionApi(String name) {
        return switch (name) {
            case "android.permission.USE_BIOMETRIC", "android.permission.FOREGROUND_SERVICE" -> 28;
            case "android.permission.ACTIVITY_RECOGNITION", "android.permission.ACCESS_MEDIA_LOCATION" -> 29;
            case "android.permission.BLUETOOTH_CONNECT", "android.permission.BLUETOOTH_SCAN",
                    "android.permission.BLUETOOTH_ADVERTISE", "android.permission.HIGH_SAMPLING_RATE_SENSORS" -> 31;
            case "android.permission.POST_NOTIFICATIONS", "android.permission.NEARBY_WIFI_DEVICES",
                    "android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO",
                    "android.permission.READ_MEDIA_AUDIO" -> 33;
            case "android.permission.FOREGROUND_SERVICE_DATA_SYNC", "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK",
                    "android.permission.FOREGROUND_SERVICE_LOCATION", "android.permission.FOREGROUND_SERVICE_CAMERA",
                    "android.permission.FOREGROUND_SERVICE_MICROPHONE", "android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE",
                    "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" -> 34;
            default -> MIN_SDK;
        };
    }

    public static ProjectConfig parse(byte[] bytes) {
        if (bytes.length > MAX_BYTES) throw invalid("超过 64 KiB");
        try {
            return parse(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
        } catch (CharacterCodingException e) {
            throw invalid("需要 UTF-8 编码");
        }
    }

    public static ProjectConfig parse(String text) {
        return parse(text, null);
    }

    public static ProjectConfig parse(String text, JsonSyntax.RootValue values) {
        JsonSyntax.Result result = JsonSyntax.check(text, () -> false, MAX_BYTES, true, values);
        if (result == null) throw invalid("超过 64 KiB、嵌套过深或编码异常");
        if (result.line != 0) throw new Invalid("第 " + result.line + " 行：" + result.message, null, null, -1, result);
        try {
            return new ProjectConfig(new JSONObject(text.startsWith("\uFEFF") ? text.substring(1) : text));
        } catch (JSONException e) {
            throw invalid("需要有效的 JSON 对象");
        }
    }

    /** Buffer only. File references are checked separately against the frozen project. */
    public static JsonSyntax.Result diagnose(String text) {
        try {
            parse(text);
            return null;
        } catch (Invalid invalid) {
            return invalid.locate(text);
        }
    }

    private ProjectConfig(JSONObject json) {
        integer(json, "schemaVersion", 1);
        targetSdk = (int) integer(json, "targetSdk", DEFAULT_TARGET_SDK, MAX_TARGET_SDK, DEFAULT_TARGET_SDK);
        minSdk = (int) integer(json, "minSdk", MIN_SDK, targetSdk, MIN_SDK);
        edgeToEdge = flag(json, "edgeToEdge");
        orientation = string(json, "orientation", "system");
        if (!orientation.equals("system") && !orientation.equals("portrait") && !orientation.equals("landscape"))
            throw invalid("orientation", "orientation 仅支持 system、portrait 或 landscape");
        String profile = string(json, "runtime", RuntimeProfile.LITE.id);
        try {
            runtime = RuntimeProfile.parse(profile);
        } catch (IllegalArgumentException invalidProfile) {
            throw invalid("runtime", invalidProfile.getMessage());
        }
        appName = string(json, "appName", null).trim();
        packageName = string(json, "packageName", null);
        if (packageName.length() > 126 || !packageName.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
                || packageName.equals("github.znzsofficial.neluaj") || packageName.equals("com.nekolaska.Builder")
                || packageName.equals("github.znzsofficial.neluaj.next") || packageName.equals("com.nekolaska.builder.next")
                || packageName.equals("com.nekolaska.nelua.runner"))
            throw invalid("packageName", "packageName 无效或与宿主冲突");
        versionName = string(json, "versionName", "1.0");
        if (appName.length() > 100 || versionName.length() > 100)
            throw invalid(appName.length() > 100 ? "appName" : "versionName", "appName 和 versionName 最多 100 个字符");
        versionCode = integer(json, "versionCode", 2100000000);
        icon = json.has("icon") ? string(json, "icon", null) : null;
        if (icon != null) {
            if (!icon.startsWith("assets/") || icon.length() > 240 || !icon.toLowerCase(Locale.ROOT).endsWith(".png"))
                throw invalid("icon", "icon 需指向 assets/ 内的 PNG");
            for (String part : icon.split("/", -1))
                if (part.isEmpty() || part.startsWith(".") || part.endsWith(".") || part.endsWith(" ")
                        || part.matches(".*[\\\\:*?\"<>|].*")) throw invalid("icon", "icon 路径无效");
        }
        pages = entries(json, "pages", false);
        endpoints = entries(json, "endpoints", true);
        List<String> targets = new ArrayList<>();
        if (json.has("jvmModules")) {
            if (!(json.opt("jvmModules") instanceof org.json.JSONArray names))
                throw invalid("jvmModules", "jvmModules 需要至多 16 个 Lua 源文件路径");
            if (names.length() > 16) throw invalid("jvmModules", 16, "jvmModules 最多支持 16 个模块");
            for (int i = 0; i < names.length(); i++) {
                if (!(names.opt(i) instanceof String path) || path.length() > 240 ||
                        !path.matches("(?:[A-Za-z_][A-Za-z_0-9]*/)*[A-Za-z_][A-Za-z_0-9]*\\.lua") ||
                        targets.contains(path))
                    throw invalid("jvmModules", i, "jvmModules 第 " + (i + 1) + " 项路径无效或重复");
                targets.add(path);
            }
        }
        jvmModules = Collections.unmodifiableList(targets);
        Set<String> allowed = new LinkedHashSet<>();
        if (json.has("permissions")) {
            if (!(json.opt("permissions") instanceof org.json.JSONArray names))
                throw invalid("permissions", "permissions 需要权限名数组");
            for (int i = 0; i < names.length(); i++) {
                if (!(names.opt(i) instanceof String name) || !OPTIONAL_PERMISSIONS.contains(name))
                    throw invalid("permissions", i, "permissions 第 " + (i + 1) + " 项不支持");
                if (!allowed.add(name)) throw invalid("permissions", i, "重复权限 " + name);
            }
        }
        if (allowed.contains(FINE) && !allowed.contains(COARSE))
            throw invalid("permissions", new ArrayList<>(allowed).indexOf(FINE),
                    "精确定位还需要同时声明 ACCESS_COARSE_LOCATION");
        permissions = Collections.unmodifiableSet(allowed);
        trustedJava = flag(json, "trustedJava");
        experimentalSyncUi = flag(json, "experimentalSyncUi");
        if (experimentalSyncUi && !trustedJava)
            throw invalid("experimentalSyncUi", "同步界面实验仅限已启用 trustedJava 的可信工程");
        try {
            selection = ModuleSelection.forPage(experimentalSyncUi, json.has("jvmModules"), jvmModules);
        } catch (IllegalArgumentException conflict) {
            throw invalid("jvmModules", conflict.getMessage());
        }
        automaticJvm = selection.automatic();
    }

    /** Check references against the same frozen inventory that will be compiled. */
    public void checkLibraries(boolean hasLibraries) {
        if (hasLibraries && !trustedJava)
            throw invalid("trustedJava", "工程包含本地库。仅在确认来源可信后设置 trustedJava 为 true");
    }

    public void checkFiles(Predicate<String> exists) {
        checkFiles(exists, true);
    }

    /** Source-only compatibility runs do not consume the backend selection. */
    public void checkFiles(Predicate<String> exists, boolean checkJvmModules) {
        checkFiles(exists, checkJvmModules, false);
    }

    /** Use the same key locator for project-dependent errors as for invalid JSON values. */
    public void checkFiles(Predicate<String> exists, boolean checkJvmModules, boolean containsJavaSources) {
        if (icon != null && !exists.test(icon)) throw invalid("icon", "icon 找不到 " + icon);
        for (Map.Entry<String,String> page : pages.entrySet()) {
            String module = page.getValue().replace('.', '/');
            if ((!module.endsWith("/init") && exists.test(module + ".lua")) || exists.test(module + "/init.lua"))
                continue;
            throw invalid("pages", page.getKey(), "pages." + page.getKey() + " 缺少模块 " + page.getValue());
        }
        if (checkJvmModules) {
            for (int i = 0; i < jvmModules.size(); i++) {
                String path = jvmModules.get(i);
                if (!exists.test(path)) throw invalid("jvmModules", i, "jvmModules 找不到源文件 " + path);
            }
        }
        if (containsJavaSources && !trustedJava)
            throw invalid("trustedJava", "工程含 Java 源码。仅在确认来源可信后设置 trustedJava 为 true");
    }

    /** Resolve against the exact input only. Never infer a path from diagnostic text. */
    public static final class Invalid extends IllegalArgumentException {
        private final String key, child;
        private final int item;
        private final JsonSyntax.Result syntax;

        private Invalid(String reason, String key, String child, int item, JsonSyntax.Result syntax) {
            super("nelua.json：" + reason);
            this.key = key;
            this.child = child;
            this.item = item;
            this.syntax = syntax;
        }

        /** Top-level field for form feedback, or null for document-wide failures. */
        public String field() { return key; }

        public JsonSyntax.Result locate(String text) {
            JsonSyntax.Result at = syntax != null ? syntax : JsonSyntax.findKey(text, key, child, item, MAX_BYTES);
            if (at == null) return new JsonSyntax.Result(1, 0, 0, getMessage());
            return new JsonSyntax.Result(at.line, at.start, at.end, getMessage());
        }
    }

    private static Invalid invalid(String reason) {
        return invalid(null, reason);
    }

    private static Invalid invalid(String key, String reason) {
        return invalid(key, null, reason);
    }

    private static Invalid invalid(String key, String child, String reason) {
        return new Invalid(reason, key, child, -1, null);
    }

    private static Invalid invalid(String key, int item, String reason) {
        return new Invalid(reason, key, null, item, null);
    }

    private static boolean flag(JSONObject json, String key) {
        if (!json.has(key)) return false;
        if (json.opt(key) instanceof Boolean value) return value;
        throw invalid(key, key + " 需要布尔值");
    }

    private static long integer(JSONObject json, String key, int max) {
        return integer(json, key, 1, max, 1);
    }

    private static long integer(JSONObject json, String key, int min, int max, int fallback) {
        if (!json.has(key)) return fallback;
        Object value = json.opt(key);
        if (value instanceof Integer || value instanceof Long) {
            long n = ((Number)value).longValue();
            if (n >= min && n <= max) return n;
        }
        throw invalid(key, key + " 需要 " + min + ".." + max + " 的整数");
    }

    private static boolean validText(String s) {
        if (s.trim().isEmpty()) return false;
        for (int i = 0; i < s.length();) {
            int c = s.codePointAt(i);
            if (Character.isISOControl(c) || c >= 0xD800 && c <= 0xDFFF) return false;
            i += Character.charCount(c);
        }
        return true;
    }

    private static String string(JSONObject json, String key, String fallback) {
        if (!json.has(key) && fallback != null) return fallback;
        if (json.opt(key) instanceof String s && validText(s)) return s;
        throw invalid(key, key + " 需要非空字符串");
    }

    private static Map<String,String> entries(JSONObject json, String section, boolean http) {
        if (!json.has(section)) return Collections.emptyMap();
        if (!(json.opt(section) instanceof JSONObject map) || map.length() > 128)
            throw invalid(section, section + " 需要对象，最多 128 项");
        Map<String,String> result = new TreeMap<>();
        for (Iterator<String> it = map.keys(); it.hasNext();) {
            String name = it.next();
            if (name.length() > 128 || !validText(name) || !(map.opt(name) instanceof String value))
                throw invalid(section, name, section + " 需要有效名称和字符串值");
            if (http) {
                if (value.length() > 2048 || !https(value)) throw invalid(section, name, "endpoints." + name + " 需要 HTTPS 地址");
            } else if (value.length() > 240 || !value.matches("[a-zA-Z_][a-zA-Z_0-9]*(\\.[a-zA-Z_][a-zA-Z_0-9]*)*"))
                throw invalid(section, name, "pages." + name + " 需要模块名");
            result.put(name, value);
        }
        return Collections.unmodifiableMap(result);
    }

    private static boolean https(String value) {
        try {
            URI uri = new URI(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null &&
                    uri.getUserInfo() == null && uri.getFragment() == null && uri.getPort() <= 65535;
        } catch (URISyntaxException e) {
            return false;
        }
    }
}
