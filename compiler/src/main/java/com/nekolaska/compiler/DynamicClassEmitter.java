package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Status;
import org.luajvm.compiler.Lexer;
import org.luajvm.core.LuaError;
import org.objectweb.asm.*;

import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.objectweb.asm.Opcodes.*;

/** Direct bytecode for APPLICATION's dynamic subset. The emitted class links only
 * to runtime-core and the JDK. run(Globals) must be entered under the state lock.
 * No implicit lookup of Java classes, module loading or coroutine suspension. */
final class DynamicClassEmitter {
    private static final String CORE = "org/luajvm/core/", VM = "org/luajvm/vm/";
    private static final String VALUE = CORE + "LuaValue", V = "L" + VALUE + ";";
    private static final String ARGS = CORE + "Varargs", A = "L" + ARGS + ";";
    private static final String GLOBALS = CORE + "Globals", FN = "L" + CORE + "LuaFunction;";
    private static final String STRING = "Ljava/lang/String;";
    private final MethodVisitor out;
    private final Functions functions;
    private int nextSlot = 1;
    private final Map<Integer, Integer> slots = new HashMap<>();
    private final int[] lines;
    private int line = 1;

    private DynamicClassEmitter(MethodVisitor out, Functions functions, int[] lines) {
        this.out = out;
        this.functions = functions;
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

    static LuaCompiler.Result emit(String name, CompilerInput input) {
        if (!(input instanceof CompilerInput.Locals chunk))
            return JvmClassBackend.failure(Status.UNSUPPORTED, "Expected bound application", null);
        if (name.length() > 65535 / 3)
            return JvmClassBackend.failure(Status.LIMIT, "Source name too long", null);
        String binary = JvmClassBackend.binaryName(name, chunk.getSource()) + "_Dynamic";
        var writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        var functions = new Functions(binary.replace('.', '/'), writer);
        writer.visit(V1_8, ACC_PUBLIC | ACC_FINAL | ACC_SUPER, functions.owner, null, CORE + "LuaFunction", null);
        writer.visitSource(name, null);
        var method = writer.visitMethod(ACC_PUBLIC | ACC_STATIC, "run", "(L" + GLOBALS + ";)" + A, null, null);
        var code = new DynamicClassEmitter(method, functions, sourceLines(chunk.getSource()));
        try {
            method.visitCode();
            code.block(chunk.getBody());
            code.none();
            method.visitInsn(ARETURN);
            method.visitMaxs(0, 0);
            method.visitEnd();
            functions.dispatch(writer);
            writer.visitEnd();
            return new JvmClassBackend.Compiled(name, binary, writer.toByteArray(), functions.lines);
        } catch (UnsupportedOperationException | LuaError problem) {
            return JvmClassBackend.failure(Status.UNSUPPORTED, problem.getMessage(), code.line);
        } catch (ClassTooLargeException | MethodTooLargeException | StackOverflowError limit) {
            return JvmClassBackend.failure(Status.LIMIT, "Dynamic Class budget exceeded", code.line);
        }
    }

    /** One generated class per module, one instance per function evaluation. Each
     * branch gets its own locals and binds arguments using Lua's nil padding. */
    private static final class Functions {
        final String owner;
        final ClassWriter writer;
        final List<Label> labels = new ArrayList<>();
        final List<Integer> lines = new ArrayList<>();
        Functions(String owner, ClassWriter writer) { this.owner = owner; this.writer = writer; }

        void dispatch(ClassWriter writer) {
            writer.visitField(ACC_PRIVATE | ACC_FINAL, "id", "I", null, null).visitEnd();
            var init = writer.visitMethod(ACC_PRIVATE, "<init>", "(L" + GLOBALS + ";I)V", null, null);
            init.visitCode();
            init.visitVarInsn(ALOAD, 0);
            init.visitMethodInsn(INVOKESPECIAL, CORE + "LuaFunction", "<init>", "()V", false);
            init.visitVarInsn(ALOAD, 0);
            init.visitVarInsn(ILOAD, 2);
            init.visitFieldInsn(PUTFIELD, owner, "id", "I");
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
                call.visitTableSwitchInsn(0, labels.size() - 1, invalid, labels.toArray(Label[]::new));
                for (int i = 0; i < labels.size(); i++) {
                    call.visitLabel(labels.get(i));
                    call.visitVarInsn(ALOAD, 0);
                    call.visitFieldInsn(GETFIELD, owner, "ownerGlobals", "L" + GLOBALS + ";");
                    call.visitVarInsn(ALOAD, 1);
                    call.visitMethodInsn(INVOKESTATIC, owner, "fn" + i, "(L" + GLOBALS + ";" + A + ")" + A, false);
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

    private void function(List<Integer> parameters, List<Integer> captures, List<Statement> body, boolean async) {
        if (async || !captures.isEmpty())
            throw new UnsupportedOperationException("Async functions and captured locals require the VM");
        int id = functions.labels.size();
        if (id >= 256) throw new UnsupportedOperationException("Too many dynamic functions");
        functions.labels.add(new Label());
        functions.lines.add(line);
        var method = functions.writer.visitMethod(ACC_PRIVATE | ACC_STATIC, "fn" + id,
                "(L" + GLOBALS + ";" + A + ")" + A, null, null);
        var child = new DynamicClassEmitter(method, functions, lines);
        child.nextSlot = 2;
        method.visitCode();
        method.visitVarInsn(ALOAD, 1);
        int position = 1;
        for (int param : parameters) {
            child.slots.put(param, child.nextSlot);
            child.store(child.nextSlot++, position++);
        }
        method.visitInsn(POP);
        try {
            child.block(body);
        } catch (UnsupportedOperationException e) {
            line = child.line;
            throw e;
        }
        child.none();
        method.visitInsn(ARETURN);
        method.visitMaxs(0, 0);
        method.visitEnd();
        out.visitTypeInsn(NEW, functions.owner);
        out.visitInsn(DUP);
        out.visitVarInsn(ALOAD, 0);
        out.visitLdcInsn(id);
        out.visitMethodInsn(INVOKESPECIAL, functions.owner, "<init>", "(L" + GLOBALS + ";I)V", false);
        out.visitTypeInsn(CHECKCAST, VALUE);
    }

    private void mark(Span span) {
        line = lines[span.getStart()];
        if (line > 65535) throw new UnsupportedOperationException("JVM line number overflow");
        var here = new Label();
        out.visitLabel(here);
        out.visitLineNumber(line, here);
    }

    private void virtual(String owner, String name, String descriptor) {
        out.visitMethodInsn(INVOKEVIRTUAL, owner, name, descriptor, false);
    }

    private void none() { out.visitFieldInsn(GETSTATIC, VALUE, "NONE", V); }

    private int slot(int symbol) {
        var index = slots.get(symbol);
        if (index == null) throw new UnsupportedOperationException("Unknown or captured local");
        return index;
    }

    private void block(List<Statement> body) {
        for (var stmt : body) {
            mark(stmt.getSpan());
            if (stmt instanceof Statement.LocalFunction fn) {
                function(fn.getParameters(), fn.getCaptures(), fn.getBody(), fn.getAsync());
                slots.put(fn.getSymbol(), nextSlot);
                out.visitVarInsn(ASTORE, nextSlot++);
            } else if (stmt instanceof Statement.Declare declaration) {
                tuple(declaration.getInitializers());
                int i = 1;
                for (int id : declaration.getSymbols()) {
                    int next = nextSlot++;
                    slots.put(id, next);
                    store(next, i++);
                }
                out.visitInsn(POP);
            } else if (stmt instanceof Statement.Store update) {
                value(update.getValue());
                out.visitVarInsn(ASTORE, slot(update.getSymbol()));
            } else if (stmt instanceof Statement.AssignList update) {
                tuple(update.getValues());
                int i = 1;
                for (var target : update.getTargets()) {
                    if (!(target instanceof Destination.Slot local))
                        throw new UnsupportedOperationException("Only local assignment is supported");
                    store(slot(local.getSymbol()), i++);
                }
                out.visitInsn(POP);
            } else if (stmt instanceof Statement.Exit exit) {
                tuple(exit.getValues());
                out.visitInsn(ARETURN);
            } else if (stmt instanceof Statement.Effect effect) {
                value(effect.getCall());
                out.visitInsn(POP);
            } else if (stmt instanceof Statement.Scope scope) block(scope.getBody());
            else if (stmt instanceof Statement.Choose choice) {
                var end = new Label();
                for (var arm : choice.getArms()) {
                    var next = new Label();
                    if (arm.getTest() != null) branchFalse(arm.getTest(), next);
                    block(arm.getBody());
                    out.visitJumpInsn(GOTO, end);
                    out.visitLabel(next);
                }
                out.visitLabel(end);
            } else if (stmt instanceof Statement.While loop) {
                var head = new Label();
                var end = new Label();
                out.visitLabel(head);
                branchFalse(loop.getTest(), end);
                block(loop.getBody());
                out.visitJumpInsn(GOTO, head);
                out.visitLabel(end);
            } else throw new UnsupportedOperationException("Unsupported dynamic statement at " + stmt.getSpan().getStart());
        }
    }

    private void store(int slot, int position) {
        out.visitInsn(DUP);
        out.visitLdcInsn(position);
        virtual(ARGS, "arg", "(I)" + V);
        out.visitVarInsn(ASTORE, slot);
    }

    private void branchFalse(Value test, Label label) {
        value(test);
        virtual(VALUE, "toboolean", "()Z");
        out.visitJumpInsn(IFEQ, label);
    }

    // Evaluate left-to-right. Only a bare call at the end may contribute multiple results.
    private void tuple(List<Value> items) {
        if (items.size() > 128) throw new UnsupportedOperationException("Too many values");
        if (items.isEmpty()) { none(); return; }
        for (var item : items) value(item);
        for (int i = 1; i < items.size(); i++)
            out.visitMethodInsn(INVOKESTATIC, VALUE, "varargsOf", "(" + V + A + ")" + A, false);
    }

    private void value(Value expr) {
        if (expr instanceof Value.Constant literal) constant(literal);
        else if (expr instanceof Value.Lambda fn) {
            mark(fn.getSpan());
            function(fn.getParameters(), fn.getCaptures(), fn.getBody(), fn.getAsync());
        }
        else if (expr instanceof Value.Read read) out.visitVarInsn(ALOAD, slot(read.getSymbol()));
        else if (expr instanceof Value.Host host && host.getName().equals("java")) {
            out.visitVarInsn(ALOAD, 0);
            member("java");
        } else if (expr instanceof Value.Apply call) {
            out.visitVarInsn(ALOAD, 0);
            value(call.getCallee());
            tuple(call.getArguments());
            out.visitInsn(SWAP);
            virtual(VALUE, "checkfunction", "()" + FN);
            out.visitInsn(SWAP);
            virtual(GLOBALS, "invoke", "(" + FN + A + ")" + A);
            if (call.getResults() != Results.OPEN) virtual(ARGS, "arg1", "()" + V);
        } else if (expr instanceof Value.MemberRead read) {
            value(read.getReceiver());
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
            index();
        } else if (expr instanceof Value.TableValue table) {
            String type = CORE + "LuaTable";
            out.visitTypeInsn(NEW, type);
            out.visitInsn(DUP);
            out.visitMethodInsn(INVOKESPECIAL, type, "<init>", "()V", false);
            out.visitTypeInsn(CHECKCAST, VALUE);
            for (var field : table.getEntries()) {
                out.visitInsn(DUP);
                if (field.getName() == null)
                    throw new UnsupportedOperationException("Sequential and computed fields require the VM");
                text(field.getName());
                value(field.getValue());
                virtual(VALUE, "set", "(" + STRING + V + ")V");
            }
        } else if (expr instanceof Value.Negate unary) {
            out.visitFieldInsn(GETSTATIC, CORE + "UnaryOp", "UNM", "L" + CORE + "UnaryOp;");
            value(unary.getOperand());
            out.visitMethodInsn(INVOKESTATIC, VM + "LuaArith", "apply", "(L" + CORE + "UnaryOp;" + V + ")" + V, false);
        } else if (expr instanceof Value.Not unary) {
            value(unary.getOperand());
            virtual(VALUE, "not", "()" + V);
        } else if (expr instanceof Value.Coalesce op) {
            lazy(op.getLeft(), "??", op.getRight());
        } else if (expr instanceof Value.Binary op) {
            binary(op);
        } else throw new UnsupportedOperationException("Unsupported dynamic expression: " + expr.getClass().getSimpleName());
    }

    private void text(String s) {
        if (s.length() > 65535 / 3) throw new UnsupportedOperationException("JVM constant too large");
        out.visitLdcInsn(s);
    }

    private void member(String key) {
        text(key);
        box(STRING, "LuaString");
        index();
    }

    private void index() {
        // LuaValue.get is raw. Use the VM's normal lookup for Java userdata and __index.
        out.visitMethodInsn(INVOKESTATIC, VM + "LuaIndex", "finishGet", "(" + V + V + ")" + V, false);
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
        switch (op) {
            case "or", "and" -> lazy(a, op, b);
            case "==", "~=", "<", ">", "<=", ">=" -> {
                value(a);
                value(b);
                if (op.startsWith(">")) out.visitInsn(SWAP);
                String method = switch (op) {
                    case "==", "~=" -> "equalObj";
                    case "<", ">" -> "lessThan";
                    default -> "lessEqual";
                };
                out.visitMethodInsn(INVOKESTATIC, VM + "LuaCompare", method, "(" + V + V + ")Z", false);
                if (op.equals("~=")) {
                    out.visitInsn(ICONST_1);
                    out.visitInsn(IXOR);
                }
                box("Z", "LuaBoolean");
            }
            default -> {
                String operation = switch (op) {
                    case "+" -> "ADD";
                    case "-" -> "SUB";
                    case "*" -> "MUL";
                    case "/" -> "DIV";
                    case "%" -> "MOD";
                    case "^" -> "POW";
                    case ".." -> "CONCAT";
                    default -> throw new UnsupportedOperationException("Unsupported operator " + op);
                };
                String type = CORE + "BinaryOp";
                out.visitFieldInsn(GETSTATIC, type, operation, "L" + type + ";");
                value(a);
                value(b);
                out.visitMethodInsn(INVOKESTATIC, VM + "LuaArith", "apply", "(L" + type + ";" + V + V + ")" + V, false);
            }
        }
    }

    private void box(String type, String result) {
        out.visitMethodInsn(INVOKESTATIC, VALUE, "valueOf", "(" + type + ")L" + CORE + result + ";", false);
        // All merge points see exactly LuaValue, independent of the compiler's class loader.
        out.visitTypeInsn(CHECKCAST, VALUE);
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
                byte[] bytes = raw.getBytes(StandardCharsets.UTF_8);
                var lexer = new Lexer(bytes, 0, bytes.length, false, "@constant", true);
                lexer.nextToken();
                if (lexer.t.token == Lexer.TK_STRING) {
                    text(new String(lexer.t.ts.bytes(), StandardCharsets.ISO_8859_1));
                    out.visitFieldInsn(GETSTATIC, "java/nio/charset/StandardCharsets", "ISO_8859_1",
                            "Ljava/nio/charset/Charset;");
                    virtual("java/lang/String", "getBytes", "(Ljava/nio/charset/Charset;)[B");
                    box("[B", "LuaString");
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
