package com.nekolaska.config;

import com.nekolaska.layout.AarValues;
import com.nekolaska.layout.ResourceArchive;
import com.nekolaska.layout.ResourceCatalog;

import java.io.*;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.jar.Manifest;
import java.util.regex.Pattern;
import java.util.zip.ZipInputStream;

/** One frozen project. Never extract to disk, load a class, or resolve a dependency online. */
public final class ProjectLibraries {
    public static final int MAX_FILES = 16, MAX_FILE = 4 << 20, MAX_TOTAL = 8 << 20;
    public static final int MAX_CLASS_BYTES = 256 << 10, MAX_TOTAL_CLASSES = 1 << 20, MAX_CLASS_VERSION = 61;
    private static final Pattern PATH = Pattern.compile("libs/[A-Za-z0-9_][A-Za-z0-9_.-]{0,119}[.](?:jar|aar)");
    private final Map<String,byte[]> classes = new TreeMap<>(), assets = new TreeMap<>(), resources = new TreeMap<>();
    private final Map<String,byte[]> notices = new TreeMap<>(), androidResources = new TreeMap<>();
    private final Set<String> packages = new TreeSet<>();
    private final ResourceLinks links = new ResourceLinks();
    private final NativeLibraries natives = new NativeLibraries();

    private final AarManifest manifest = new AarManifest();
    private ProjectLibraries() {}
    public AarManifest manifest() { return manifest; }
    public Map<String,byte[]> classes() { return Collections.unmodifiableMap(classes); }
    public Map<String,byte[]> assets() { return Collections.unmodifiableMap(assets); }
    public Map<String,byte[]> resources() { return Collections.unmodifiableMap(resources); }
    public Map<String,byte[]> notices() { return Collections.unmodifiableMap(notices); }
    public Map<String,byte[]> androidResources() { return Collections.unmodifiableMap(androidResources); }
    public Set<String> resourcePackages() { return Collections.unmodifiableSet(packages); }
    /** Destination paths in a standalone APK, never script-visible assets. */
    public Map<String,byte[]> nativeLibraries() { return natives.files(); }

    /** Check against this build's linked R classes, never the AAR producer's provisional IDs. */
    public void verifyResources(Map<String,byte[]> generated) throws IOException {
        for (var usage : links.required.entrySet()) {
            String owner = usage.getKey();
            byte[] bytes = generated.get(owner);
            if (bytes == null) throw new IOException("未生成依赖所需的资源类：" + owner);
            var fields = new HashSet<String>();
            validateClass(owner, bytes, null, fields, null);
            for (String signature : usage.getValue())
                if (!fields.contains(signature)) throw new IOException("缺少依赖所需的资源字段：" + owner + "." + signature);
        }
    }
    public static boolean path(String path) { return path != null && PATH.matcher(path).matches(); }

    public static ProjectLibraries read(Map<String,byte[]> libraries, BooleanSupplier cancelled) throws IOException {
        var reader = new Reader(cancelled);
        reader.check();
        int remaining = MAX_TOTAL;
        if (libraries.size() > MAX_FILES) throw new IOException("本地依赖最多 16 个");
        for (var entry : libraries.entrySet()) {
            byte[] data = entry.getValue();
            if (!path(entry.getKey()) || data == null || data.length > MAX_FILE || (remaining -= data.length) < 0)
                throw new IOException("依赖路径无效或超过单件 4 MiB、总计 8 MiB 限制：" + entry.getKey());
        }
        var names = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        for (String name : new TreeSet<>(libraries.keySet())) {
            if (!names.add(name)) throw new IOException("依赖文件名冲突：" + name);
            try {
                reader.archive(name.substring(5), libraries.get(name), name.endsWith(".aar") ? new AarValues(name) : null);
            } catch (IOException | IllegalArgumentException e) {
                throw new IOException(name + "：" + e.getMessage(), e);
            }
        }
        reader.check();
        try {
            if (!reader.output.resources.isEmpty()) ResourceCatalog.parse(reader.output.resources);
        } catch (IllegalArgumentException e) {
            throw new IOException("AAR 资源无效：" + e.getMessage(), e);
        }
        reader.output.manifest.verifyClasses(reader.componentTypes);
        reader.output.natives.finish();
        for (String name : reader.output.links.required.keySet()) {
            String pkg = name.substring(0, name.lastIndexOf('.'));
            if (!reader.output.packages.contains(pkg))
                throw new IOException("资源引用没有匹配的 AAR 清单和资源：" + name);
        }
        return reader.output;
    }

    private static final class Reader {
        final ProjectLibraries output = new ProjectLibraries();
        final Map<String, AarManifest.ClassInfo> componentTypes = new HashMap<>();
        final BooleanSupplier cancelled;
        final byte[] buffer = new byte[8192];
        final Set<String> assetPaths = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        final Set<String> resourceKeys = new HashSet<>();
        int noticeBytes = 512 << 10, androidBytes = 8 << 20;
        int entries = 2048, expanded = 24 << 20, classBytes = MAX_TOTAL_CLASSES, assets = 16 << 20;
        int xmlBytes = ResourceCatalog.MAX_TOTAL, xmlFiles = ResourceArchive.MAX_FILES;

        Reader(BooleanSupplier cancelled) { this.cancelled = Objects.requireNonNull(cancelled); }
        void check() {
            if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
                throw new CancellationException("已取消解析本地依赖");
        }

        // AAR -> JAR is the only permitted recursion. Charge both layers, including metadata.
        void archive(String library, byte[] data, AarValues values) throws IOException {
            check();
            var index = directory(data, entries);
            var jar = new JarMetadata(index.keySet());
            boolean manifest = false;
            String resourcePackage = null;
            int resourcesBefore = output.androidResources.size();
            try (var zip = new ZipInputStream(new ByteArrayInputStream(data))) {
                for (var e = zip.getNextEntry(); e != null; e = zip.getNextEntry()) {
                    check();
                    String key = e.getName();
                    var meta = index.remove(key);
                    if (meta == null || --entries < 0) throw new IOException("压缩包目录不匹配：" + key);
                    int limit = e.isDirectory() ? 0 : key.endsWith(".class") ? MAX_CLASS_BYTES : MAX_FILE;
                    var sink = new ByteArrayOutputStream();
                    for (int n; (n = zip.read(buffer)) != -1;) {
                        check();
                        if ((expanded -= n) < 0) throw new IOException("依赖解压合计超过 24 MiB：" + key);
                        if (sink.size() + n > limit)
                            throw new IOException("依赖条目超过 " + limit / 1024 + " KiB：" + key);
                        sink.write(buffer, 0, n);
                    }
                    if (meta.size != sink.size() || meta.crc != e.getCrc() || meta.compressed != e.getCompressedSize())
                        throw new IOException("压缩包目录校验失败：" + key);
                    if (e.isDirectory()) continue;
                    byte[] bytes = sink.toByteArray();
                    var notice = NOTICE.matcher(key);
                    if (notice.matches()) {
                        String destination = "assets/nelua-notices/" + library + "/" + notice.group(1);
                        if (destination.length() > 240 || bytes.length > 128 << 10 || (noticeBytes -= bytes.length) < 0
                                || output.notices.size() >= 128 || !assetPaths.add(destination))
                            throw new IOException("依赖许可声明超限或路径冲突：" + destination);
                        StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes));
                        output.notices.put(destination, bytes);
                        continue;
                    }
                    if (key.equals("META-INF/MANIFEST.MF")) {
                        jar.manifest(bytes);
                        continue;
                    }
                    if (values == null) {
                        if (jar.skip(key, bytes)) continue;
                        if (!key.endsWith(".class") || key.substring(0, key.length() - 6).contains("."))
                            throw new IOException("不支持的 JAR 条目：" + key);
                        String name = key.substring(0, key.length() - 6).replace('/', '.');
                        if (output.classes.size() >= ProjectClasses.MAX_CLASSES || (classBytes -= bytes.length) < 0)
                            throw new IOException("依赖类超过 " + ProjectClasses.MAX_CLASSES + " 个或合计 1 MiB");
                        if (ResourceLinks.resource(name)) throw new IOException("依赖不可自带 R 类：" + name);
                        componentTypes.put(name, validateClass(name, bytes, output.links, null, output.natives));
                        if (output.classes.put(name, bytes) != null) throw new IOException("重复类：" + name);
                    } else if (key.equals("AndroidManifest.xml")) {
                        resourcePackage = output.manifest.merge(bytes);
                        manifest = true;
                    } else if (key.equals("classes.jar") || key.endsWith(".jar") && path(key)) {
                        archive(library + "/" + key, bytes, null);
                    } else if (key.startsWith("jni/")) {
                        output.natives.add(key, bytes);
                    } else if (key.startsWith("assets/")) {
                        asset(key, bytes);
                    } else if (key.startsWith("res/values") && key.endsWith(".xml")) {
                        if (--xmlFiles < 0 || (xmlBytes -= bytes.length) < 0)
                            throw new IOException("AAR 资源表总量超限");
                        values.accept(key, bytes);
                        String dir = key.substring(0, key.lastIndexOf('/') + 1);
                        resource(dir + "nelua_lib_" + xmlFiles + ".xml", bytes);
                    } else if (key.startsWith("res/")) {
                        resource(key, bytes);
                    } else if (!metadata(key, bytes)) throw new IOException("不支持的 AAR 条目：" + key);
                }
            }
            if (!index.isEmpty()) throw new IOException("依赖压缩包不完整");
            jar.finish();
            if (values != null) {
                if (!manifest) throw new IOException("缺少 AndroidManifest.xml");
                if (resourcesBefore != output.androidResources.size() && resourcePackage != null) {
                    if (!ProjectClasses.accepts(resourcePackage + ".R$styleable"))
                        throw new IOException("不支持的 AAR 资源包名：" + resourcePackage);
                    output.packages.add(resourcePackage);
                }
                for (var part : values.finish().entrySet())
                    if (output.resources.put(part.getKey(), part.getValue()) != null)
                        throw new IOException("AAR 资源路径冲突：" + part.getKey());
            }
        }

        private void resource(String key, byte[] data) throws IOException {
            var match = RESOURCE.matcher(key);
            if (!match.matches() || data.length == 0 || (androidBytes -= data.length) < 0 ||
                    output.androidResources.size() >= 256 || !resourceKeys.add(match.group(1) + "/" + match.group(3)))
                throw new IOException("Android 资源路径无效、超限或冲突：" + key);
            String extension = match.group(4);
            boolean supported = switch (match.group(2)) {
                case "layout", "values" -> ".xml".equals(extension);
                case "drawable", "mipmap" -> extension != null && extension.matches("[.](?:xml|png|webp|jpg|jpeg|gif)");
                case "raw" -> extension != null && extension.matches("[.](?:xml|txt|json|csv|wav|ogg|mp3|mp4|html|bin)");
                default -> false;
            };
            if (!supported) throw new IOException("不支持的 Android 资源：" + key);
            if (".xml".equals(extension) && !match.group(2).equals("raw")) {
                if (data.length > 256 << 10) throw new IOException("Android XML 过大：" + key);
                String xml = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
                if (xml.contains("<!DOCTYPE") || xml.contains("<!ENTITY") || xml.indexOf(0) >= 0)
                    throw new IOException("不支持的 Android XML：" + key);
            }
            output.androidResources.put(key, data);
        }

        private void asset(String key, byte[] data) throws IOException {
            String name = key.substring(7).toLowerCase(Locale.ROOT);
            if (key.length() > 240 || name.equals("nelua.json") || name.equals("modules.list")
                    || name.equals("nelua-notices") || name.startsWith("nelua-notices/")
                    || name.equals("nelua.manifest") || name.equals(ProjectClasses.ASSET)
                    || name.equals(ResourceArchive.NAME) || name.endsWith(".lua") || name.endsWith(".luac")
                    || name.endsWith(".dex") || name.endsWith(".so") || name.endsWith(".jar")
                    || output.assets.size() >= 256 || (assets -= data.length) < 0 || !assetPaths.add(key))
                throw new IOException("AAR 资产无效、超限或冲突：" + key);
            output.assets.put(key, data);
        }
    }

    private static final Pattern NOTICE = Pattern.compile(
            "(?i)(?:META-INF/)?((?:LICENSE|NOTICE|COPYING|DEPENDENCIES)(?:-[a-z0-9_-]{1,32})?(?:[.](?:txt|md))?)");
    private static final Pattern RESOURCE = Pattern.compile(
            "res/((values|layout|drawable|mipmap|raw)(?:-[a-zA-Z0-9+]{1,24}){0,10})/([a-z][a-z0-9_]{0,95})([.](?:9[.])?[a-z0-9_]{1,16})?");

    /** Android packages the Java 8 baseline. Alternative implementations are never
     * flattened into it. Require their base entries in this same JAR, in any order. */
    private static final class JarMetadata {
        private static final Pattern MAVEN = Pattern.compile("META-INF/maven/[\\w.-]+/[\\w.-]+/pom[.](?:xml|properties)");
        private static final Pattern RELEASE = Pattern.compile("META-INF/versions/(?:9|[1-9][0-9]{1,2})/(.+[.]class)");
        final Set<String> entries;
        boolean multi, versioned;

        JarMetadata(Set<String> entries) { this.entries = new HashSet<>(entries); }

        void manifest(byte[] bytes) throws IOException {
            if (bytes.length > 65536) throw new IOException("JAR 清单过大");
            var main = new Manifest(new ByteArrayInputStream(bytes)).getMainAttributes();
            if (main.getValue("Class-Path") != null || main.getValue("Premain-Class") != null ||
                    main.getValue("Agent-Class") != null || "true".equalsIgnoreCase(main.getValue("Sealed")))
                throw new IOException("不支持 JAR 清单中的外部依赖、代理或封闭包");
            multi = "true".equalsIgnoreCase(main.getValue("Multi-Release"));
        }

        boolean skip(String key, byte[] bytes) throws IOException {
            if (MAVEN.matcher(key).matches()) return true;
            var release = RELEASE.matcher(key);
            if (release.matches()) {
                versioned = true;
                key = release.group(1);
                if (!key.equals("module-info.class") && (!entries.contains(key) || key.startsWith("META-INF/")))
                    throw new IOException("多版本 JAR 缺少基线类：" + key);
            } else if (!key.equals("module-info.class") && !key.endsWith("/package-info.class")) return false;
            // Ignored descriptors must still be real class files matching their entry names.
            validateStructure(key.substring(0, key.length() - 6).replace('/', '.'), bytes, true, null, null, null);
            return true;
        }

        void finish() throws IOException {
            if (versioned && !multi) throw new IOException("版本化类需要 Multi-Release: true");
        }
    }

    private record Entry(long size, long compressed, long crc) {}

    /** Structural checks before ECJ and D8. This does not replace the toolchain verifier. */
    public static void validateClass(String binaryName, byte[] content) throws IOException {
        validateClass(binaryName, content, null, null, null);
    }

    private static AarManifest.ClassInfo validateClass(String binaryName, byte[] content, ResourceLinks links,
                                                        Set<String> fields, NativeLibraries natives)
            throws IOException {
        if (!ProjectClasses.accepts(binaryName) || content == null || content.length > MAX_CLASS_BYTES)
            throw new IOException("依赖类路径无效或超过 256 KiB：" + binaryName);
        return validateStructure(binaryName, content, false, links, fields, natives);
    }

    private static AarManifest.ClassInfo validateStructure(String binaryName, byte[] content, boolean ignored,
                                          ResourceLinks links, Set<String> fields, NativeLibraries natives) throws IOException {
        var in = new DataInputStream(new ByteArrayInputStream(content));
        try {
            if (in.readInt() != 0xcafebabe) throw new IOException("无效的 Class 文件：" + binaryName);
            int minor = in.readUnsignedShort(), version = in.readUnsignedShort();
            if (version < 45 || !ignored && version > MAX_CLASS_VERSION || minor == 65535)
                throw new IOException("需要 Java 17 或更早的非预览类：" + binaryName);
            int count = in.readUnsignedShort();
            if (count < 2 || count > content.length / 3) throw new IOException("无效的类常量池：" + binaryName);
            String[] text = new String[count];
            int[] names = new int[count];
            int[] references = links == null ? null : new int[count];
            int[] signatures = links == null ? null : new int[count];
            BitSet descriptors = links == null ? null : new BitSet(count);
            for (int i = 1; i < count; i++) {
                switch (in.readUnsignedByte()) {
                    case 1 -> text[i] = in.readUTF();
                    case 7 -> names[i] = in.readUnsignedShort();
                    case 8, 19, 20 -> in.readUnsignedShort();
                    case 16 -> {
                        int id = in.readUnsignedShort();
                        if (links != null) descriptors.set(id);
                    }
                    case 9, 10, 11 -> {
                        int ref = in.readInt();
                        if (links != null) references[i] = ref;
                    }
                    case 12 -> {
                        int sig = in.readInt();
                        if (links != null) {
                            signatures[i] = sig;
                            descriptors.set(sig & 65535);
                        }
                    }
                    case 3, 4, 17, 18 -> in.readInt();
                    case 5, 6 -> {
                        in.readLong();
                        if (++i >= count) throw new IOException("无效的双槽常量");
                    }
                    case 15 -> { in.readByte(); in.readUnsignedShort(); }
                    default -> throw new IOException("无法识别类常量：" + binaryName);
                }
            }
            if (links != null) links.collect(names, text, references, signatures);
            int access = in.readUnsignedShort();
            int self = in.readUnsignedShort();
            if (self >= count || names[self] >= count || !binaryName.replace('.', '/').equals(text[names[self]]))
                throw new IOException("Class 内部名称与文件名不一致：" + binaryName);
            int parent = in.readUnsignedShort();
            if (parent >= count) throw new IOException("无效的父类索引：" + binaryName);
            String superName = parent == 0 ? "" : utf(text, names[parent]);
            if (superName.indexOf('.') >= 0) throw new IOException("无效的父类名：" + binaryName);
            boolean constructor = false;
            skip(in, 2 * in.readUnsignedShort());
            for (int table = 0; table < 2; table++) {
                int members = in.readUnsignedShort();
                for (int i = 0; i < members; i++) {
                    int flags = in.readUnsignedShort();
                    if (table == 1 && (flags & 0x100) != 0 && natives != null)
                        natives.nativeMethodOwner = binaryName;
                    int member = in.readUnsignedShort(), descriptor = in.readUnsignedShort();
                    if (links != null) descriptors.set(descriptor);
                    if (fields != null && table == 0 && (flags & 9) == 9) {
                        String fieldName = utf(text, member), desc = utf(text, descriptor);
                        if (fieldName.length() > 240 || !(desc.equals("I") || desc.equals("[I")))
                            throw new IOException("生成资源字段无效：" + binaryName);
                        fields.add(fieldName + ":" + desc);
                    }
                    if (table == 1 && "<init>".equals(utf(text, member)) && "()V".equals(utf(text, descriptor))
                            && (flags & ~(0x1000 | Modifier.STRICT)) == Modifier.PUBLIC) { // synthetic and strictfp are allowed
                        if (constructor) throw new IOException("重复无参构造器：" + binaryName);
                        constructor = attributes(in, text);
                    } else attributes(in, null);
                }
            }
            if (links != null) links.descriptors(text, descriptors);
            attributes(in, null);
            if (in.available() != 0) throw new IOException("Class 存在多余数据：" + binaryName);
            return new AarManifest.ClassInfo(superName.replace('/', '.'), access, constructor);
        } catch (EOFException e) {
            throw new IOException("Class 不完整：" + binaryName, e);
        }
    }

    private static String utf(String[] text, int id) throws IOException {
        if (id <= 0 || id >= text.length || text[id] == null) throw new IOException("无效的 Class 常量索引");
        return text[id];
    }

    /** Keep exact symbolic field references, including int[] styleables and their int indices. */
    private static final class ResourceLinks {
        private final Map<String,Set<String>> required = new TreeMap<>();
        private int remaining = 8192;
        private static final Pattern TYPE = Pattern.compile(
                "R(?:[$](?:attr|styleable|string|color|dimen|layout|drawable|mipmap|raw|id))?");

        static boolean resource(String name) {
            int start = name.lastIndexOf('.') + 1;
            return name.startsWith("R$", start) || name.substring(start).equals("R");
        }

        void collect(int[] names, String[] text, int[] refs, int[] signatures) throws IOException {
            String[] owners = new String[names.length];
            for (int i = 1; i < names.length; i++) {
                if (names[i] == 0) continue;
                String owner = utf(text, names[i]);
                if (owner.length() > ProjectClasses.MAX_NAME + 2) throw new IOException("依赖类引用过长");
                if (!owner.contains("/R")) continue;
                if (owner.startsWith("[")) {
                    int start = owner.indexOf('L');
                    if (start < 0 || !owner.endsWith(";")) throw new IOException("无效的 Class 数组类型");
                    owner = owner.substring(start + 1, owner.length() - 1);
                }
                owner = owner.replace('/', '.');
                if (!resource(owner) || owner.startsWith("android.R$") || owner.equals("android.R")) continue;
                require(owner);
                owners[i] = owner;
            }
            for (int ref : refs) {
                if (ref == 0) continue;
                int type = ref >>> 16, pair = ref & 65535;
                if (type >= names.length || names[type] == 0 || pair >= names.length || signatures[pair] == 0)
                    throw new IOException("无效的成员引用");
                String owner = owners[type];
                if (owner == null) continue;
                String name = utf(text, signatures[pair] >>> 16);
                String desc = utf(text, signatures[pair] & 65535);
                if (name.length() > 240 || !("I".equals(desc) || owner.endsWith("$styleable") && "[I".equals(desc)))
                    throw new IOException("不支持的资源成员：" + owner + "." + name);
                if (required.get(owner).add(name + ":" + desc) && --remaining < 0)
                    throw new IOException("资源字段引用超过限制");
            }
        }

        // Descriptors may mention a type without a CONSTANT_Class. Check each once
        // and never mistake an unrelated string literal for a class reference.
        void descriptors(String[] text, BitSet descriptors) throws IOException {
            for (int i = descriptors.nextSetBit(0); i >= 0; i = descriptors.nextSetBit(i + 1)) {
                String descriptor = utf(text, i);
                if (!descriptor.contains("/R")) continue;
                int pos = 0;
                while ((pos = descriptor.indexOf('L', pos)) >= 0) {
                    int end = descriptor.indexOf(';', pos + 1);
                    if (end < 0) throw new IOException("无效的 Class 类型描述符");
                    String owner = descriptor.substring(pos + 1, end).replace('/', '.');
                    if (resource(owner) && !owner.equals("android.R") && !owner.startsWith("android.R$"))
                        require(owner);
                    pos = end + 1;
                }
            }
        }

        private void require(String owner) throws IOException {
            if (!ProjectClasses.accepts(owner) || !TYPE.matcher(owner.substring(owner.lastIndexOf('.') + 1)).matches())
                throw new IOException("不支持的资源类：" + owner);
            required.computeIfAbsent(owner, key -> new TreeSet<>());
            if (required.size() > ProjectClasses.MAX_CLASSES) throw new IOException("依赖资源类数量超过限制");
        }
    }

    private static void skip(DataInputStream in, int length) throws IOException {
        if (length < 0 || in.skipBytes(length) != length) throw new EOFException();
    }

    private static boolean attributes(DataInputStream in, String[] checkCode) throws IOException {
        int count = in.readUnsignedShort();
        boolean code = false;
        for (int i = 0; i < count; i++) {
            int name = in.readUnsignedShort();
            int length = in.readInt();
            if (checkCode != null && length > 12 && "Code".equals(utf(checkCode, name))) code = true;
            skip(in, length);
        }
        return code;
    }

    private static boolean metadata(String key, byte[] bytes) throws IOException {
        if (key.equals("R.txt") || key.equals("public.txt")) {
            if (bytes.length > ResourceCatalog.MAX_TOTAL) return false;
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            Pattern line = Pattern.compile("(?:int )?(?:string|color|dimen|layout|drawable|mipmap|raw|id|attr|styleable) [A-Za-z_][A-Za-z_0-9]{0,239}(?: (?:0x[0-9a-fA-F]{1,8}|[0-9]{1,9}))?");
            Pattern array = Pattern.compile("int\\[\\] styleable [A-Za-z_][A-Za-z_0-9]{0,95} \\{(?: 0x[0-9a-fA-F]{1,8},?){0,256} \\}");
            try (var lines = new BufferedReader(new StringReader(text))) {
                for (String s; (s = lines.readLine()) != null;)
                    if (!s.trim().isEmpty() && !line.matcher(s.trim()).matches() && !array.matcher(s.trim()).matches())
                        return false;
            }
            return true;
        }
        if (key.equals("META-INF/com/android/build/gradle/aar-metadata.properties")) {
            if (bytes.length > 4096) return false;
            Properties meta = new Properties();
            meta.load(new ByteArrayInputStream(bytes));
            for (String field : meta.stringPropertyNames()) {
                String value = meta.getProperty(field);
                boolean accepted = switch (field) {
                    case "aarFormatVersion", "aarMetadataVersion" -> value.equals("1.0");
                    case "minCompileSdk" -> value.matches("[0-9]{1,2}") && Integer.parseInt(value) <= 37;
                    case "minCompileSdkExtension" -> value.equals("0");
                    case "minAndroidGradlePluginVersion" -> value.equals("1.0.0");
                    case "coreLibraryDesugaringEnabled" -> value.equals("false");
                    default -> false;
                };
                if (!accepted) return false;
            }
            return true;
        }
        return bytes.length == 0 && (key.equals("proguard.txt") || key.equals("consumer-rules.pro"));
    }

    // ZipInputStream alone accepts truncated archives and ignores external file modes.
    // Require a single, bounded central directory and compare its inventory with the stream.
    private static Map<String,Entry> directory(byte[] data, int remaining) throws IOException {
        var b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int end = data.length - 22;
        while (end >= 0 && data.length - end <= 65557 &&
                (b.getInt(end) != 0x06054b50 || end + 22 + (b.getShort(end + 20) & 65535) != data.length)) end--;
        if (end < 0 || data.length - end > 65557 || b.getInt(end + 4) != 0)
            throw new IOException("无效的 ZIP 目录");
        int count = b.getShort(end + 10) & 65535;
        int pos = b.getInt(end + 16);
        if (count > remaining || count != (b.getShort(end + 8) & 65535) || pos < 0 || pos > end
                || b.getInt(end + 12) != end - pos) throw new IOException("压缩包文件数超限或目录无效");
        Map<String,Entry> index = new HashMap<>();
        Set<String> paths = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (int i = 0; i < count; i++) {
            if (end - pos < 46 || b.getInt(pos) != 0x02014b50 || (b.getShort(pos + 8) & 1) != 0)
                throw new IOException("不支持的 ZIP 目录");
            int len = b.getShort(pos + 28) & 65535;
            int mode = b.getShort(pos + 40) & 0xf000;
            if (len < 1 || len > 1024 || pos + 46 + len > end || (mode != 0 && mode != 0x4000 && mode != 0x8000))
                throw new IOException("无效的条目或符号链接");
            String name = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data, pos + 46, len)).toString();
            String path = name.endsWith("/") ? name.substring(0, name.length() - 1) : name;
            if (path.length() > 256 || !paths.add(path)) throw new IOException("路径过长或重复：" + path);
            for (String part : path.split("/", -1)) {
                if (part.isEmpty() || part.startsWith(".") || part.endsWith(".") || part.endsWith(" "))
                    throw new IOException("无效依赖路径：" + path);
                for (int j = 0; j < part.length(); j++)
                    if (Character.isISOControl(part.charAt(j)) || "\\:*?\"<>|".indexOf(part.charAt(j)) >= 0)
                        throw new IOException("无效依赖路径：" + path);
            }
            index.put(name, new Entry(Integer.toUnsignedLong(b.getInt(pos + 24)),
                    Integer.toUnsignedLong(b.getInt(pos + 20)), Integer.toUnsignedLong(b.getInt(pos + 16))));
            pos += 46 + len + (b.getShort(pos + 30) & 65535) + (b.getShort(pos + 32) & 65535);
        }
        if (pos != end) throw new IOException("无效 ZIP 目录长度");
        return index;
    }
}
