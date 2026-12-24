package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import com.nekolaska.language.ApplicationModules;
import com.nekolaska.language.ApplicationGraph;
import com.nekolaska.language.NeLuaSource;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

/** Bounded application snapshot. Compilation never invokes a script or installs host libraries. */
public final class ApplicationCompiler {
    /** One backend for the entire snapshot. No per-module source fallback. */
    public enum Target {
        SOURCE(LuaVmBackend::emit), DIRECT(DirectVmBackend::emit);

        private final LuaCompiler.Backend backend;
        Target(LuaCompiler.Backend backend) { this.backend = backend; }
    }

    private static final int MAX_MODULES = ApplicationModules.MAX_MODULES;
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
        return compile(sources, Target.SOURCE);
    }

    public static Result compile(Map<String, String> sources, Target target) {
        return compile(sources, target, null);
    }

    private static Result compile(Map<String, String> sources, Target target, HybridModules hybrid) {
        Objects.requireNonNull(target);
        List<Diagnostic> errors = new ArrayList<>();
        List<Report> reports = new ArrayList<>();
        Map<String, LuaCompiler.Compiled> artifacts = new LinkedHashMap<>();
        var graph = new ApplicationGraph(sources.keySet());
        for (var problem : graph.getProblems()) errors.add(projectError(problem.getPath(), problem.getMessage()));
        if (!errors.isEmpty()) return new Result(errors, reports, artifacts);
        var sourceBudget = new ApplicationGraph.Budget();
        for (var path : graph.getModules().values()) {
            if (!sourceBudget.take(sources.get(path))) {
                errors.add(projectError(path, "Invalid UTF-8 source or source budget exceeded"));
                return new Result(errors, reports, artifacts);
            }
        }

        var bytecodeBudget = new ApplicationGraph.Budget();
        int reportBudget = 524288;
        for (var module : graph.getModules().entrySet()) {
            String path = module.getValue();
            String source = sources.get(path);
            var prepared = Preparation.prepare(source, Dialect.APPLICATION);
            if (prepared.getInput() == null) {
                for (var issue : prepared.getModernIssues()) {
                    errors.add(new Diagnostic(path, "FRONTEND", "NELUA", issue.getMessage(), null,
                            NeLuaSource.line(source, issue.getOffset())));
                }
                if (prepared.getModernIssues().isEmpty()) {
                    var issue = prepared.getIssue();
                    String status = prepared.getStatus().name();
                    errors.add(new Diagnostic(path, "FRONTEND", status, issue == null ? status : issue.getMessage(),
                            null, issue == null ? null : NeLuaSource.line(source, issue.getOffset())));
                }
                continue;
            }
            var input = (CompilerInput.Locals) prepared.getInput();
            var report = report(path, module.getKey(), input.getMetadata());
            reports.add(report);
            for (String dependency : report.imports()) {
                var problem = graph.dependency(dependency);
                if (problem != null) errors.add(projectError(path, problem.getMessage()));
            }
            var result = target.backend.emit(path, input);
            if (result instanceof LuaCompiler.Failure failure) {
                errors.add(new Diagnostic(path, failure.stage().name(), failure.status().name(),
                        failure.message(), failure.generatedLine(), failure.originalLine()));
            } else {
                var chunk = (LuaCompiler.Compiled) result;
                if (hybrid != null) hybrid.consider(path, input);
                int size = chunk.bytecode().length;
                if (!bytecodeBudget.take(size)) {
                    errors.add(projectError(path, "Bytecode budget exceeded"));
                    break;
                }
                artifacts.put(path, chunk);
            }
            for (Site site : report.suspensions())
                reportBudget -= 1 + site.locals().size() + site.cells().size();
            if (reportBudget < 0) {
                reports.removeLast();
                errors.add(projectError(path, "Suspension report budget exceeded"));
                break;
            }
        }
        return new Result(errors, reports, errors.isEmpty() ? artifacts : Map.of());
    }

    private static Report report(String path, String module, ProgramMetadata metadata) {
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
        return new Report(path, module, List.copyOf(metadata.getImports()), sites, frames);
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
        return check(input, Target.SOURCE);
    }

    public static Result check(Path input, Target target) throws IOException {
        return check(input, target, null);
    }

    private static Result check(Path input, Target target, HybridModules hybrid) throws IOException {
        Path root = checked(input);
        if (!inspect(root).isDirectory()) throw new IOException("Expected a project directory: " + root);
        Map<String, String> sources = new TreeMap<>();
        ArrayDeque<Path> dirs = new ArrayDeque<>();
        dirs.add(root);
        int entries = 0;
        var budget = new ApplicationGraph.Budget();
        while (!dirs.isEmpty()) {
            try (var paths = Files.newDirectoryStream(dirs.remove())) {
                for (Path path : paths) {
                    if (++entries > MAX_ENTRIES) throw new IOException("Project entry limit exceeded");
                    var attrs = inspect(path);
                    if (attrs.isDirectory()) dirs.add(path);
                    else if (attrs.isRegularFile() && path.toString().endsWith(".lua")) {
                        if (sources.size() >= MAX_MODULES) throw new IOException("Too many modules");
                        String text = CompilerCli.readSource(path);
                        if (!budget.take(text)) throw new IOException("Source budget exceeded");
                        sources.put(root.relativize(path).toString().replace(java.io.File.separatorChar, '/'), text);
                    }
                }
            }
        }
        return compile(sources, target, hybrid);
    }

    static Result project(Path input, Path output) throws IOException {
        return project(input, output, Target.SOURCE);
    }

    static Result project(Path input, Path output, HybridModules hybrid) throws IOException {
        return project(input, output, Target.SOURCE, hybrid);
    }

    public static Result project(Path input, Path output, Target backend) throws IOException {
        return project(input, output, backend, null);
    }

    private static Result project(Path input, Path output, Target backend, HybridModules hybrid) throws IOException {
        Path root = checked(input);
        Path stage = checked(output);
        if (stage.startsWith(root) || root.startsWith(stage)) throw new IOException("Overlapping project directories");
        if (Files.exists(stage, LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(stage.toString());
        Result result = check(root, backend, hybrid);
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
        boolean direct = args.length == 3 && args[2].equals("--direct");
        if (!hybrid && !direct && args.length != 2)
            throw new IllegalArgumentException("Expected source and staging directories [--hybrid|--direct]");
        Result result = project(Path.of(args[0]), Path.of(args[1]), direct ? Target.DIRECT : Target.SOURCE,
                hybrid ? new HybridModules() : null);
        if (!result.ok()) throw new IOException(result.diagnostics().toString());
    }
}
