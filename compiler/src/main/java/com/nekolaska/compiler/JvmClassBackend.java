package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import com.nekolaska.editor.LuaLocalLowering.Status;
import org.objectweb.asm.ClassTooLargeException;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodTooLargeException;
import org.objectweb.asm.MethodVisitor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import static org.objectweb.asm.Opcodes.*;

/** Experimental scalar target. Never defines a class or retries a rejected input on the VM. */
public final class JvmClassBackend {
    private JvmClassBackend() {}

    public static final class Compiled implements LuaCompiler.Artifact {
        private final String name;
        private final String binaryName;
        private final List<Integer> functionLines;
        private final byte[] bytes;

        Compiled(String name, String binaryName, byte[] bytes) {
            this(name, binaryName, bytes, List.of());
        }

        Compiled(String name, String binaryName, byte[] bytes, List<Integer> functionLines) {
            this.functionLines = List.copyOf(functionLines);
            this.name = name;
            this.binaryName = binaryName;
            this.bytes = bytes;
        }

        @Override public String name() { return name; }
        public String binaryName() { return binaryName; }
        public List<Integer> functionLines() { return functionLines; }
        public byte[] bytecode() { return bytes.clone(); }
    }

    public static LuaCompiler.Result compile(String name, String source) {
        return LuaCompiler.compile(name, source, Dialect.LOCAL_PLUS, JvmClassBackend::emit);
    }

    /** Runtime-backed ABI. Unlike the scalar target this requires a live, caller-owned Globals. */
    public static LuaCompiler.Result compileDynamic(String name, String source) {
        return LuaCompiler.compile(name, source, Dialect.APPLICATION, DynamicClassEmitter::emit);
    }

    static String binaryName(String name, String source) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(name.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            return "com.nekolaska.generated.Chunk_" +
                    HexFormat.of().formatHex(digest.digest(source.getBytes(StandardCharsets.UTF_8)), 0, 16);
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static LuaCompiler.Result emit(String name, CompilerInput input) {
        if (!(input instanceof CompilerInput.Locals locals))
            return failure(Status.UNSUPPORTED, "Bound locals required", null);
        // SourceFile is a modified UTF-8 constant (at most three bytes per UTF-16 unit).
        if (name.length() > 65535 / 3) return failure(Status.LIMIT, "Source name too long", null);
        String binary = binaryName(name, locals.getSource());
        var writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        writer.visit(V1_8, ACC_PUBLIC | ACC_FINAL | ACC_SUPER, binary.replace('.', '/'),
                null, "java/lang/Object", null);
        writer.visitSource(name, null);
        var unit = new Unit(writer, binary.replace('.', '/'), locals);
        try {
            unit.emit(new Function("run", 0, List.of()), List.of(), locals.getBody(), ACC_PUBLIC);
            writer.visitEnd();
            return new Compiled(name, binary, writer.toByteArray());
        } catch (Rejected e) {
            return failure(e.status, e.getMessage(), unit.line);
        } catch (ClassTooLargeException | MethodTooLargeException | StackOverflowError exhausted) {
            return failure(Status.LIMIT, "JVM method budget exceeded", null);
        }
    }

    static LuaCompiler.Failure failure(Status status, String reason, Integer line) {
        return new LuaCompiler.Failure(LuaCompiler.Stage.TARGET, status, reason, null, line);
    }

    private static final class Rejected extends RuntimeException {
        final Status status;
        Rejected(Status status, String message) {
            super(message, null, false, false);
            this.status = status;
        }
    }

    private record Function(String name, int arity, List<Integer> cells) {
        String descriptor() { return "(" + "J".repeat(arity) + "[J".repeat(cells.size()) + ")J"; }
    }

    // Traverse nested function bodies immediately, sharing the source cursor but never local slots.
    private static final class Unit {
        final ClassWriter writer;
        final String owner;
        final String source;
        final ProgramMetadata metadata;
        final Map<Integer, Function> functions = new HashMap<>();
        int cursor;
        int line = 1;

        Unit(ClassWriter writer, String owner, CompilerInput.Locals locals) {
            this.writer = writer;
            this.owner = owner;
            this.source = locals.getSource();
            this.metadata = locals.getMetadata();
        }

        void emit(Function fn, List<Integer> parameters, List<Statement> body, int access) {
            var method = writer.visitMethod(access | ACC_STATIC, fn.name(), fn.descriptor(), null, null);
            method.visitCode();
            var code = new Code(this, method);
            for (int symbol : parameters) code.boxIfCaptured(symbol, code.allocate(symbol));
            int hidden = parameters.size() * 2;
            for (int symbol : fn.cells()) code.slots.put(symbol, hidden++);
            if (!code.block(body))
                throw new Rejected(Status.UNSUPPORTED, "An integer return is required on every path");
            method.visitMaxs(0, 0);
            method.visitEnd();
        }

        void define(Statement.LocalFunction local) {
            if (local.getAsync()) throw new Rejected(Status.UNSUPPORTED, "Async functions require the VM");
            int arity = local.getParameters().size();
            // A reference to an earlier function needs its environment too. Functions
            // cannot escape, so all these cells are reachable in the enclosing scope.
            var cells = new LinkedHashSet<Integer>();
            for (int symbol : local.getCaptures()) {
                if (symbol == local.getSymbol()) continue;
                var target = functions.get(symbol);
                if (target == null) cells.add(symbol);
                else cells.addAll(target.cells());
            }
            if (arity * 2 + cells.size() > 255)
                throw new Rejected(Status.LIMIT, "Too many JVM parameter slots");
            var fn = new Function("fn$" + local.getSymbol(), arity, List.copyOf(cells));
            functions.put(local.getSymbol(), fn);
            emit(fn, local.getParameters(), local.getBody(), ACC_PRIVATE);
        }

        // Statements occur in source order. Both CRLF and LFCR count once.
        void mark(MethodVisitor method, int offset) {
            while (cursor < offset) {
                char c = source.charAt(cursor++);
                if (c == '\n' || c == '\r') {
                    line++;
                    if (cursor < offset && source.charAt(cursor) == (c == '\r' ? '\n' : '\r')) cursor++;
                }
            }
            if (line > 65535) throw new Rejected(Status.LIMIT, "JVM line number limit");
            var label = new Label();
            method.visitLabel(label);
            method.visitLineNumber(line, label);
        }

    }

    private static final class Code {
        private final Unit unit;
        private final MethodVisitor method;
        private final Map<Integer, Integer> slots = new HashMap<>();

        Code(Unit unit, MethodVisitor method) {
            this.unit = unit;
            this.method = method;
        }

        private int allocate(int symbol) {
            if (slots.size() >= 200) throw new Rejected(Status.LIMIT, "Too many active locals");
            int slot = slots.size() * 2;
            slots.put(symbol, slot);
            return slot;
        }

        // Each dynamic declaration owns a fresh cell, including loop iterations and
        // recursive activations. The reference reuses the initialized long's first slot.
        private void boxIfCaptured(int symbol, int slot) {
            if (!unit.metadata.isCaptured(symbol)) return;
            method.visitInsn(ICONST_1);
            method.visitIntInsn(NEWARRAY, T_LONG);
            method.visitInsn(DUP);
            method.visitInsn(ICONST_0);
            method.visitVarInsn(LLOAD, slot);
            method.visitInsn(LASTORE);
            method.visitVarInsn(ASTORE, slot);
        }

        // True only when there is no edge from the block to its successor.
        boolean block(List<Statement> body) {
            boolean returned = false;
            for (var stmt : body) {
                unit.mark(method, stmt.getSpan().getStart());
                if (returned) throw new Rejected(Status.UNSUPPORTED, "Statements after nested return");
                if (stmt instanceof Statement.Declare decl) {
                    if (decl.getSymbols().size() != decl.getInitializers().size())
                        throw new Rejected(Status.UNSUPPORTED, "Each local requires one integer initializer");
                    // Every initializer sees only preceding declarations, never its new binding.
                    for (var value : decl.getInitializers()) value(value);
                    for (int i = decl.getSymbols().size() - 1; i >= 0; i--) {
                        int symbol = decl.getSymbols().get(i);
                        int slot = allocate(symbol);
                        method.visitVarInsn(LSTORE, slot);
                        boxIfCaptured(symbol, slot);
                    }
                } else if (stmt instanceof Statement.Store store) {
                    int slot = slot(store.getSymbol());
                    if (unit.metadata.isCaptured(store.getSymbol())) {
                        method.visitVarInsn(ALOAD, slot);
                        method.visitInsn(ICONST_0);
                        value(store.getValue());
                        method.visitInsn(LASTORE);
                    } else {
                        value(store.getValue());
                        method.visitVarInsn(LSTORE, slot);
                    }
                } else if (stmt instanceof Statement.Scope scope) {
                    returned = block(scope.getBody());
                } else if (stmt instanceof Statement.LocalFunction fn) {
                    unit.define(fn);
                } else if (stmt instanceof Statement.Effect effect && effect.getCall() instanceof Value.Apply call) {
                    invoke(call);
                    method.visitInsn(POP2);
                } else if (stmt instanceof Statement.Choose choice) {
                    returned = choose(choice.getArms());
                } else if (stmt instanceof Statement.While loop) {
                    var start = new Label();
                    var done = new Label();
                    method.visitLabel(start);
                    jumpIfFalse(loop.getTest(), done);
                    if (!block(loop.getBody())) method.visitJumpInsn(GOTO, start);
                    method.visitLabel(done);
                } else if (stmt instanceof Statement.Exit exit && exit.getValues().size() == 1) {
                    value(exit.getValues().getFirst());
                    method.visitInsn(LRETURN);
                    returned = true;
                } else throw new Rejected(Status.UNSUPPORTED, "Expected integer locals and one result");
            }
            for (var stmt : body) {
                if (stmt instanceof Statement.Declare decl) decl.getSymbols().forEach(slots::remove);
                if (stmt instanceof Statement.LocalFunction fn) unit.functions.remove(fn.getSymbol());
            }
            return returned;
        }

        private boolean choose(List<Arm> arms) {
            var done = new Label();
            boolean allReturn = true;
            for (var arm : arms) {
                var next = new Label();
                if (arm.getTest() != null) {
                    unit.mark(method, arm.getTest().getSpan().getStart());
                    jumpIfFalse(arm.getTest(), next);
                }
                if (!block(arm.getBody())) {
                    allReturn = false;
                    if (arm.getTest() != null) method.visitJumpInsn(GOTO, done);
                }
                if (arm.getTest() != null) method.visitLabel(next);
            }
            method.visitLabel(done);
            return allReturn && arms.getLast().getTest() == null;
        }

        private void jumpIfFalse(Value test, Label next) {
            if (test instanceof Value.Binary binary) {
                int inverse = switch (binary.getOperation()) {
                    case "==" -> IFNE;
                    case "~=" -> IFEQ;
                    case "<" -> IFGE;
                    case "<=" -> IFGT;
                    case ">" -> IFLE;
                    case ">=" -> IFLT;
                    default -> -1;
                };
                if (inverse != -1) {
                    value(binary.getLeft());
                    value(binary.getRight());
                    method.visitInsn(LCMP);
                    method.visitJumpInsn(inverse, next);
                    return;
                }
            }
            if (test instanceof Value.Constant c && c.getKind() == ValueKind.BOOLEAN) {
                method.visitInsn(c.getSpelling().equals("true") ? ICONST_1 : ICONST_0);
            } else {
                value(test);
                method.visitInsn(POP2);
                method.visitInsn(ICONST_1); // every Lua integer, including zero, is truthy
            }
            method.visitJumpInsn(IFEQ, next);
        }

        private void invoke(Value.Apply call) {
            Function fn = call.getCallee() instanceof Value.Read read
                    ? unit.functions.get(read.getSymbol()) : null;
            if (fn == null || fn.arity() != call.getArguments().size())
                throw new Rejected(Status.UNSUPPORTED, "Expected a direct local call with exact arity");
            call.getArguments().forEach(this::value);
            for (int symbol : fn.cells()) method.visitVarInsn(ALOAD, slot(symbol));
            method.visitMethodInsn(INVOKESTATIC, unit.owner, fn.name(), fn.descriptor(), false);
        }

        private int slot(int symbol) {
            Integer slot = slots.get(symbol);
            if (slot == null) throw new Rejected(Status.UNSUPPORTED, "No live integer binding");
            return slot;
        }

        // Reads are safe because every live slot is initialized and all writes prove a long.
        private void value(Value expr) {
            if (expr instanceof Value.Constant c && c.getKind() == ValueKind.INTEGER) {
                method.visitLdcInsn(Long.parseLong(c.getSpelling()));
            } else if (expr instanceof Value.Apply call) {
                invoke(call);
            } else if (expr instanceof Value.Read read) {
                int slot = slot(read.getSymbol());
                if (unit.metadata.isCaptured(read.getSymbol())) {
                    method.visitVarInsn(ALOAD, slot);
                    method.visitInsn(ICONST_0);
                    method.visitInsn(LALOAD);
                } else method.visitVarInsn(LLOAD, slot);
            } else if (expr instanceof Value.Negate neg) {
                value(neg.getOperand());
                method.visitInsn(LNEG);
            } else if (expr instanceof Value.Binary binary) {
                value(binary.getLeft());
                value(binary.getRight());
                method.visitInsn(switch (binary.getOperation()) {
                    case "+" -> LADD;
                    case "-" -> LSUB;
                    case "*" -> LMUL;
                    default -> throw new Rejected(Status.UNSUPPORTED, "Unsupported integer operator");
                });
            } else throw new Rejected(Status.UNSUPPORTED, "Expected an integer operand");
        }
    }
}
