import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipFile;

import org.eclipse.jdt.internal.compiler.Compiler;
import org.eclipse.jdt.internal.compiler.DefaultErrorHandlingPolicies;
import org.eclipse.jdt.internal.compiler.batch.CompilationUnit;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFormatException;
import org.eclipse.jdt.internal.compiler.env.ICompilationUnit;
import org.eclipse.jdt.internal.compiler.env.INameEnvironment;
import org.eclipse.jdt.internal.compiler.env.NameEnvironmentAnswer;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory;

/** Standalone feasibility probe. No application code or annotation processor runs here. */
public final class JavaProbe {
    private static final String FILE = "java/demo/Greeting.java";
    private static final String SOURCE = """
            package demo;
            public class Greeting {
                public static String text(android.view.View view) {
                    return "Hi " + view.getId();
                }
            }
            """;

    private static final class Platform implements INameEnvironment {
        private final ZipFile jar;
        private final Set<String> packages = new HashSet<>();

        Platform(ZipFile jar) {
            this.jar = jar;
            // Some jars omit directory entries.
            jar.stream().map(entry -> entry.getName()).filter(n -> n.endsWith(".class")).forEach(n -> {
                for (int i = n.lastIndexOf('/'); i > 0; i = n.lastIndexOf('/', i - 1)) {
                    if (!packages.add(n.substring(0, i))) break;
                }
            });
        }

        private static String prefix(char[][] parts) {
            var s = new StringBuilder();
            if (parts != null) for (var part : parts) s.append(part).append('/');
            return s.toString();
        }

        @Override public boolean isPackage(char[][] parent, char[] name) {
            return packages.contains(prefix(parent) + new String(name));
        }

        @Override public NameEnvironmentAnswer findType(char[][] parts) {
            String path = prefix(parts);
            return read(path.substring(0, path.length() - 1));
        }

        @Override public NameEnvironmentAnswer findType(char[] name, char[][] parent) {
            return read(prefix(parent) + new String(name));
        }

        private NameEnvironmentAnswer read(String path) {
            String key = path + ".class";
            var entry = jar.getEntry(key);
            if (entry == null) return null;
            try (var stream = jar.getInputStream(entry)) {
                return new NameEnvironmentAnswer(new ClassFileReader(stream.readAllBytes(), key.toCharArray()), null);
            } catch (IOException | ClassFormatException ex) {
                throw new IllegalStateException(key, ex);
            }
        }

        @Override public void cleanup() {} // Caller owns the read-only ZIP.
    }

    private static byte[] compile(Platform platform, String source, String expectedError) {
        var options = new CompilerOptions(Map.of(
                CompilerOptions.OPTION_Compliance, "1.8",
                CompilerOptions.OPTION_Source, "1.8",
                CompilerOptions.OPTION_TargetPlatform, "1.8",
                CompilerOptions.OPTION_Process_Annotations, CompilerOptions.DISABLED));
        var classes = new java.util.ArrayList<byte[]>();
        var errors = new java.util.ArrayList<Integer>();
        var compiler = new Compiler(platform, DefaultErrorHandlingPolicies.proceedWithAllProblems(), options, result -> {
            if (result.hasErrors()) {
                for (var error : result.getErrors()) {
                    int start = error.getSourceStart();
                    int column = start - source.lastIndexOf('\n', start - 1);
                    String path = new String(error.getOriginatingFileName()).replace('\\', '/');
                    if (!FILE.equals(path) || error.getSourceLineNumber() != 4) throw new AssertionError(error);
                    System.out.printf("%s:%d:%d %s%n", path, error.getSourceLineNumber(), column, error.getMessage());
                    errors.add(start);
                }
            } else {
                for (var file : result.getClassFiles()) {
                    if (!"demo/Greeting".equals(new String(file.fileName()))) throw new AssertionError();
                    classes.add(file.getBytes());
                }
            }
        }, new DefaultProblemFactory(Locale.US));
        compiler.compile(new ICompilationUnit[]{new CompilationUnit(source.toCharArray(), FILE, "UTF-8")});
        if (expectedError != null) {
            if (!classes.isEmpty() || !errors.contains(source.indexOf(expectedError))) throw new AssertionError(errors);
            return null;
        }
        if (!errors.isEmpty() || classes.size() != 1) throw new AssertionError(errors);
        return classes.get(0);
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 2) throw new IllegalArgumentException("JavaProbe <android.jar> <new-output-dir>");
        var output = Files.createDirectory(Path.of(args[1]));
        try (var jar = new ZipFile(args[0])) {
            var platform = new Platform(jar);
            var original = compile(platform, SOURCE, null);
            compile(platform, SOURCE.replace("getId", "wrong"), "wrong");
            compile(platform, SOURCE.replace("getId()", "getId(]"), "]");
            var edited = compile(platform, SOURCE.replace("Hi ", "Updated "), null);
            if (java.util.Arrays.equals(original, edited)) throw new AssertionError("Stale class");
            var file = Files.createDirectory(output.resolve("demo")).resolve("Greeting.class");
            Files.write(file, edited);
            System.out.println("PASS " + file + " (" + edited.length + " bytes)");
        }
    }
}
