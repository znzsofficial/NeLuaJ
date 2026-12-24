import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Run from the repository root with JDK 21. All inputs are handwritten compile-only declarations. */
public final class BuildPlatform {
    private static final Path API = Path.of("tools/java-platform/api");

    public static void main(String[] args) throws IOException {
        if (args.length != 1) throw new IllegalArgumentException("BuildPlatform <output.jar>");
        Path target = Path.of(args[0]).toAbsolutePath();
        Files.createDirectories(target.getParent());
        Path work = Files.createTempDirectory("nelua-platform-");
        try {
            Path src = Files.createDirectory(work.resolve("src"));
            Path out = Files.createDirectory(work.resolve("classes"));
            Path empty = Files.createDirectory(work.resolve("empty"));
            try (var files = Files.walk(API)) {
                for (Path file : files.filter(p -> p.toString().endsWith(".java.txt")).toList()) {
                    String name = API.relativize(file).toString();
                    Path copy = src.resolve(name.substring(0, name.length() - 4));
                    Files.createDirectories(copy.getParent());
                    Files.copy(file, copy);
                }
            }
            try (var files = Files.walk(src)) {
                compile(files.filter(Files::isRegularFile).sorted().toList(), empty, empty, out, true);
            }
            Path jar = work.resolve("platform.jar");
            try (var files = Files.walk(out); var zip = new ZipOutputStream(Files.newOutputStream(jar))) {
                for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                    String name = out.relativize(file).toString().replace('\\', '/');
                    if (!name.endsWith(".class") || !(name.startsWith("java/") || name.startsWith("android/")))
                        throw new IOException("Unexpected platform entry " + name);
                    var entry = new ZipEntry(name);
                    entry.setTimeLocal(LocalDateTime.of(2000, 1, 1, 0, 0));
                    zip.putNextEntry(entry);
                    Files.copy(file, zip);
                    zip.closeEntry();
                }
            }
            // Compile against the actual output with no workstation JDK or Android SDK on the path.
            Path test = work.resolve("Probe.java");
            Files.writeString(test, """
                    import java.util.*;
                    class Probe {
                        String labels(List<String> labels) {
                            Map<String, Integer> counts = new LinkedHashMap<>();
                            for (String label : labels) {
                                counts.put(label, counts.getOrDefault(label, 0) + 1);
                            }
                            List<String> sorted = new ArrayList<>(counts.keySet());
                            Collections.sort(sorted);
                            StringBuilder result = new StringBuilder();
                            for (String entry : sorted)
                                result.append(entry.toLowerCase(Locale.ROOT)).append(counts.get(entry));
                            return result.toString();
                        }
                        String title(android.widget.TextView view, int count) {
                            String label = "View " + view.getId() + ": " + Math.max(0, count);
                            view.setText(label);
                            return label;
                        }
                    }
                    """);
            compile(List.of(test), jar, empty, out, true);
            Files.writeString(test, "class Probe { void bad(java.util.List<String> xs) { xs.add(42); } }");
            compile(List.of(test), jar, empty, out, false);
            Files.writeString(test, "class Probe { java.io.File hidden; }");
            compile(List.of(test), jar, empty, out, false);
            Files.copy(jar, target, StandardCopyOption.REPLACE_EXISTING);
            System.out.println("Java platform checks passed: " + target + " (" + Files.size(target) + " bytes)");
        } finally {
            try (var files = Files.walk(work)) {
                for (Path path : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }

    private static void compile(List<Path> sources, Path platform, Path empty, Path out, boolean expected)
            throws IOException {
        var compiler = ToolProvider.getSystemJavaCompiler();
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var files = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            var options = List.of("-source", "8", "-target", "8", "-bootclasspath", platform.toString(),
                    "-classpath", empty.toString(), "-sourcepath", empty.toString(), "-proc:none", "-g:none",
                    "-Xlint:-options", "-d", out.toString());
            var task = compiler.getTask(null, files, diagnostics, options, null, files.getJavaFileObjectsFromPaths(sources));
            if (task.call() != expected) throw new IOException("Unexpected javac result " + diagnostics.getDiagnostics());
        }
    }
}
