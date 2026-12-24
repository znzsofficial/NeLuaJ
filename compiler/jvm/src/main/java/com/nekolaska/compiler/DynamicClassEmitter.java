package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Status;
import org.luajvm.compiler.Lexer;
import org.luajvm.core.LuaError;
import org.luajvm.core.LuaValue;
import org.objectweb.asm.*;

import java.nio.charset.StandardCharsets;
import java.util.*;

import static com.nekolaska.compiler.ClassCapabilities.*;
import static com.nekolaska.compiler.LuaDescriptors.*;
import static org.objectweb.asm.Opcodes.*;

/** Direct bytecode for APPLICATION's dynamic subset. The emitted class links only
 * to runtime-core and the JDK. Both run overloads require the state lock.
 * No implicit lookup of Java classes, module loading or coroutine suspension. */
final class DynamicClassEmitter implements CallEmitter.Operands {
    private static final String THREAD = CORE + "LuaThread";
    private static final String ENTRY = "(L" + GLOBALS + ";" + A + ")" + A;
    private static final String CELLS = "[" + V;
    private static final String INIT = "(L" + GLOBALS + ";I" + CELLS + ")V";
    private static final String BODY = "(L" + GLOBALS + ";" + A + CELLS + ")" + A;
    private static final String STRING = "Ljava/lang/String;";
    private final MethodVisitor out;
    private final Functions functions;
    private final CallEmitter calls;
    private int nextSlot = 2; // Globals and the loader's Varargs.
    private int firstExtra = 1;
    private Integer variadic = Value.Varargs.CHUNK;
    private final LexicalSlots slots = new LexicalSlots();
    private final int[] lines;
    private int line = 1;
    private int location;
    private int guards = -1;
    private CleanupFlow cleanupFlow;
    private static final String GENERIC = VM + "GenericFor", ITER = "L" + GENERIC + ";";
    private static final String PROTECTED = GENERIC + "$Protected";
    private final ProtectedFlow protectedFlow = new ProtectedFlow();
    private final Label handler = new Label();
    private static final String ERROR = CORE + "LuaError";

    private DynamicClassEmitter(MethodVisitor out, Functions functions, int[] lines) {
        this.out = out;
        this.functions = functions;
        this.calls = new CallEmitter(out, this, functions.javaCalls);
        this.lines = lines;
    }

    private static int[] sourceLines(String source) {
        int[] lines = new int[source.length() + 1];
        int row = 1;
        for (int i = 0; i < source.length(); i++) {
            lines[i] = row;
            char c = source.charAt(i);
            if (c == '\r' || c == '\n') {
                if (i + 1 < source.length() && source.charAt(i + 1) == (c == '\r' ? '\n' : '\r'))
                    lines[++i] = row;
                row++;
            }
        }
        lines[source.length()] = row;
        return lines;
    }

    static PhoneClassCompiler.Compiled emit(String name, CompilerInput input) {
        return emit(name, input, Collections.emptyMap());
    }

    static PhoneClassCompiler.Compiled emit(String name, CompilerInput input, Map<String, ModuleLeaf> exports) {
        if (!(input instanceof CompilerInput.Locals chunk))
            throw new Rejected(Status.UNSUPPORTED, "Expected bound application", null);
        if (name.length() > MAX_TEXT)
            throw new Rejected(Status.LIMIT, "Source name too long", null);
        String binary = PhoneClassCompiler.dynamicName(name, chunk.getSource());
        var writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        var functions = new Functions(binary.replace('.', '/'), name, writer, chunk, exports);
        writer.visit(V1_8, ACC_PUBLIC | ACC_FINAL | ACC_SUPER, functions.owner, null, CORE + "LuaFunction", null);
        writer.visitSource(name, null);
        // Standalone callers retain the original zero-argument chunk entry.
        var standalone = writer.visitMethod(ACC_PUBLIC | ACC_STATIC, "run", "(L" + GLOBALS + ";)" + A, null, null);
        standalone.visitCode();
        standalone.visitVarInsn(ALOAD, 0);
        standalone.visitFieldInsn(GETSTATIC, VALUE, "NONE", V);
        standalone.visitMethodInsn(INVOKESTATIC, functions.owner, "run", ENTRY, false);
        standalone.visitInsn(ARETURN);
        standalone.visitMaxs(0, 0);
        standalone.visitEnd();
        var method = writer.visitMethod(ACC_PUBLIC | ACC_STATIC, "run", ENTRY, null, null);
        var code = new DynamicClassEmitter(method, functions, sourceLines(chunk.getSource()));
        try {
            var graph = code.begin(1, chunk.getBody());
            code.block(graph);
            code.finish();
            functions.dispatch(writer);
            functions.stackDispatch();
            functions.writeLiterals();
            writer.visitEnd();
            return new PhoneClassCompiler.Compiled(binary, writer.toByteArray(), functions.lines);
        } catch (UnsupportedOperationException | LuaError problem) {
            throw new Rejected(Status.UNSUPPORTED, problem.getMessage(), code.line);
        } catch (ClassTooLargeException | MethodTooLargeException | StackOverflowError limit) {
            throw new Rejected(Status.LIMIT, "Dynamic Class budget exceeded", code.line);
        }
    }

    static final class Rejected extends RuntimeException {
        final Status status;
        final Integer line;
        Rejected(Status status, String reason, Integer line) {
            super(reason);
            this.status = status;
            this.line = line;
        }
    }

    /** One generated class per module, one instance per function evaluation. Each
     * branch gets its own locals and binds arguments using Lua's nil padding. */
    private static final class Functions {
        final String owner;
        final String source;
        final ClassWriter writer;
        final List<Label> labels = new ArrayList<>();
        final List<Integer> lines = new ArrayList<>();
        final NumericPlans numeric;
        // Includes anonymous leaves exported by FunctionPartition; those have no local symbol.
        final Map<Integer, PrimitiveLeaf> stackLeaves = new TreeMap<>();
        // Only short strings are immutable, globally interned values. Long strings
        // participate in the owning state's collector and must not escape it.
        final Map<String, String> shortStrings = new LinkedHashMap<>();

        void writeLiterals() {
            if (shortStrings.isEmpty()) return;
            var init = writer.visitMethod(ACC_STATIC, "<clinit>", "()V", null, null);
            init.visitCode();
            shortStrings.forEach((literal, field) -> {
                writer.visitField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL, field, V, null, null).visitEnd();
                literalBytes(init, literal);
                init.visitFieldInsn(PUTSTATIC, owner, field, V);
            });
            init.visitInsn(RETURN);
            init.visitMaxs(0, 0);
            init.visitEnd();
        }
        private boolean hasAppend;
        final ProgramMetadata metadata;
        final JavaCallPlan javaCalls;
        Functions(String owner, String source, ClassWriter writer, CompilerInput.Locals input,
                  Map<String, ModuleLeaf> exports) {
            this.source = source;
            this.owner = owner;
            this.writer = writer;
            this.metadata = input.getMetadata();
            this.numeric = new NumericPlans(input, exports);
            this.javaCalls = JavaCallPlan.analyze(input);
        }

        // Emit once per module. Write by position, never by table length:
        // a nil in the middle of the tuple must not shift subsequent fields.
        void appendTail(MethodVisitor out) {
            String descriptor = "(" + V + "I" + A + ")V";
            out.visitMethodInsn(INVOKESTATIC, owner, "appendTail", descriptor, false);
            if (hasAppend) return;
            hasAppend = true;
            var method = writer.visitMethod(ACC_PRIVATE | ACC_STATIC, "appendTail", descriptor, null, null);
            method.visitCode();
            method.visitVarInsn(ALOAD, 2);
            method.visitMethodInsn(INVOKEVIRTUAL, ARGS, "narg", "()I", false);
            method.visitVarInsn(ISTORE, 3);
            method.visitInsn(ICONST_1);
            method.visitVarInsn(ISTORE, 4);
            Label loop = new Label(), done = new Label();
            method.visitLabel(loop);
            method.visitVarInsn(ILOAD, 4);
            method.visitVarInsn(ILOAD, 3);
            method.visitJumpInsn(IF_ICMPGT, done);
            method.visitVarInsn(ALOAD, 0);
            method.visitVarInsn(ILOAD, 1);
            method.visitVarInsn(ILOAD, 4);
            method.visitInsn(IADD);
            method.visitVarInsn(ALOAD, 2);
            method.visitVarInsn(ILOAD, 4);
            method.visitMethodInsn(INVOKEVIRTUAL, ARGS, "arg", "(I)" + V, false);
            method.visitMethodInsn(INVOKEVIRTUAL, VALUE, "rawset", "(I" + V + ")V", false);
            method.visitIincInsn(4, 1);
            method.visitJumpInsn(GOTO, loop);
            method.visitLabel(done);
            method.visitInsn(RETURN);
            method.visitMaxs(0, 0);
            method.visitEnd();
        }

        // LuaCall.precallC already owns stack capacity, hooks, frame restoration
        // and result adjustment. A guard miss must leave the frame untouched.
        void stackDispatch() {
            if (stackLeaves.isEmpty()) return;
            var m = writer.visitMethod(ACC_PUBLIC, "callOnStack", "(L" + THREAD + ";II)I", null, null);
            m.visitCode();
            Label fallback = new Label(), push = new Label();
            m.visitVarInsn(ALOAD, 0);
            m.visitFieldInsn(GETFIELD, owner, "ownerGlobals", "L" + GLOBALS + ";");
            m.visitVarInsn(ALOAD, 1);
            m.visitFieldInsn(GETFIELD, THREAD, "l_G", "L" + GLOBALS + ";");
            m.visitJumpInsn(IF_ACMPNE, fallback);
            Label[] targets = new Label[labels.size()];
            Arrays.fill(targets, fallback);
            for (int id : stackLeaves.keySet()) targets[id] = new Label();
            if (targets.length > 1) {
                m.visitVarInsn(ALOAD, 0);
                m.visitFieldInsn(GETFIELD, owner, "id", "I");
                m.visitTableSwitchInsn(0, targets.length - 1, fallback, targets);
            }
            for (var leaf : stackLeaves.values()) {
                m.visitLabel(targets[leaf.id]);
                int[] args = new int[leaf.parameters.size()];
                m.visitVarInsn(ILOAD, 3);
                m.visitInsn(ICONST_0 + args.length);
                m.visitJumpInsn(IF_ICMPNE, fallback);
                m.visitVarInsn(ALOAD, 1);
                m.visitFieldInsn(GETFIELD, THREAD, "stack", CELLS);
                m.visitVarInsn(ASTORE, 4);
                for (int i = 0; i < args.length; i++) {
                    args[i] = 5 + i;
                    m.visitVarInsn(ALOAD, 4);
                    m.visitVarInsn(ILOAD, 2);
                    m.visitInsn(ICONST_1 + i);
                    m.visitInsn(IADD);
                    m.visitInsn(AALOAD);
                    m.visitVarInsn(ASTORE, args[i]);
                }
                primitiveCalls(m, owner, leaf, args, push);
                m.visitJumpInsn(GOTO, fallback);
            }
            m.visitLabel(push);
            // These leaves cannot re-enter Lua or resize the VM stack.
            m.visitVarInsn(ASTORE, 5);
            m.visitVarInsn(ALOAD, 4);
            m.visitVarInsn(ALOAD, 1);
            m.visitFieldInsn(GETFIELD, THREAD, "top", "I");
            m.visitVarInsn(ALOAD, 5);
            m.visitInsn(AASTORE);
            m.visitVarInsn(ALOAD, 1);
            m.visitInsn(DUP);
            m.visitFieldInsn(GETFIELD, THREAD, "top", "I");
            m.visitInsn(ICONST_1);
            m.visitInsn(IADD);
            m.visitFieldInsn(PUTFIELD, THREAD, "top", "I");
            m.visitInsn(ICONST_1);
            m.visitInsn(IRETURN);
            m.visitLabel(fallback);
            m.visitInsn(ICONST_M1);
            m.visitInsn(IRETURN);
            m.visitMaxs(0, 0);
            m.visitEnd();
        }

        void dispatch(ClassWriter writer) {
            writer.visitField(ACC_PRIVATE | ACC_FINAL, "id", "I", null, null).visitEnd();
            writer.visitField(ACC_PRIVATE | ACC_FINAL, "cells", CELLS, null, null).visitEnd();
            var refs = writer.visitMethod(ACC_PUBLIC, "gcRefs", "()" + CELLS, null, null);
            refs.visitCode();
            refs.visitVarInsn(ALOAD, 0);
            refs.visitFieldInsn(GETFIELD, owner, "cells", CELLS);
            refs.visitInsn(ARETURN);
            refs.visitMaxs(0, 0);
            refs.visitEnd();
            var init = writer.visitMethod(ACC_PRIVATE, "<init>", INIT, null, null);
            init.visitCode();
            init.visitVarInsn(ALOAD, 0);
            init.visitMethodInsn(INVOKESPECIAL, CORE + "LuaFunction", "<init>", "()V", false);
            init.visitVarInsn(ALOAD, 0);
            init.visitVarInsn(ILOAD, 2);
            init.visitFieldInsn(PUTFIELD, owner, "id", "I");
            init.visitVarInsn(ALOAD, 0);
            init.visitVarInsn(ALOAD, 3);
            init.visitFieldInsn(PUTFIELD, owner, "cells", CELLS);
            init.visitVarInsn(ALOAD, 0);
            init.visitVarInsn(ALOAD, 1);
            init.visitMethodInsn(INVOKEVIRTUAL, owner, "bindGlobals", "(L" + GLOBALS + ";)V", false);
            init.visitInsn(RETURN);
            init.visitMaxs(0, 0);
            init.visitEnd();
            var call = writer.visitMethod(ACC_PUBLIC, "call", "(" + A + ")" + A, null, null);
            call.visitCode();
            if (!labels.isEmpty()) {
                var invalid = new Label();
                call.visitVarInsn(ALOAD, 0);
                call.visitFieldInsn(GETFIELD, owner, "id", "I");
                call.visitTableSwitchInsn(0, labels.size() - 1, invalid, labels.toArray(new Label[0]));
                for (int i = 0; i < labels.size(); i++) {
                    call.visitLabel(labels.get(i));
                    call.visitVarInsn(ALOAD, 0);
                    call.visitFieldInsn(GETFIELD, owner, "ownerGlobals", "L" + GLOBALS + ";");
                    call.visitVarInsn(ALOAD, 1);
                    call.visitVarInsn(ALOAD, 0);
                    call.visitFieldInsn(GETFIELD, owner, "cells", CELLS);
                    call.visitMethodInsn(INVOKESTATIC, owner, "fn" + i, BODY, false);
                    call.visitInsn(ARETURN);
                }
                call.visitLabel(invalid);
            }
            call.visitTypeInsn(NEW, "java/lang/IllegalStateException");
            call.visitInsn(DUP);
            call.visitMethodInsn(INVOKESPECIAL, "java/lang/IllegalStateException", "<init>", "()V", false);
            call.visitInsn(ATHROW);
            call.visitMaxs(0, 0);
            call.visitEnd();
        }
    }

    private PrimitiveLeaf function(List<Integer> parameters, List<Integer> captures, List<Statement> body,
                          boolean async, Integer variadic) {
        if (async) throw new UnsupportedOperationException("Async functions require the VM");
        int id = functions.labels.size();
        if (id >= MAX_FUNCTIONS) throw new UnsupportedOperationException("Too many dynamic functions");
        functions.labels.add(new Label());
        functions.lines.add(line);
        var method = functions.writer.visitMethod(ACC_PRIVATE | ACC_STATIC, "fn" + id, BODY, null, null);
        var child = new DynamicClassEmitter(method, functions, lines);
        child.nextSlot = 3;
        child.firstExtra = parameters.size() + 1;
        child.variadic = variadic;
        var graph = child.begin(line, body);
        for (int i = 0; i < captures.size(); i++) {
            method.visitVarInsn(ALOAD, 2);
            method.visitLdcInsn(i);
            method.visitInsn(AALOAD);
            child.slots.capture(captures.get(i), child.nextSlot);
            method.visitVarInsn(ASTORE, child.nextSlot++);
        }
        method.visitVarInsn(ALOAD, 1);
        int position = 1;
        for (int param : parameters) {
            child.declare(param);
            child.store(param, position++);
        }
        method.visitInsn(POP);
        var leaf = functions.numeric.leaf(id, parameters, captures, body, variadic);
        if (leaf != null) {
            leaf.emit(functions.writer, lines);
            // Keep the shared switch well below the JVM per-method bytecode limit.
            if (functions.stackLeaves.size() < 128) functions.stackLeaves.put(id, leaf);
            int[] args = new int[parameters.size()];
            for (int i = 0; i < args.length; i++) args[i] = child.slots.index(parameters.get(i));
            primitiveCalls(method, functions.owner, leaf, args, null);
        }
        try {
            child.block(graph);
        } catch (UnsupportedOperationException | LuaError e) {
            line = child.line;
            throw e;
        }
        child.finish();
        out.visitTypeInsn(NEW, functions.owner);
        out.visitInsn(DUP);
        out.visitVarInsn(ALOAD, 0);
        out.visitLdcInsn(id);
        if (captures.isEmpty()) out.visitFieldInsn(GETSTATIC, VALUE, "NOVALS", CELLS);
        else {
            out.visitLdcInsn(captures.size());
            out.visitTypeInsn(ANEWARRAY, VALUE);
            for (int i = 0; i < captures.size(); i++) {
                int symbol = captures.get(i);
                if (!functions.metadata.isCaptured(symbol)) throw new UnsupportedOperationException("Unboxed capture");
                out.visitInsn(DUP);
                out.visitLdcInsn(i);
                out.visitVarInsn(ALOAD, slots.index(symbol));
                out.visitInsn(AASTORE);
            }
        }
        out.visitMethodInsn(INVOKESPECIAL, functions.owner, "<init>", INIT, false);
        out.visitTypeInsn(CHECKCAST, VALUE);
        return leaf;
    }

    // LuaError intentionally skips JVM stack capture. Keep a per-invocation
    // breadcrumb even when DEX strips the debug table or a closure escapes.
    private FlowGraph begin(int entryLine, List<Statement> body) {
        location = nextSlot++;
        line = entryLine;
        out.visitCode();
        var graph = protectedFlow.lower(body, out);
        cleanupFlow = CleanupFlow.analyze(graph);
        if (cleanupFlow.needsGuards()) {
            guards = nextSlot++;
            out.visitInsn(ACONST_NULL);
            out.visitVarInsn(ASTORE, guards);
        }
        var start = new Label();
        out.visitTryCatchBlock(start, handler, handler, guards < 0 ? ERROR : "java/lang/Throwable");
        out.visitLdcInsn(line);
        out.visitVarInsn(ISTORE, location);
        out.visitLabel(start);
        return graph;
    }

    private void finish() {
        none();
        if (cleanupFlow.hasDefers()) closeAll();
        out.visitInsn(ARETURN);
        out.visitLabel(handler);
        if (guards >= 0) {
            out.visitVarInsn(ALOAD, guards);
            out.visitInsn(SWAP);
            out.visitMethodInsn(INVOKESTATIC, GENERIC, "unwind", "(" + ITER + "Ljava/lang/Throwable;)Ljava/lang/Throwable;", false);
            var lua = new Label();
            out.visitInsn(DUP);
            out.visitTypeInsn(INSTANCEOF, ERROR);
            out.visitJumpInsn(IFNE, lua);
            out.visitInsn(ATHROW);
            out.visitLabel(lua);
            out.visitTypeInsn(CHECKCAST, ERROR);
        }
        out.visitLdcInsn(functions.source);
        out.visitVarInsn(ILOAD, location);
        virtual(ERROR, "withSourceIfMissing", "(" + STRING + "I)L" + ERROR + ";");
        out.visitInsn(ATHROW);
        out.visitMaxs(0, 0);
        out.visitEnd();
    }

    @Override public void mark(Span span) {
        line = lines[span.getStart()];
        if (line > MAX_LINE) throw new UnsupportedOperationException("JVM line number overflow");
        var here = new Label();
        out.visitLabel(here);
        out.visitLineNumber(line, here);
        out.visitLdcInsn(line);
        out.visitVarInsn(ISTORE, location);
    }

    private void virtual(String owner, String name, String descriptor) {
        out.visitMethodInsn(INVOKEVIRTUAL, owner, name, descriptor, false);
    }

    private void none() { out.visitFieldInsn(GETSTATIC, VALUE, "NONE", V); }

    // A private one-slot Lua table gives escaped cells the VM's GC traversal
    // and write barrier. Allocate at declaration, once per dynamic iteration.
    private void declare(int symbol) {
        int index = nextSlot++;
        slots.declare(symbol, index);
        if (!functions.metadata.isCaptured(symbol)) return;
        String table = CORE + "LuaTable";
        out.visitTypeInsn(NEW, table);
        out.visitInsn(DUP);
        out.visitVarInsn(ALOAD, 0);
        out.visitInsn(ICONST_1);
        out.visitInsn(ICONST_0);
        out.visitMethodInsn(INVOKESPECIAL, table, "<init>", "(L" + GLOBALS + ";II)V", false);
        out.visitVarInsn(ASTORE, index);
    }

    private void assign(int symbol) {
        int index = slots.index(symbol);
        if (!functions.metadata.isCaptured(symbol)) {
            out.visitVarInsn(ASTORE, index);
            return;
        }
        out.visitVarInsn(ALOAD, index);
        out.visitInsn(SWAP);
        out.visitInsn(ICONST_1);
        out.visitInsn(SWAP);
        virtual(VALUE, "rawset", "(I" + V + ")V");
    }

    private void leave(int pc, int target) {
        int count = cleanupFlow.leaveCount(pc, target);
        if (count == 0) return;
        out.visitVarInsn(ALOAD, guards);
        out.visitLdcInsn(count);
        virtual(GENERIC, "leave", "(I)" + ITER);
        out.visitVarInsn(ASTORE, guards);
    }

    private void closeAll() {
        out.visitVarInsn(ALOAD, guards);
        out.visitMethodInsn(INVOKESTATIC, GENERIC, "closeAll", "(" + ITER + ")V", false);
    }

    private void leaveProtected(ProtectedFlow.Region region) {
        out.visitVarInsn(ALOAD, region.slot);
        out.visitVarInsn(ALOAD, guards);
        virtual(PROTECTED, "leave", "(" + ITER + ")" + ITER);
        out.visitVarInsn(ASTORE, guards);
    }

    // A return keeps its completed Varargs on the operand stack. Resume each
    // escaping edge outside this handler so a failing finally cannot re-enter it.
    private void transfer(int pc, int target, Label[] labels) {
        var region = protectedFlow.active.peek();
        if (target == ProtectedFlow.RETURN && guards >= 0) {
            out.visitVarInsn(ALOAD, guards);
            if (region == null) out.visitInsn(ACONST_NULL);
            else out.visitVarInsn(ALOAD, region.slot);
            out.visitMethodInsn(INVOKESTATIC, GENERIC, "returning", "(" + A + ITER + "L" + PROTECTED + ";)" + A, false);
            if (region != null) {
                out.visitVarInsn(ALOAD, region.slot);
                out.visitFieldInsn(GETFIELD, PROTECTED, "outer", ITER);
                out.visitVarInsn(ASTORE, guards);
            }
        }
        if (region != null && (target <= region.first || target > region.last)) {
            if (target != ProtectedFlow.RETURN) leaveProtected(region);
            out.visitJumpInsn(GOTO, region.exits.computeIfAbsent(target, ignored -> new Label()));
        } else if (target == ProtectedFlow.RETURN) {
            out.visitInsn(ARETURN);
        } else {
            leave(pc, target);
            out.visitJumpInsn(GOTO, labels[target]);
        }
    }

    private void protectedMarker(ProtectedFlow.Region region, Statement marker, Label[] labels) {
        if (marker == region.statement) {
            region.slot = nextSlot++;
            out.visitTypeInsn(NEW, PROTECTED);
            out.visitInsn(DUP);
            out.visitVarInsn(ALOAD, 0);
            out.visitVarInsn(ALOAD, guards);
            out.visitMethodInsn(INVOKESPECIAL, PROTECTED, "<init>", "(L" + GLOBALS + ";" + ITER + ")V", false);
            out.visitVarInsn(ASTORE, region.slot);
            protectedFlow.active.push(region);
            out.visitLabel(region.start);
        } else if (marker == region.finish) {
            out.visitLabel(region.done);
        } else {
            protectedFlow.active.pop();
            leaveProtected(region);
            out.visitJumpInsn(GOTO, region.done);
            out.visitLabel(region.end);
            // Detach the body's guards before recovery. A replacement error
            // must only unwind the remaining enclosing scopes.
            out.visitVarInsn(ASTORE, nextSlot);
            out.visitVarInsn(ALOAD, region.slot);
            out.visitVarInsn(ALOAD, guards);
            out.visitVarInsn(ALOAD, region.slot);
            out.visitFieldInsn(GETFIELD, PROTECTED, "outer", ITER);
            out.visitVarInsn(ASTORE, guards);
            out.visitVarInsn(ALOAD, nextSlot);
            boolean catches = region.statement.getHandler() != null;
            out.visitInsn(catches ? ICONST_1 : ICONST_0);
            virtual(PROTECTED, "recover", "(" + ITER + "Ljava/lang/Throwable;Z)" + V);
            nextSlot--;
            var caught = new Label();
            out.visitJumpInsn(GOTO, caught);
            region.exits.forEach((target, resume) -> {
                out.visitLabel(resume);
                transfer(region.first, target, labels);
            });
            out.visitLabel(caught);
            Integer error = region.statement.getError();
            if (error == null) out.visitInsn(POP);
            else {
                declare(error);
                assign(error);
            }
        }
    }

    private void block(FlowGraph graph) {
        var ops = graph.getOps();
        var labels = new Label[ops.size() + 1];
        for (int pc : graph.getTargets()) labels[pc] = new Label();
        for (int pc = 0; pc < ops.size(); pc++) {
            if (labels[pc] != null) out.visitLabel(labels[pc]);
            var op = ops.get(pc);
            if (op instanceof FlowOp.Enter enter) {
                slots.enter();
                // Both the first iteration and the back edge enter here. A
                // captured index gets its own cell each time through the body.
                if (enter.getIteration() != null) {
                    var loop = enter.getIteration();
                    int state = loop.getNumeric() ? nextSlot - 1 : guards;
                    int position = 1;
                    for (int id : loop.getSymbols()) {
                        declare(id);
                        out.visitVarInsn(ALOAD, state);
                        if (loop.getNumeric()) virtual(NUMERIC, "value", "()" + V);
                        else {
                            out.visitLdcInsn(position++);
                            virtual(GENERIC, "value", "(I)" + V);
                        }
                        assign(id);
                    }
                }
            } else if (op instanceof FlowOp.Leave) {
                leave(pc, pc + 1);
                nextSlot -= slots.leave();
            } else if (op instanceof FlowOp.ForEnd end) {
                if (end.getLoop().getNumeric()) {
                    out.visitInsn(ACONST_NULL);
                    out.visitVarInsn(ASTORE, --nextSlot);
                } else {
                    mark(end.getSpan());
                    out.visitVarInsn(ALOAD, guards);
                    virtual(GENERIC, "close", "()" + ITER);
                    out.visitVarInsn(ASTORE, guards);
                }
            } else {
                if (op instanceof FlowOp.Exec exec && protectedFlow.markers.get(exec.getStatement()) != null) {
                    var region = protectedFlow.markers.get(exec.getStatement());
                    if (region.statement == exec.getStatement()) mark(op.getSpan());
                    protectedMarker(region, exec.getStatement(), labels);
                    continue;
                }
                mark(op.getSpan());
                if (!protectedFlow.markers.isEmpty() && (op instanceof FlowOp.Go go && go.getTarget() <= pc
                        || op instanceof FlowOp.TestFalse test && test.getTarget() <= pc
                        || op instanceof FlowOp.ForNext next && next.getLoop().getNumeric())) {
                    out.visitVarInsn(ALOAD, 0);
                    out.visitFieldInsn(GETFIELD, GLOBALS, "running", "L" + THREAD + ";");
                    virtual(THREAD, "pollCancellation", "()V");
                }
                if (op instanceof FlowOp.Exec exec && exec.getStatement() instanceof Statement.Exit exit) {
                    tuple(exit.getValues());
                    transfer(pc, ProtectedFlow.RETURN, labels);
                } else if (op instanceof FlowOp.Exec exec) statement(exec.getStatement());
                else if (op instanceof FlowOp.Go jump) {
                    transfer(pc, jump.getTarget(), labels);
                } else if (op instanceof FlowOp.TestFalse branch) {
                    int target = branch.getTarget();
                    if (cleanupFlow.sameDepth(pc, target)) branchFalse(branch.getTest(), labels[target]);
                    else {
                        // repeat's continue reaches until with body locals live.
                        // On success the following Leave handles cleanup instead.
                        var done = new Label();
                        value(branch.getTest());
                        virtual(VALUE, "toboolean", "()Z");
                        out.visitJumpInsn(IFNE, done);
                        leave(pc, target);
                        out.visitJumpInsn(GOTO, labels[target]);
                        out.visitLabel(done);
                    }
                } else if (op instanceof FlowOp.ForStart start) {
                    if (start.getLoop().getNumeric()) numericStart(start.getLoop(), labels[start.getTarget()]);
                    else {
                        out.visitVarInsn(ALOAD, 0);
                        tuple(start.getLoop().getInputs());
                        mark(start.getSpan());
                        out.visitVarInsn(ALOAD, guards);
                        out.visitMethodInsn(INVOKESTATIC, GENERIC, "start", "(L" + GLOBALS + ";" + A + ITER + ")" + ITER, false);
                        out.visitInsn(DUP);
                        out.visitVarInsn(ASTORE, guards);
                        virtual(GENERIC, "advance", "()Z");
                        out.visitJumpInsn(IFEQ, labels[start.getTarget()]);
                    }
                } else if (op instanceof FlowOp.ForNext next) {
                    boolean numeric = next.getLoop().getNumeric();
                    out.visitVarInsn(ALOAD, numeric ? nextSlot - 1 : guards);
                    virtual(numeric ? NUMERIC : GENERIC, "advance", "()Z");
                    out.visitJumpInsn(IFNE, labels[next.getTarget()]);
                } else throw new UnsupportedOperationException("Unsupported control flow");
            }
        }
        if (labels[ops.size()] != null) out.visitLabel(labels[ops.size()]);
    }

    private static final String NUMERIC = VM + "NumericFor";

    private void numericStart(Statement.For loop, Label end) {
        for (var input : loop.getInputs()) value(input);
        if (loop.getInputs().size() == 2) {
            out.visitInsn(LCONST_1);
            box("J", "LuaInteger");
        }
        mark(loop.getSpan());
        out.visitMethodInsn(INVOKESTATIC, NUMERIC, "start", "(" + V + V + V + ")L" + NUMERIC + ";", false);
        out.visitInsn(DUP);
        out.visitVarInsn(ASTORE, nextSlot++);
        out.visitJumpInsn(IFNULL, end);
        var plan = functions.numeric.loop(loop);
        if (plan instanceof NumericReduction reduction) numericReduction(reduction, end);
        else if (plan instanceof TableDotPlan.Vector vector) vectorReduction(vector, end);
        else if (plan instanceof TableDotPlan dot) dotReduction(dot, end);
    }

    private void dotReduction(TableDotPlan dot, Label end) {
        out.visitVarInsn(ALOAD, 0);
        out.visitVarInsn(ALOAD, nextSlot - 1);
        value(dot.output());
        value(dot.row());
        value(dot.column());
        value(dot.left());
        value(dot.right());
        out.visitMethodInsn(INVOKESTATIC, VM + "TableDot", "accumulate",
                "(L" + GLOBALS + ";L" + NUMERIC + ";" + V + V + V + V + V + ")Z", false);
        out.visitJumpInsn(IFNE, end);
    }

    private void vectorReduction(TableDotPlan.Vector plan, Label end) {
        out.visitVarInsn(ALOAD, 0);
        out.visitVarInsn(ALOAD, nextSlot - 1);
        out.visitVarInsn(ALOAD, slots.index(plan.target()));
        value(plan.left());
        if (plan.right() == null) out.visitInsn(ACONST_NULL);
        else value(plan.right());
        out.visitMethodInsn(INVOKESTATIC, VM + "TableDot", "reduce",
                "(L" + GLOBALS + ";L" + NUMERIC + ";" + V + V + V + ")" + V, false);
        var miss = new Label();
        out.visitInsn(DUP);
        out.visitJumpInsn(IFNULL, miss);
        assign(plan.target());
        out.visitJumpInsn(GOTO, end);
        out.visitLabel(miss);
        out.visitInsn(POP);
    }

    // NumericFor has already applied Lua's coercion and unsigned range rules.
    // Its index representation is invariant through advance(). The state stays
    // in the ordinary for slot on both edges and is cleared by FlowOp.ForEnd.
    private void numericReduction(NumericReduction plan, Label end) {
        int state = nextSlot - 1;
        int sum = nextSlot, index = sum + 2;
        var fallback = new Label();
        var head = new Label();
        out.visitVarInsn(ALOAD, state);
        out.visitVarInsn(ALOAD, 0);
        virtual(NUMERIC, "canReduce", "(L" + GLOBALS + ";)Z");
        out.visitJumpInsn(IFEQ, fallback);
        checkPrimitive(out, slots.index(plan.accumulator), plan.kind, fallback);
        for (var binding : plan.guards.entrySet()) {
            value(binding.getKey());
            out.visitVarInsn(ASTORE, sum);
            guardTarget(sum, binding.getValue(), fallback);
        }
        // Read each external binding once, after the header but before advancing
        // the loop. A miss leaves the original locals and NumericFor untouched.
        for (var binding : plan.bindings.values()) {
            if (!binding.invariant()) continue;
            value(binding.value());
            out.visitVarInsn(ASTORE, sum);
            checkPrimitive(out, sum, binding.kind(), fallback);
            loadPrimitive(out, sum, binding.kind());
            out.visitVarInsn(binding.kind().store, binding.slot(index));
        }
        loadPrimitive(out, slots.index(plan.accumulator), plan.kind);
        out.visitVarInsn(plan.kind.store, sum);
        out.visitLabel(head);
        out.visitVarInsn(ALOAD, state);
        virtual(NUMERIC, "integerValue", "()J");
        out.visitVarInsn(LSTORE, index);
        for (var binding : plan.bindings.values()) {
            if (binding.invariant()) continue;
            reducedValue(binding.value(), plan, sum, index);
            out.visitVarInsn(binding.kind().store, binding.slot(index));
        }
        reducedValue(plan.expression, plan, sum, index);
        out.visitVarInsn(plan.kind.store, sum);
        out.visitVarInsn(ALOAD, state);
        virtual(NUMERIC, "advance", "()Z");
        out.visitJumpInsn(IFNE, head);
        out.visitVarInsn(plan.kind.load, sum);
        boxPrimitive(out, plan.kind);
        assign(plan.accumulator);
        out.visitJumpInsn(GOTO, end);
        out.visitLabel(fallback);
    }

    private void reducedOperand(Value expr, NumericReduction plan, int sum, int index, PrimitiveLeaf.Kind operation) {
        reducedValue(expr, plan, sum, index);
        if (operation == PrimitiveLeaf.Kind.FLOAT && plan.types.get(expr) == PrimitiveLeaf.Kind.INTEGER)
            out.visitInsn(L2D);
    }

    private void reducedValue(Value expr, NumericReduction plan, int sum, int index) {
        var kind = plan.types.get(expr);
        if (expr instanceof Value.Read read) {
            int symbol = read.getSymbol();
            int source = symbol == plan.index ? index : symbol == plan.accumulator ? sum :
                    plan.bindings.get(symbol).slot(index);
            out.visitVarInsn(kind.load, source);
        } else if (expr instanceof Value.Constant constant) {
            PrimitiveLeaf.emitNumber(out, constant);
        } else if (expr instanceof Value.Negate negate) {
            reducedValue(negate.getOperand(), plan, sum, index);
            out.visitInsn(kind == PrimitiveLeaf.Kind.INTEGER ? LNEG : DNEG);
        } else if (expr instanceof Value.Binary binary) {
            reducedOperand(binary.getLeft(), plan, sum, index, kind);
            reducedOperand(binary.getRight(), plan, sum, index, kind);
            out.visitInsn(PrimitiveLeaf.arithmetic(binary.getOperation(), kind == PrimitiveLeaf.Kind.INTEGER));
        } else if (expr instanceof Value.Apply call) {
            for (Value arg : call.getArguments()) reducedValue(arg, plan, sum, index);
            invokePrimitive(out, functions.owner, plan.calls.get(call));
        } else throw new AssertionError(expr);
    }

    private void statement(Statement stmt) {
        if (stmt instanceof Statement.LocalFunction fn) {
            declare(fn.getSymbol()); // A recursive function captures its own cell.
            var leaf = function(fn.getParameters(), fn.getCaptures(), fn.getBody(), fn.getAsync(), fn.getVariadic());
            functions.numeric.bind(fn.getSymbol(), leaf);
            assign(fn.getSymbol());
        } else if (stmt instanceof Statement.Declare declaration) {
            if (declaration.getSymbols().size() == 1 && declaration.getInitializers().size() == 1
                    && declaration.getInitializers().get(0) instanceof Value.Lambda fn) {
                mark(fn.getSpan());
                var leaf = function(fn.getParameters(), fn.getCaptures(), fn.getBody(), fn.getAsync(), fn.getVariadic());
                functions.numeric.bind(declaration.getSymbols().get(0), leaf);
            } else {
                tuple(declaration.getInitializers());
            }
            functions.numeric.observe(declaration);
            int i = 1;
            for (int id : declaration.getSymbols()) {
                declare(id);
                store(id, i++);
            }
            out.visitInsn(POP);
        } else if (stmt instanceof Statement.Destructure pattern) {
            destructure(pattern);
        } else if (stmt instanceof Statement.Store update) {
            value(update.getValue());
            assign(update.getSymbol());
        } else if (stmt instanceof Statement.AssignList update) {
            // Keep receiver/key pairs on the operand stack through all RHS
            // evaluations. Lua commits right-to-left, including aliased targets.
            var targets = update.getTargets();
            if (targets.size() > 128) throw new UnsupportedOperationException("Too many targets");
            for (var target : targets)
                if (!(target instanceof Destination.Slot)) address(target);
            tuple(update.getValues());
            out.visitVarInsn(ASTORE, nextSlot); // Scratch until this statement ends.
            for (int i = targets.size() - 1; i >= 0; i--) {
                out.visitVarInsn(ALOAD, nextSlot);
                out.visitLdcInsn(i + 1);
                virtual(ARGS, "arg", "(I)" + V);
                if (targets.get(i) instanceof Destination.Slot local)
                    assign(local.getSymbol());
                else write(targets.get(i));
            }
            out.visitInsn(ACONST_NULL);
            out.visitVarInsn(ASTORE, nextSlot);
        } else if (stmt instanceof Statement.Compound update) {
            address(update.getTarget());
            out.visitInsn(DUP2);
            if (update.getTarget() instanceof Destination.IndexSlot) bracket();
            else index();
            operation(update.getOperation());
            out.visitInsn(SWAP);
            value(update.getRhs());
            arithmetic();
            write(update.getTarget());
        } else if (stmt instanceof Statement.Deferred cleanup) {
            out.visitVarInsn(ALOAD, 0);
            value(cleanup.getCleanup());
            out.visitVarInsn(ALOAD, guards);
            out.visitMethodInsn(INVOKESTATIC, GENERIC, "defer", "(L" + GLOBALS + ";" + V + ITER + ")" + ITER, false);
            out.visitVarInsn(ASTORE, guards);
        } else if (stmt instanceof Statement.Effect effect) {
            value(effect.getCall());
            out.visitInsn(POP);
        } else throw new UnsupportedOperationException("Unsupported dynamic statement: " + stmt.getClass().getSimpleName());
    }

    private void destructure(Statement.Destructure pattern) {
        // Reserve space below the scratch area for the final bindings. A parent
        // read may have several children and must invoke __index exactly once.
        int root = nextSlot + pattern.getSymbols().size();
        value(pattern.getSource());
        out.visitVarInsn(ASTORE, root);
        int scratch = root + 1;
        for (var read : pattern.getReads()) {
            mark(read.getSpan());
            out.visitVarInsn(ALOAD, read.getParent() == null ? root : root + 1 + read.getParent());
            String key = read.getKey();
            if (Character.isDigit(key.charAt(0))) {
                out.visitLdcInsn(Long.parseLong(key));
                box("J", "LuaInteger");
                index();
            } else member(key);
            out.visitVarInsn(ASTORE, scratch++);
        }
        for (int symbol : pattern.getSymbols()) declare(symbol);
        int position = root;
        for (var read : pattern.getReads()) {
            position++;
            if (read.getBinding() == null) continue;
            out.visitVarInsn(ALOAD, position);
            assign(pattern.getSymbols().get(read.getBinding()));
        }
        for (int i = root; i < scratch; i++) {
            out.visitInsn(ACONST_NULL);
            out.visitVarInsn(ASTORE, i);
        }
    }

    private void store(int symbol, int position) {
        out.visitInsn(DUP);
        out.visitLdcInsn(position);
        virtual(ARGS, "arg", "(I)" + V);
        assign(symbol);
    }

    private void branchFalse(Value test, Label label) {
        value(test);
        virtual(VALUE, "toboolean", "()Z");
        out.visitJumpInsn(IFEQ, label);
    }

    // Only a bare call or ... at the end may contribute multiple results.
    @Override public void tuple(List<Value> items) {
        if (items.size() > MAX_TUPLE) throw new UnsupportedOperationException("Too many values");
        if (items.isEmpty()) { none(); return; }
        for (var item : items) value(item);
        for (int i = 1; i < items.size(); i++) prepend();
    }

    @Override public void prepend() {
        out.visitMethodInsn(INVOKESTATIC, VALUE, "varargsOf", "(" + V + A + ")" + A, false);
    }

    // Each guard checks the exact final runtime representation, not a coercible
    // value. A miss falls through to normal Lua arithmetic and metamethods.
    private static void primitiveCalls(MethodVisitor out, String owner, PrimitiveLeaf leaf, int[] args, Label done) {
        primitiveCalls(out, owner, leaf, args, done, -1);
    }

    private static void primitiveCalls(MethodVisitor out, String owner, PrimitiveLeaf leaf, int[] args, Label done,
                                       int importedScratch) {
        for (var variant : leaf.variants) {
            Label miss = new Label();
            for (int i = 0; i < args.length; i++) checkPrimitive(out, args[i], variant.argument(i), miss);
            for (int i = 0; i < args.length; i++) loadPrimitive(out, args[i], variant.argument(i));
            if (importedScratch < 0) invokePrimitive(out, owner, variant);
            else if (!leaf.inlineUnary(out, variant, importedScratch)) throw new AssertionError("Invalid module leaf");
            boxPrimitive(out, variant.output);
            if (done == null) out.visitInsn(ARETURN);
            else out.visitJumpInsn(GOTO, done);
            out.visitLabel(miss);
        }
    }

    private static void boxPrimitive(MethodVisitor out, PrimitiveLeaf.Kind kind) {
        switch (kind) {
            case INTEGER -> box(out, "J", "LuaInteger");
            case FLOAT -> box(out, "D", "LuaNumber");
            case BOOLEAN -> box(out, "Z", "LuaBoolean");
        }
    }

    private static void invokePrimitive(MethodVisitor out, String owner, PrimitiveLeaf.Variant variant) {
        out.visitMethodInsn(INVOKESTATIC, owner, variant.name, variant.descriptor, false);
    }

    private boolean direct(Value.Apply call) {
        var plan = functions.numeric.direct(call, nextSlot);
        if (plan == null) return false;
        if (plan instanceof DirectCallPlan.Chain chain) return directChain(chain);
        var single = (DirectCallPlan.Single) plan;
        var imported = single.imported();
        var leaf = single.leaf();
        var values = call.getArguments();
        int last = values.size() - 1;
        boolean open = single.open();
        int fixed = single.fixed();
        // Freeze callee before argument effects. A reassigned binding (including
        // a captured cell) must dispatch its actual function, never a stale plan.
        int target = nextSlot++;
        value(call.getCallee());
        out.visitVarInsn(ASTORE, target);
        int[] args = new int[leaf.parameters.size()];
        for (int i = 0; i < fixed; i++) {
            args[i] = nextSlot++;
            value(values.get(i));
            out.visitVarInsn(ASTORE, args[i]);
        }
        // The last expression can supply zero or many values. Preserve its entire
        // result for dynamic dispatch; only the fixed-arity fast path trims/pads it.
        // For bare ... the caller's tuple is already stable, so defer subargs().
        boolean forwarded = single.forwarded();
        int tailSlot = 1;
        if (open && !forwarded) {
            value(values.get(last));
            tailSlot = nextSlot++;
            out.visitVarInsn(ASTORE, tailSlot);
        }
        mark(call.getSpan());
        Label dynamic = new Label(), done = new Label();
        if (imported == null) guardTarget(target, leaf, dynamic);
        else guardImport(target, imported.owner(), dynamic);
        for (int i = fixed; i < args.length; i++) {
            args[i] = nextSlot++;
            out.visitVarInsn(ALOAD, tailSlot);
            out.visitLdcInsn((forwarded ? firstExtra : 1) + i - fixed);
            virtual(ARGS, "arg", "(I)" + V);
            out.visitVarInsn(ASTORE, args[i]);
        }
        primitiveCalls(out, functions.owner, leaf, args, done, imported == null ? -1 : nextSlot);
        out.visitLabel(dynamic);
        out.visitVarInsn(ALOAD, 0);
        out.visitVarInsn(ALOAD, target);
        for (int i = 0; i < fixed; i++) out.visitVarInsn(ALOAD, args[i]);
        if (forwarded) value(values.get(last));
        else if (open) out.visitVarInsn(ALOAD, tailSlot);
        for (int i = 1; i < values.size(); i++) prepend();
        calls.invoke(call.getResults(), JavaCallPlan.Dispatch.LUA);
        out.visitLabel(done);
        releaseCall(target);
        return true;
    }

    private void releaseCall(int target) {
        // A long-running caller must not retain a previous iteration's arguments.
        while (nextSlot > target) {
            out.visitInsn(ACONST_NULL);
            out.visitVarInsn(ASTORE, --nextSlot);
        }
    }

    private static void checkPrimitive(MethodVisitor out, int slot, PrimitiveLeaf.Kind kind, Label miss) {
        out.visitVarInsn(ALOAD, slot);
        out.visitTypeInsn(INSTANCEOF, kind.wrapper);
        out.visitJumpInsn(IFEQ, miss);
    }

    private static void loadPrimitive(MethodVisitor out, int slot, PrimitiveLeaf.Kind kind) {
        out.visitVarInsn(ALOAD, slot);
        out.visitTypeInsn(CHECKCAST, kind.wrapper);
        out.visitFieldInsn(GETFIELD, kind.wrapper, "v", kind.descriptor);
    }

    /** Fuse up to four single-result leaves. Snapshot callees and argument prefixes
     * in source order, then evaluate the last input exactly once. All identities and
     * primitive types must match before any leaf executes, so a miss needs no replay. */
    private boolean directChain(DirectCallPlan.Chain plan) {
        var chain = plan.links();
        var input = plan.input();
        int base = nextSlot;
        nextSlot = plan.end();
        for (var link : chain) {
            value(link.call().getCallee());
            out.visitVarInsn(ASTORE, link.target());
            for (int j = link.target() + 1; j < link.end(); j++) {
                value(link.call().getArguments().get(j - link.target() - 1));
                out.visitVarInsn(ASTORE, j);
            }
        }
        value(input);
        int argument = nextSlot++;
        out.visitVarInsn(ASTORE, argument);
        Label dynamic = new Label(), done = new Label();
        for (var link : chain) guardTarget(link.target(), link.leaf(), dynamic);
        int scalar = argument;
        if (plan.open()) {
            // Only the fast path may drop surplus arguments. A rebound inner callee
            // may accept the complete open tuple, including trailing nils.
            out.visitVarInsn(ALOAD, argument);
            virtual(ARGS, "arg1", "()" + V);
            scalar = nextSlot++;
            out.visitVarInsn(ASTORE, scalar);
        }
        for (var inputs : plan.variants()) {
            var miss = new Label();
            var inner = chain.get(chain.size() - 1);
            var kind = inputs[inputs.length - 1].argument(inner.leaf().parameters.size() - 1);
            checkPrimitive(out, scalar, kind, miss);
            for (int i = chain.size() - 1; i >= 0; i--) {
                var link = chain.get(i);
                for (int j = link.target() + 1; j < link.end(); j++)
                    checkPrimitive(out, j, inputs[i].argument(j - link.target() - 1), miss);
            }
            // Place prefixes below the nested result in JVM invocation order.
            for (int i = 0; i < chain.size(); i++) {
                var link = chain.get(i);
                for (int j = link.target() + 1; j < link.end(); j++)
                    loadPrimitive(out, j, inputs[i].argument(j - link.target() - 1));
            }
            loadPrimitive(out, scalar, kind);
            for (int i = chain.size() - 1; i >= 0; i--) {
                var leaf = chain.get(i).leaf();
                if (!leaf.inlineUnary(out, inputs[i], nextSlot)) invokePrimitive(out, functions.owner, inputs[i]);
            }
            boxPrimitive(out, inputs[0].output);
            out.visitJumpInsn(GOTO, done);
            out.visitLabel(miss);
        }
        out.visitLabel(dynamic);
        for (var link : chain) {
            out.visitVarInsn(ALOAD, 0);
            for (int j = link.target(); j < link.end(); j++) out.visitVarInsn(ALOAD, j);
        }
        out.visitVarInsn(ALOAD, argument);
        for (int i = chain.size() - 1; i >= 0; i--) {
            var call = chain.get(i).call();
            for (int j = 1; j < call.getArguments().size(); j++) prepend();
            mark(call.getSpan());
            calls.invoke(call.getResults(), JavaCallPlan.Dispatch.LUA);
        }
        out.visitLabel(done);
        releaseCall(base);
        return true;
    }

    // The source-versioned provider is final and has exactly one closure shape.
    // Never read a private field or trust the original require value by itself.
    private void guardImport(int target, String owner, Label dynamic) {
        out.visitVarInsn(ALOAD, target);
        out.visitTypeInsn(INSTANCEOF, owner);
        out.visitJumpInsn(IFEQ, dynamic);
        out.visitVarInsn(ALOAD, target);
        out.visitTypeInsn(CHECKCAST, CORE + "LuaFunction");
        out.visitFieldInsn(GETFIELD, CORE + "LuaFunction", "ownerGlobals", "L" + GLOBALS + ";");
        out.visitVarInsn(ALOAD, 0);
        out.visitJumpInsn(IF_ACMPNE, dynamic);
    }

    private void guardTarget(int target, PrimitiveLeaf leaf, Label dynamic) {
        out.visitVarInsn(ALOAD, target);
        out.visitTypeInsn(INSTANCEOF, functions.owner);
        out.visitJumpInsn(IFEQ, dynamic);
        out.visitVarInsn(ALOAD, target);
        out.visitTypeInsn(CHECKCAST, functions.owner);
        out.visitFieldInsn(GETFIELD, functions.owner, "id", "I");
        out.visitLdcInsn(leaf.id);
        out.visitJumpInsn(IF_ICMPNE, dynamic);
        out.visitVarInsn(ALOAD, target);
        out.visitTypeInsn(CHECKCAST, functions.owner);
        out.visitFieldInsn(GETFIELD, functions.owner, "ownerGlobals", "L" + GLOBALS + ";");
        out.visitVarInsn(ALOAD, 0);
        out.visitJumpInsn(IF_ACMPNE, dynamic);
    }

    private void unary(String operation, Value operand) {
        value(operand);
        out.visitInsn(DUP);
        out.visitFieldInsn(GETSTATIC, CORE + "UnaryOp", operation, "L" + CORE + "UnaryOp;");
        out.visitInsn(SWAP);
        out.visitMethodInsn(INVOKESTATIC, VM + "LuaArith", "apply", "(L" + CORE + "UnaryOp;" + V + ")" + V, false);
        // LuaArith returns Java null when the VM should try the unary metamethod.
        Label direct = new Label(), found = new Label(), done = new Label();
        out.visitInsn(DUP);
        out.visitJumpInsn(IFNONNULL, direct);
        out.visitInsn(POP);
        out.visitInsn(DUP);
        out.visitVarInsn(ALOAD, 0);
        String thread = "L" + CORE + "LuaThread;", meta = CORE + "Metamethod";
        out.visitFieldInsn(GETFIELD, GLOBALS, "running", thread);
        out.visitInsn(SWAP);
        out.visitFieldInsn(GETSTATIC, meta, operation, "L" + meta + ";");
        out.visitMethodInsn(INVOKESTATIC, meta, "getTmByObj", "(" + thread + V + "L" + meta + ";)" + V, false);
        out.visitInsn(DUP);
        out.visitJumpInsn(IFNONNULL, found);
        String error = CORE + "LuaError";
        out.visitTypeInsn(NEW, error);
        out.visitInsn(DUP);
        text("Invalid operand for " + operation);
        out.visitMethodInsn(INVOKESPECIAL, error, "<init>", "(" + STRING + ")V", false);
        out.visitInsn(ATHROW);
        out.visitLabel(found);
        // [operand, handler] -> [globals, handler, operand, operand].
        out.visitVarInsn(ALOAD, 0);
        out.visitInsn(SWAP);
        out.visitInsn(DUP2_X1);
        out.visitInsn(POP2);
        out.visitInsn(DUP);
        prepend();
        calls.invoke(Results.ONE, JavaCallPlan.Dispatch.LUA);
        out.visitJumpInsn(GOTO, done);
        out.visitLabel(direct);
        out.visitInsn(SWAP);
        out.visitInsn(POP);
        out.visitLabel(done);
    }

    private void match(Value.Match expr) {
        var end = new Label();
        value(expr.getSelector());
        for (var arm : expr.getArms()) {
            var next = new Label();
            if (!arm.getLabels().isEmpty()) {
                var hit = new Label();
                for (var label : arm.getLabels()) {
                    out.visitInsn(DUP);
                    value(label);
                    out.visitMethodInsn(INVOKESTATIC, VM + "LuaCompare", "equalObj", "(" + V + V + ")Z", false);
                    out.visitJumpInsn(IFNE, hit);
                }
                out.visitJumpInsn(GOTO, next);
                out.visitLabel(hit);
            }
            out.visitInsn(POP);
            value(arm.getResult());
            if (!arm.getLabels().isEmpty()) {
                out.visitJumpInsn(GOTO, end);
                out.visitLabel(next);
            }
        }
        out.visitLabel(end);
    }

    @Override public void value(Value expr) {
        if (expr instanceof Value.Constant literal) constant(literal);
        else if (expr instanceof Value.Varargs extra) {
            if (variadic == null || extra.getSymbol() != variadic)
                throw new UnsupportedOperationException("Varargs outside their declaring function");
            out.visitVarInsn(ALOAD, 1);
            out.visitLdcInsn(firstExtra);
            if (extra.getResults() == Results.OPEN) virtual(ARGS, "subargs", "(I)" + A);
            else virtual(ARGS, "arg", "(I)" + V);
        }
        else if (expr instanceof Value.Lambda fn) {
            mark(fn.getSpan());
            function(fn.getParameters(), fn.getCaptures(), fn.getBody(), fn.getAsync(), fn.getVariadic());
        }
        else if (expr instanceof Value.Read read) {
            out.visitVarInsn(ALOAD, slots.index(read.getSymbol()));
            if (functions.metadata.isCaptured(read.getSymbol())) {
                out.visitInsn(ICONST_1);
                virtual(VALUE, "rawget", "(I)" + V);
            }
        }
        else if (expr instanceof Value.Host host && supportsHost(host.getName())) {
            out.visitVarInsn(ALOAD, 0);
            mark(host.getSpan());
            member(host.getName());
        } else if (expr instanceof Value.Module module) {
            // Use this state's PackageLib, including its searchers, cache and loader data.
            // A module name is already a decoded literal validated by the frontend.
            out.visitVarInsn(ALOAD, 0);
            out.visitInsn(DUP);
            mark(module.getSpan());
            member("require");
            text(module.getName());
            box(STRING, "LuaString");
            calls.invoke(module.getResults(), JavaCallPlan.Dispatch.LUA);
        } else if (expr instanceof Value.Apply call) {
            if (direct(call)) return;
            calls.apply(call);
        } else if (expr instanceof Value.Method call) {
            calls.method(call);
        } else if (expr instanceof Value.SafeCall call) {
            calls.safe(call);
        } else if (expr instanceof Value.MemberRead read) {
            value(read.getReceiver());
            mark(read.getSpan());
            member(read.getName());
        } else if (expr instanceof Value.SafeRead read) {
            value(read.getReceiver());
            out.visitInsn(DUP);
            virtual(VALUE, "isnil", "()Z");
            var end = new Label();
            out.visitJumpInsn(IFNE, end);
            member(read.getName());
            out.visitLabel(end);
        } else if (expr instanceof Value.IndexRead read) {
            value(read.getReceiver());
            value(read.getKey());
            mark(read.getSpan());
            bracket();
        } else if (expr instanceof Value.TableValue table) {
            String type = CORE + "LuaTable";
            out.visitTypeInsn(NEW, type);
            out.visitInsn(DUP);
            out.visitMethodInsn(INVOKESPECIAL, type, "<init>", "()V", false);
            out.visitTypeInsn(CHECKCAST, VALUE);
            int sequence = 0;
            boolean computed = false;
            for (var field : table.getEntries()) {
                out.visitInsn(DUP);
                if (field.getName() != null) {
                    text(field.getName());
                    box(STRING, "LuaString");
                } else if (field.getKey() != null) {
                    computed = true;
                    value(field.getKey());
                } else {
                    if (field.getValue() instanceof Value.Multiple tail && tail.getResults() == Results.OPEN) {
                        if (computed) throw new UnsupportedOperationException("Mixed computed and sequential fields require the VM");
                        out.visitLdcInsn(sequence);
                        value(tail);
                        functions.appendTail(out);
                        continue;
                    }
                    out.visitLdcInsn((long) ++sequence);
                    box("J", "LuaInteger");
                }
                // SETLIST batches can overwrite computed numeric keys in a different order.
                if (computed && sequence != 0)
                    throw new UnsupportedOperationException("Mixed computed and sequential fields require the VM");
                value(field.getValue());
                virtual(VALUE, "rawset", "(" + V + V + ")V");
            }
        } else if (expr instanceof Value.Negate unary) {
            unary("UNM", unary.getOperand());
        } else if (expr instanceof Value.BitNot unary) {
            unary("BNOT", unary.getOperand());
        } else if (expr instanceof Value.Length unary) {
            value(unary.getOperand());
            mark(unary.getSpan());
            out.visitVarInsn(ALOAD, 0);
            out.visitMethodInsn(INVOKESTATIC, VM + "LuaArith", "length",
                    "(" + V + "L" + GLOBALS + ";)" + V, false);
        } else if (expr instanceof Value.Not unary) {
            value(unary.getOperand());
            virtual(VALUE, "not", "()" + V);
        } else if (expr instanceof Value.Match selection) {
            match(selection);
        } else if (expr instanceof Value.Branch choice) {
            var otherwise = new Label();
            var end = new Label();
            branchFalse(choice.getTest(), otherwise);
            value(choice.getYes());
            out.visitJumpInsn(GOTO, end);
            out.visitLabel(otherwise);
            value(choice.getNo());
            out.visitLabel(end);
        } else if (expr instanceof Value.Coalesce op) {
            lazy(op.getLeft(), "??", op.getRight());
        } else if (expr instanceof Value.Binary op) {
            binary(op);
        } else {
            mark(expr.getSpan());
            throw new UnsupportedOperationException("Unsupported dynamic expression: " + expr.getClass().getSimpleName());
        }
    }

    private void text(String s) {
        if (s.length() > MAX_TEXT) throw new UnsupportedOperationException("JVM constant too large");
        out.visitLdcInsn(s);
    }

    @Override public void member(String key) {
        text(key);
        box(STRING, "LuaString");
        index();
    }

    private void index() {
        // LuaValue.get is raw. Use the VM's normal lookup for Java userdata and __index.
        out.visitMethodInsn(INVOKESTATIC, VM + "LuaIndex", "finishGet", "(" + V + V + ")" + V, false);
    }

    private void address(Destination target) {
        if (target instanceof Destination.MemberSlot field) {
            value(field.getReceiver());
            text(field.getName());
            box(STRING, "LuaString");
        } else if (target instanceof Destination.IndexSlot index) {
            value(index.getReceiver());
            value(index.getKey());
        } else throw new UnsupportedOperationException("Expected a member or index target");
    }

    private static final String COMPILED_INDEX = "org/luajvm/bind/CompiledIndex";

    private void bracket() {
        out.visitMethodInsn(INVOKESTATIC, COMPILED_INDEX, "get", "(" + V + V + ")" + V, false);
    }

    private void write(Destination target) {
        boolean bracket = target instanceof Destination.IndexSlot;
        out.visitMethodInsn(INVOKESTATIC, bracket ? COMPILED_INDEX : VM + "LuaIndex",
                bracket ? "set" : "finishSet", "(" + V + V + V + ")V", false);
    }

    private void lazy(Value left, String op, Value right) {
        value(left);
        out.visitInsn(DUP);
        virtual(VALUE, op.equals("??") ? "isnil" : "toboolean", "()Z");
        var done = new Label();
        out.visitJumpInsn(op.equals("or") ? IFNE : IFEQ, done);
        out.visitInsn(POP);
        value(right);
        out.visitLabel(done);
    }

    private void binary(Value.Binary expr) {
        String op = expr.getOperation();
        var a = expr.getLeft();
        var b = expr.getRight();
        String method = comparison(op);
        if (method != null) {
            value(a);
            value(b);
            mark(expr.getSpan());
            if (op.startsWith(">")) out.visitInsn(SWAP);
            out.visitMethodInsn(INVOKESTATIC, VM + "LuaCompare", method, "(" + V + V + ")Z", false);
            if (op.equals("~=")) {
                out.visitInsn(ICONST_1);
                out.visitInsn(IXOR);
            }
            box("Z", "LuaBoolean");
        } else if (op.equals("or") || op.equals("and")) {
            lazy(a, op, b);
        } else if (op.equals("+") && b instanceof Value.Binary product && product.getOperation().equals("*")
                && lines[expr.getSpan().getStart()] == lines[product.getSpan().getStart()]) {
            // Keep distinct source positions on the ordinary path for multiline expressions.
            value(a);
            value(product.getLeft());
            value(product.getRight());
            mark(expr.getSpan());
            out.visitVarInsn(ALOAD, 0);
            out.visitMethodInsn(INVOKESTATIC, VM + "LuaArith", "addProduct",
                    "(" + V + V + V + "L" + GLOBALS + ";)" + V, false);
        } else {
            operation(op);
            value(a);
            value(b);
            mark(expr.getSpan());
            arithmetic();
        }
    }

    private void operation(String op) {
        String operation = operationName(op);
        if (operation == null) throw new UnsupportedOperationException("Unsupported operator " + op);
        out.visitFieldInsn(GETSTATIC, CORE + "BinaryOp", operation, "L" + CORE + "BinaryOp;");
    }

    private void arithmetic() {
        out.visitVarInsn(ALOAD, 0);
        out.visitMethodInsn(INVOKESTATIC, VM + "LuaArith", "applyCompiled",
                "(L" + CORE + "BinaryOp;" + V + V + "L" + GLOBALS + ";)" + V, false);
    }

    private void box(String type, String result) {
        box(out, type, result);
    }

    private static void box(MethodVisitor out, String type, String result) {
        out.visitMethodInsn(INVOKESTATIC, VALUE, "valueOf", "(" + type + ")L" + CORE + result + ";", false);
        // All merge points see exactly LuaValue, independent of the compiler's class loader.
        out.visitTypeInsn(CHECKCAST, VALUE);
    }

    private static void literalBytes(MethodVisitor method, String bytes) {
        method.visitLdcInsn(bytes);
        method.visitFieldInsn(GETSTATIC, "java/nio/charset/StandardCharsets", "ISO_8859_1", "Ljava/nio/charset/Charset;");
        method.visitMethodInsn(INVOKEVIRTUAL, "java/lang/String", "getBytes", "(Ljava/nio/charset/Charset;)[B", false);
        method.visitMethodInsn(INVOKESTATIC, VALUE, "valueOf", "([B)L" + CORE + "LuaString;", false);
        method.visitTypeInsn(CHECKCAST, VALUE);
    }

    @Override public void shortString(String bytes) {
        var pool = functions.shortStrings;
        if (pool.size() < 128 || pool.containsKey(bytes)) {
            String field = pool.computeIfAbsent(bytes, ignored -> "literal$" + pool.size());
            out.visitFieldInsn(GETSTATIC, functions.owner, field, V);
        } else literalBytes(out, bytes);
    }

    private void constant(Value.Constant literal) {
        String raw = literal.getSpelling();
        switch (literal.getKind()) {
            case NIL -> out.visitFieldInsn(GETSTATIC, VALUE, "NIL", V);
            case BOOLEAN -> {
                out.visitInsn(raw.equals("true") ? ICONST_1 : ICONST_0);
                box("Z", "LuaBoolean");
            }
            case INTEGER -> {
                out.visitLdcInsn(Long.parseLong(raw));
                box("J", "LuaInteger");
            }
            default -> {
                // Use the runtime lexer for exact byte escapes, long-string newlines and float rounding.
                var lexer = literalLexer(raw);
                if (lexer.t.token == Lexer.TK_STRING) {
                    String bytes = new String(lexer.t.ts.bytes(), StandardCharsets.ISO_8859_1);
                    if (bytes.length() > MAX_TEXT) throw new UnsupportedOperationException("JVM constant too large");
                    if (lexer.t.ts.tt_ == LuaValue.LUA_VSHRSTR) shortString(bytes);
                    else literalBytes(out, bytes);
                } else if (lexer.t.token == Lexer.TK_FLT) {
                    out.visitLdcInsn(lexer.t.r);
                    box("D", "LuaNumber");
                } else throw new UnsupportedOperationException("Invalid dynamic literal");
                lexer.nextToken();
                if (lexer.t.token != Lexer.TK_EOS) throw new UnsupportedOperationException("Invalid literal suffix");
            }
        }
    }
}
