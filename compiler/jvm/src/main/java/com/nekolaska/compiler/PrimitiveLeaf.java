package com.nekolaska.compiler;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.objectweb.asm.Opcodes.*;

/** Pure single-result leaf. A specialization is additional code, never a type promise
 * made by a source annotation. No calls, indexing, suspension or observable writes. */
final class PrimitiveLeaf {
    enum Kind {
        INTEGER("J", "LuaInteger", LLOAD, LSTORE, LRETURN),
        FLOAT("D", "LuaFloat", DLOAD, DSTORE, DRETURN),
        BOOLEAN("Z", "LuaBoolean", ILOAD, ISTORE, IRETURN);

        final String descriptor, wrapper;
        final int load, store, ret;
        Kind(String descriptor, String wrapper, int load, int store, int ret) {
            this.descriptor = descriptor;
            this.wrapper = "org/luajvm/core/" + wrapper;
            this.load = load;
            this.store = store;
            this.ret = ret;
        }
    }

    final int id;
    final List<Integer> parameters;
    final List<Variant> variants;
    private final List<Integer> slots;
    private final List<Value> locals = new ArrayList<>();
    private final Value result;
    private final LeafShape.Proof proof;

    private PrimitiveLeaf(int id, List<Integer> parameters, List<Statement> body, LeafShape.Proof proof,
                          Map<Integer, NumericHint> hints) {
        this.id = id;
        this.parameters = parameters;
        this.slots = new ArrayList<>(parameters);
        for (int i = 0; i < body.size() - 1; i++) {
            Statement.Declare local = (Statement.Declare) body.get(i);
            slots.add(local.getSymbols().get(0));
            locals.add(local.getInitializers().get(0));
        }
        this.result = ((Statement.Exit) body.get(body.size() - 1)).getValues().get(0);
        this.proof = proof;
        if (proof.getShape() == LeafShape.BOOLEAN) {
            variants = List.of(new Variant(Kind.BOOLEAN, 0));
        } else {
            var integer = new Variant(Kind.INTEGER, 0);
            var floating = new Variant(Kind.FLOAT, (1 << parameters.size()) - 1);
            int mask = mixedMask(parameters, hints);
            variants = mask == 0 ? List.of(integer, floating)
                    : List.of(new Variant(null, mask), integer, floating);
        }
    }

    static PrimitiveLeaf plan(int id, List<Integer> parameters, List<Statement> body) {
        return plan(id, parameters, body, Map.of());
    }

    static PrimitiveLeaf plan(int id, List<Integer> parameters, List<Statement> body, Map<Integer, NumericHint> hints) {
        LeafShape.Proof proof = LeafShape.prove(parameters, body);
        return proof == null ? null : new PrimitiveLeaf(id, parameters, body, proof, hints);
    }

    // At most one additional method. Never enumerate all combinations or infer
    // exact runtime tags from Number, nullable, or unannotated parameters.
    private static int mixedMask(List<Integer> parameters, Map<Integer, NumericHint> hints) {
        if (parameters.size() == 1 || hints.isEmpty()) return 0;
        int mask = 0;
        for (int i = 0; i < parameters.size(); i++) {
            var hint = hints.get(parameters.get(i));
            if (hint == null) return 0;
            if (hint == NumericHint.FLOAT) mask |= 1 << i;
        }
        return mask == (1 << parameters.size()) - 1 ? 0 : mask;
    }

    Variant uniform(Kind kind) {
        for (var variant : variants) if (variant.uniform == kind) return variant;
        return null;
    }

    /** One method signature drives argument guards, unboxing and expression emission. */
    final class Variant {
        final Kind uniform; // null for the single mixed signature
        final int floats;
        final String name, descriptor;
        final Kind output;

        Variant(Kind uniform, int floats) {
            this.uniform = uniform;
            this.floats = floats;
            output = type(result);
            StringBuilder inputs = new StringBuilder();
            for (int i = 0; i < parameters.size(); i++) inputs.append(argument(i).descriptor);
            name = "fn" + id + "$" + (uniform == null ? inputs.toString() : uniform.descriptor);
            descriptor = "(" + inputs + ")" + output.descriptor;
        }

        Kind argument(int i) {
            if (uniform != null) return uniform;
            return (floats & (1 << i)) == 0 ? Kind.INTEGER : Kind.FLOAT;
        }

        Kind type(Value value) {
            if (uniform == Kind.BOOLEAN) return Kind.BOOLEAN;
            return proof.floating(value, floats) ? Kind.FLOAT : Kind.INTEGER;
        }
    }

    void emit(ClassWriter writer, int[] lines) {
        for (var variant : variants) {
            var out = writer.visitMethod(ACC_PRIVATE | ACC_STATIC, variant.name, variant.descriptor, null, null);
            out.visitCode();
            for (int i = 0; i < locals.size(); i++) {
                var initializer = locals.get(i);
                mark(out, lines, initializer);
                emitValue(out, variant, initializer, 0);
                out.visitVarInsn(variant.type(initializer).store, 2 * (parameters.size() + i));
            }
            mark(out, lines, result);
            emitValue(out, variant, result, 0);
            out.visitInsn(variant.output.ret);
            out.visitMaxs(0, 0);
            out.visitEnd();
        }
    }

    private static void mark(MethodVisitor out, int[] lines, Value expression) {
        Label label = new Label();
        out.visitLabel(label);
        out.visitLineNumber(lines[expression.getSpan().getStart()], label);
    }

    /** Consume and produce a single primitive. The caller reserves two scratch slots.
     * Bound inlining to a tiny expression; longer bodies use the same primitive ABI. */
    boolean canInlineUnary() { return parameters.size() == 1 && locals.isEmpty() && tiny(result, 2); }

    boolean inlineUnary(MethodVisitor out, Variant variant, int scratch) {
        if (!canInlineUnary()) return false;
        out.visitVarInsn(variant.argument(0).store, scratch);
        emitValue(out, variant, result, scratch);
        return true;
    }

    private static boolean tiny(Value value, int depth) {
        if (value instanceof Value.Read || value instanceof Value.Constant) return true;
        if (depth == 0) return false;
        if (value instanceof Value.Binary b) return tiny(b.getLeft(), depth - 1) && tiny(b.getRight(), depth - 1);
        if (value instanceof Value.Negate n) return tiny(n.getOperand(), depth - 1);
        return value instanceof Value.Not n && tiny(n.getOperand(), depth - 1);
    }

    private void operand(MethodVisitor out, Variant variant, Kind operation, Value value, int base) {
        emitValue(out, variant, value, base);
        // Promote only after evaluating the child in its own representation.
        if (operation == Kind.FLOAT && variant.type(value) == Kind.INTEGER) out.visitInsn(L2D);
    }

    private void emitValue(MethodVisitor out, Variant variant, Value value, int base) {
        Kind kind = variant.type(value);
        if (value instanceof Value.Read read) {
            out.visitVarInsn(kind.load, base + slots.indexOf(read.getSymbol()) * (kind == Kind.BOOLEAN ? 1 : 2));
        } else if (value instanceof Value.Constant c) {
            emitNumber(out, c);
        } else if (value instanceof Value.Negate neg) {
            emitValue(out, variant, neg.getOperand(), base);
            out.visitInsn(kind == Kind.INTEGER ? LNEG : DNEG);
        } else if (value instanceof Value.Not not) {
            emitValue(out, variant, not.getOperand(), base);
            out.visitInsn(ICONST_1);
            out.visitInsn(IXOR);
        } else if (value instanceof Value.Binary b) {
            operand(out, variant, kind, b.getLeft(), base);
            operand(out, variant, kind, b.getRight(), base);
            out.visitInsn(arithmetic(b.getOperation(), kind == Kind.INTEGER));
        } else throw new AssertionError(value);
    }

    static void emitNumber(MethodVisitor out, Value.Constant c) {
        if (c.getKind() == ValueKind.INTEGER) {
            out.visitLdcInsn(Long.parseLong(c.getSpelling()));
        } else {
            var lexer = ClassCapabilities.literalLexer(c.getSpelling());
            if (lexer.t.token != org.luajvm.compiler.Lexer.TK_FLT)
                throw new UnsupportedOperationException("Expected a floating literal");
            out.visitLdcInsn(lexer.t.r);
        }
    }

    static int arithmetic(String operation, boolean integer) {
        return switch (operation) {
            case "+" -> integer ? LADD : DADD;
            case "-" -> integer ? LSUB : DSUB;
            case "*" -> integer ? LMUL : DMUL;
            case "/" -> DDIV;
            default -> throw new AssertionError(operation);
        };
    }
}
