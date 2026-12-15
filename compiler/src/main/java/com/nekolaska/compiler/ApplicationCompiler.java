package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import com.nekolaska.language.ApplicationModules;
import com.nekolaska.language.LuaLexer;
import com.nekolaska.language.NeLuaSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

/** Bounded application snapshot. Compilation never invokes a script or installs host libraries. */
public final class ApplicationCompiler {

    private static final int MAX_MODULES = ApplicationModules.MAX_MODULES, MAX_BYTES = ApplicationModules.MAX_BYTES;
    private static final int MAX_ENTRIES = ApplicationModules.MAX_ENTRIES;

    private ApplicationCompiler() {}

    public record Diagnostic(String path, String stage, String status, String message,
                             Integer generatedLine, Integer originalLine) {}
    /** Nonnegative positions are UTF-16 offsets. Synthetic symbols have unique IDs below -1.
     * Cells require reference identity. */
    public record Site(int offset, String results, List<Integer> locals, List<Integer> cells, int temporaryCount) {
        public boolean pendingValues() { return temporaryCount != 0; }
        public Site { locals = List.copyOf(locals); cells = List.copyOf(cells); }
    }
    /** The root chunk uses -1. Offsets are in resume state order, starting at state 1. */
    public record Frame(int functionOffset, int capacity, List<Integer> offsets) {
        public Frame { offsets = List.copyOf(offsets); }
    }
    public record Report(String path, String module, List<String> imports, List<Site> suspensions, List<Frame> frames) {
        public Report {
            imports = List.copyOf(imports);
            suspensions = List.copyOf(suspensions);
            frames = List.copyOf(frames);
        }
    }
    /** No partial artifacts on failure. Successful artifacts are keyed by logical source path. */
    public record Result(List<Diagnostic> diagnostics, List<Report> reports, Map<String, LuaCompiler.Compiled> artifacts) {
        public Result {
            diagnostics = List.copyOf(diagnostics);
            reports = List.copyOf(reports);
            artifacts = Collections.unmodifiableMap(new LinkedHashMap<>(artifacts));
        }
        public boolean ok() { return diagnostics.isEmpty(); }
    }

    private static Diagnostic projectError(String path, String message) {
        return new Diagnostic(path, "PROJECT", "REJECTED", message, null, null);
    }

    /** Pass a stable snapshot with slash-separated paths, including any unsaved buffers. */
    public static Result compile(Map<String, String> sources) {
        return compile(sources, null);
    }

    private static Result compile(Map<String, String> sources, HybridModules hybrid) {
        List<Diagnostic> errors = new ArrayList<>();
        List<Report> reports = new ArrayList<>();
        Map<String, LuaCompiler.Compiled> artifacts = new LinkedHashMap<>();
        if (sources.size() > MAX_MODULES)
            return new Result(List.of(projectError("", "Too many modules")), reports, artifacts);
        Map<String, String> modules = new TreeMap<>();
        int remaining = MAX_BYTES;
        for (var entry : sources.entrySet()) {
            String path = entry.getKey(), source = entry.getValue();
            String name = ApplicationModules.name(path);
            if (name == null) {
                errors.add(projectError(path == null ? "" : path, "Invalid module path"));
                continue;
            }
            if (source == null || source.length() > LuaLexer.MAX_BYTES
                    || !StandardCharsets.UTF_8.newEncoder().canEncode(source)) {
                errors.add(projectError(path, "Missing, oversized or invalid UTF-8 source"));
                continue;
            }
            int size = source.getBytes(StandardCharsets.UTF_8).length;
            remaining -= size;
            if (size > LuaLexer.MAX_BYTES || remaining < 0) {
                errors.add(projectError(path, "Source budget exceeded"));
                break;
            }
            if (modules.putIfAbsent(name, path) != null) errors.add(projectError(path, "Duplicate module " + name));
        }
        if (!modules.containsKey("main")) errors.add(projectError("", "Missing module main"));
        if (!errors.isEmpty()) return new Result(errors, reports, artifacts);

        int bytecodeBudget = MAX_BYTES;
        int reportBudget = 524288;
        for (var module : modules.entrySet()) {
            String path = module.getValue();
            String source = sources.get(path);
            var modern = NeLuaSource.enabled(source) ? NeLuaSource.analyze(source) : null;
            if (modern != null && !modern.getIssues().isEmpty()) {
                for (var issue : modern.getIssues()) {
                    errors.add(new Diagnostic(path, "FRONTEND", "NELUA", issue.getMessage(), null,
                            NeLuaSource.line(source, issue.getOffset())));
                }
                continue;
            }
            var result = LuaCompiler.compile(path, source, Dialect.APPLICATION, (file, input) -> {
                ProgramMetadata metadata = ((CompilerInput.Locals) input).getMetadata();
                List<Site> sites = new ArrayList<>();
                for (int i = 0; i < metadata.getSuspensions().size(); i++) {
                    var live = metadata.getLiveAcross().get(i);
                    sites.add(new Site(live.getOffset(), metadata.getSuspensions().get(i).getResults().name(),
                            live.getLocals(), live.getCells(), live.getTemporaryCount()));
                }
                var frames = metadata.getFrames().stream().map(frame -> new Frame(
                        frame.getFunctionOffset(), frame.getCapacity(),
                        frame.getStates().stream().map(state -> state.getLive().getOffset()).toList()
                )).toList();
                reports.add(new Report(file, module.getKey(), List.copyOf(metadata.getImports()), sites, frames));
                for (String dependency : metadata.getImports()) {
                    if (!modules.containsKey(dependency)) errors.add(projectError(file, "Missing module " + dependency));
                }
                var vm = LuaVmBackend.emit(file, input);
                if (hybrid != null && vm instanceof LuaCompiler.Compiled) hybrid.consider(file, input);
                return vm;
            });
            if (result instanceof LuaCompiler.Failure failure) {
                errors.add(new Diagnostic(path, failure.stage().name(), failure.status().name(),
                        failure.message(), failure.generatedLine(), failure.originalLine()));
            } else {
                var chunk = (LuaCompiler.Compiled) result;
                int size = chunk.bytecode().length;
                bytecodeBudget -= size;
                if (size > LuaLexer.MAX_BYTES || bytecodeBudget < 0) {
                    errors.add(projectError(path, "Bytecode budget exceeded"));
                    break;
                }
                artifacts.put(path, chunk);
            }
            if (!reports.isEmpty() && reports.getLast().path().equals(path)) {
                for (Site site : reports.getLast().suspensions())
                    reportBudget -= 1 + site.locals().size() + site.cells().size();
                if (reportBudget < 0) {
                    reports.removeLast();
                    errors.add(projectError(path, "Suspension report budget exceeded"));
                    break;
                }
            }
        }
        return new Result(errors, reports, errors.isEmpty() ? artifacts : Map.of());
    }

    // Inspect each ancestor, including Windows junctions, before opening any directory.
    private static BasicFileAttributes inspect(Path path) throws IOException {
        var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attrs.isSymbolicLink() || attrs.isOther()) throw new IOException("Unexpected link or device: " + path);
        return attrs;
    }

    private static Path checked(Path path) throws IOException {
        Path absolute = path.toAbsolutePath();
        Path prefix = absolute.getRoot();
        for (Path component : absolute) {
            prefix = prefix.resolve(component).normalize();
            if (!Files.notExists(prefix, LinkOption.NOFOLLOW_LINKS)) inspect(prefix);
        }
        return prefix;
    }

    static Result check(Path input) throws IOException {
        return check(input, null);
    }

    private static Result check(Path input, HybridModules hybrid) throws IOException {
        Path root = checked(input);
        if (!inspect(root).isDirectory()) throw new IOException("Expected a project directory: " + root);
        Map<String, String> sources = new TreeMap<>();
        ArrayDeque<Path> dirs = new ArrayDeque<>();
        dirs.add(root);
        int entries = 0, remaining = MAX_BYTES;
        while (!dirs.isEmpty()) {
            try (var paths = Files.newDirectoryStream(dirs.remove())) {
                for (Path path : paths) {
                    if (++entries > MAX_ENTRIES) throw new IOException("Project entry limit exceeded");
                    var attrs = inspect(path);
                    if (attrs.isDirectory()) dirs.add(path);
                    else if (attrs.isRegularFile() && path.toString().endsWith(".lua")) {
                        if (sources.size() >= MAX_MODULES) throw new IOException("Too many modules");
                        String text = CompilerCli.readSource(path);
                        remaining -= text.getBytes(StandardCharsets.UTF_8).length;
                        if (remaining < 0) throw new IOException("Source budget exceeded");
                        sources.put(root.relativize(path).toString().replace(java.io.File.separatorChar, '/'), text);
                    }
                }
            }
        }
        return compile(sources, hybrid);
    }

    static Result project(Path input, Path output) throws IOException {
        return project(input, output, null);
    }

    static Result project(Path input, Path output, HybridModules hybrid) throws IOException {
        Path root = checked(input);
        Path stage = checked(output);
        if (stage.startsWith(root) || root.startsWith(stage)) throw new IOException("Overlapping project directories");
        if (Files.exists(stage, LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(stage.toString());
        Result result = check(root, hybrid);
        if (!result.ok()) return result;
        Files.createDirectories(stage.getParent());
        Files.createDirectory(stage);
        if (hybrid != null) {
            hybrid.write(stage, result);
            return result;
        }
        StringBuilder index = new StringBuilder();
        for (var entry : result.artifacts().entrySet()) {
            Path target = stage.resolve(entry.getKey() + "c");
            Files.createDirectories(target.getParent());
            Files.write(target, entry.getValue().bytecode(), StandardOpenOption.CREATE_NEW);
            index.append(entry.getKey()).append('\n');
        }
        // The module index is the completion marker; incomplete output is never loadable.
        Files.writeString(stage.resolve("modules.list"), index, StandardOpenOption.CREATE_NEW);
        return result;
    }

    public static void main(String[] args) throws IOException {
        boolean hybrid = args.length == 3 && args[2].equals("--hybrid");
        if (!hybrid && args.length != 2) throw new IllegalArgumentException("Expected source and staging directories [--hybrid]");
        Result result = project(Path.of(args[0]), Path.of(args[1]), hybrid ? new HybridModules() : null);
        if (!result.ok()) throw new IOException(result.diagnostics().toString());
    }
}
