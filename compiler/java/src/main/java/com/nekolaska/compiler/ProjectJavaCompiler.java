package com.nekolaska.compiler;

import com.nekolaska.config.ProjectClasses;
import com.nekolaska.language.RunDiagnostic;
import com.nekolaska.language.RunSnapshot;
import org.eclipse.jdt.core.compiler.IProblem;
import org.eclipse.jdt.internal.compiler.Compiler;
import org.eclipse.jdt.internal.compiler.DefaultErrorHandlingPolicies;
import org.eclipse.jdt.internal.compiler.batch.CompilationUnit;
import org.eclipse.jdt.internal.compiler.env.ICompilationUnit;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** IDE-only. No class loading, processors, incremental state or project-provided compiler flags.
 * The caller owns trust checks and supplies an immutable snapshot. */
public final class ProjectJavaCompiler {
    private static final int MAX_OUTPUT = 1024 * 1024;

    private ProjectJavaCompiler() {}

    /** One-based UTF-16 column. No partial class output accompanies an error. */
    public static final class Failure extends IOException {
        private final String path;
        private final int line, column;

        private Failure(String path, int line, int column, String message) {
            this(path, line, column, RunDiagnostic.failure(path, line, column, message));
        }

        // Keep the Java API while carrying a structured location through runner and packager
        // wrappers. Parsing the outer message would lose the path or misread a different one.
        private Failure(String path, int line, int column, IOException diagnostic) {
            super(diagnostic.getMessage(), diagnostic);
            this.path = path;
            this.line = line;
            this.column = column;
        }

        public String path() { return path; }
        public int line() { return line; }
        public int column() { return column; }
    }

    private static String explain(IProblem error, String source) {
        String original = error.getMessage();
        int id = error.getID();
        if (id != IProblem.IsClassPathCorrect && id != IProblem.IsClassPathCorrectWithReferencingType
                && id != IProblem.ImportNotFound) return original;
        String[] args = error.getArguments();
        if (args.length == 0) return original;
        String type = args[0];
        // ECJ may report just the first unresolved package (e.g. "com" or "androidx").
        int start = error.getSourceStart();
        if (id == IProblem.ImportNotFound && start >= 0 && start < source.length()) {
            int end = start;
            while (end < source.length() && end - start < ProjectClasses.MAX_NAME
                    && (source.charAt(end) == '.' || Character.isJavaIdentifierPart(source.charAt(end)))) end++;
            if (end > start) type = source.substring(start, end);
        }
        String hint;
        if (type.startsWith("android.") || type.startsWith("java.") || type.startsWith("javax.")) {
            hint = "IDE 的 Java 平台声明未包含该类型，请核对类名和目标 API";
        } else if (type.startsWith("androidx.") || type.startsWith("com.google.android.material.")) {
            hint = "请核对运行底包与 Java 编译声明，底包提供的类不一定可在工程 Java 中引用";
        } else if (type.endsWith(".R")) {
            hint = "请核对资源、应用包名和生成的 R 类";
        } else {
            hint = "请核对工程包名、libs 中的 JAR/AAR 和传递依赖";
        }
        return original + "（" + hint + "）";
    }

    private static Failure problem(String path, String source, int offset, String message) {
        int end = Math.min(Math.max(offset, 0), source.length());
        int line = 1, first = 0;
        for (int i = 0; i < end; i++) {
            char c = source.charAt(i);
            if (c == '\r' || c == '\n') {
                if (c == '\r' && i + 1 < end && source.charAt(i + 1) == '\n') i++;
                line++;
                first = i + 1;
            }
        }
        return new Failure(path, line, end - first + 1, message);
    }

    private static Map<String, String> sources(Map<String, byte[]> snapshot, BooleanSupplier cancelled)
            throws Failure {
        var sources = new TreeMap<String, String>();
        var names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        int remaining = RunSnapshot.TOTAL_JAVA;
        for (var entry : snapshot.entrySet()) {
            check(cancelled);
            String path = entry.getKey();
            if (!path.startsWith("java/")) continue;
            if (!RunSnapshot.javaSource(path) || !ProjectClasses.accepts(primary(path).replace('/', '.')))
                throw new Failure(path, 1, 1, "Java 路径或包名无效，请使用 java/包名/类名.java 并避开保留包");
            if (!names.add(path)) throw new Failure(path, 1, 1, "Java 文件路径大小写冲突");
            byte[] bytes = entry.getValue();
            if (names.size() > RunSnapshot.JAVA_FILES || bytes.length > RunSnapshot.JAVA_FILE_BYTES || bytes.length > remaining)
                throw new Failure(path, 1, 1, "Java 源码超过文件数量或大小限制");
            remaining -= bytes.length;
            try {
                String source = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                sources.put(path, source);
            } catch (CharacterCodingException e) {
                throw new Failure(path, 1, 1, "Java 源码必须为 UTF-8");
            }
        }
        return sources;
    }

    private static String primary(String path) {
        return path.substring("java/".length(), path.length() - ".java".length());
    }

    private static ICompilationUnit unit(String path, String source) {
        // Ask ECJ to locate a mismatched declaration before emission. Keep the independent
        // binary-name checks below, including checks on nested and secondary classes.
        String[] segments = path.substring("java/".length(), path.lastIndexOf('/')).split("/");
        var expected = new char[segments.length][];
        for (int i = 0; i < segments.length; i++) expected[i] = segments[i].toCharArray();
        return new CompilationUnit(source.toCharArray(), path, "UTF-8") {
            @Override public char[][] getPackageName() { return expected; }
        };
    }

    static void check(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
            throw new CancellationException("Java 编译已取消");
    }

    public static Map<String, byte[]> compile(Map<String, byte[]> snapshot,
                                               BooleanSupplier cancelled) throws IOException {
        return compile(snapshot, Collections.emptyMap(), cancelled);
    }

    /** Dependencies are indexed by binary name (vendor.pkg.Outer$Inner). The returned
     * descriptor map contains only fresh project output, never the input classpath. */
    public static Map<String, byte[]> compile(Map<String, byte[]> snapshot, Map<String, byte[]> dependencies,
                                               BooleanSupplier cancelled) throws IOException {
        return compile(snapshot, dependencies, cancelled, null);
    }

    static Map<String, byte[]> compile(Map<String, byte[]> snapshot, Map<String, byte[]> dependencies,
                                        BooleanSupplier cancelled, JavaPlatformTypes.Source platformSource) throws IOException {
        check(cancelled);
        var sources = sources(snapshot, cancelled);
        if (sources.isEmpty() && dependencies.isEmpty()) return Collections.emptyMap();
        try {
            var platform = JavaPlatformTypes.open(dependencies, cancelled, platformSource);
            check(cancelled);
            if (sources.isEmpty()) return Collections.emptyMap();
            var units = new ICompilationUnit[sources.size()];
            int count = 0;
            for (var entry : sources.entrySet()) {
                String path = entry.getKey();
                if (platform.contains(primary(path)))
                    throw new Failure(path, 1, 1, "工程类与已有依赖或平台类冲突 " + primary(path).replace('/', '.'));
                units[count++] = unit(path, entry.getValue());
            }
            var output = new Output();
            int capacity = ProjectClasses.MAX_CLASSES - dependencies.size();
            var settings = new HashMap<String, String>();
            settings.put(CompilerOptions.OPTION_Compliance, "1.8");
            settings.put(CompilerOptions.OPTION_Source, "1.8");
            settings.put(CompilerOptions.OPTION_TargetPlatform, "1.8");
            settings.put(CompilerOptions.OPTION_Process_Annotations, CompilerOptions.DISABLED);
            settings.put(CompilerOptions.OPTION_LineNumberAttribute, CompilerOptions.GENERATE);
            settings.put(CompilerOptions.OPTION_SourceFileAttribute, CompilerOptions.GENERATE);
            settings.put(CompilerOptions.OPTION_MaxProblemPerUnit, "16");
            var compiler = new Compiler(platform, DefaultErrorHandlingPolicies.proceedWithAllProblems(),
                    new CompilerOptions(settings), result -> {
                check(cancelled);
                if (output.failure != null) return;
                String path = new String(result.getFileName()).replace('\\', '/');
                String source = sources.get(path);
                if (result.hasErrors()) {
                    var error = result.getErrors()[0];
                    output.failure = problem(path, source, error.getSourceStart(), explain(error, source));
                    return;
                }
                String primary = primary(path);
                for (var file : result.getClassFiles()) {
                    String name = new String(file.fileName());
                    if (!ProjectClasses.accepts(name.replace('/', '.')) ||
                            (!name.equals(primary) && !name.startsWith(primary + "$"))) {
                        output.failure = new Failure(path, 1, 1, "包名和顶层类必须与文件路径一致");
                        return;
                    }
                    byte[] bytes = file.getBytes();
                    if (output.classes.size() >= capacity) {
                        output.failure = new Failure(path, 1, 1, "Java 工程类与依赖（含 R）合计 "
                                + (output.classes.size() + dependencies.size() + 1) + " 个，超过上限 " + ProjectClasses.MAX_CLASSES + " 个");
                        return;
                    }
                    if ((output.remaining -= bytes.length) < 0) {
                        output.failure = new Failure(path, 1, 1, "Java Class 输出合计 " + (MAX_OUTPUT - output.remaining)
                                + " B，超过上限 " + MAX_OUTPUT + " B");
                        return;
                    }
                    if (platform.contains(name) ||
                            output.classes.put("L" + name + ";", bytes) != null) {
                        output.failure = new Failure(path, 1, 1, "重复或依赖、平台冲突类 " + name);
                        return;
                    }
                }
                if (!output.classes.containsKey("L" + primary + ";"))
                    output.failure = new Failure(path, 1, 1, "缺少与文件同名的顶层类");
            }, new DefaultProblemFactory(Locale.US));
            compiler.useSingleThread = true;
            compiler.compile(units);
            check(cancelled);
            if (output.failure != null) throw output.failure;
            return Collections.unmodifiableMap(output.classes);
        } catch (UncheckedIOException error) {
            throw error.getCause();
        } catch (StackOverflowError error) {
            throw new IOException("Java 源码嵌套过深", error);
        }
    }

    private static final class Output {
        final Map<String, byte[]> classes = new TreeMap<>();
        int remaining = MAX_OUTPUT;
        Failure failure;
    }
}
