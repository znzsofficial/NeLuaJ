package neluaj.build.runtime;

import java.util.List;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/** Ports the 20261203 try-loop lowering to the two legacy LuaJ++ parsers. */
final class RuntimeCompilerPatch implements Opcodes {
    private static final String RUNTIME = "org/luaj/compiler/";
    private static final String EDITOR = "com/myopicmobile/textwarrior/common/";
    private static final String LUA_STRING = "org/luaj/LuaString";
    private static final String LUA_STRING_TYPE = "Lorg/luaj/LuaString;";

    private static final int TK_BREAK = 258;
    private static final int TK_CONTINUE = 261;
    private static final int TK_GOTO = 272;
    private static final int OP_JMP = 23;
    private static final int OP_RETURN = 31;
    private static final int OP_TCALL = 53;
    private static final int TRY_BREAK = 1;
    private static final int TRY_CONTINUE = 2;
    private static final int TCALL_TRANSFER = 0x100;

    private static final String TRY_BODY = "neluaj$tryBody";
    private static final String TRANSFERS = "neluaj$tryTransfers";
    private static final String CROSSES_TRY = "neluaj$loopCrossesTry";
    private static final String EMIT_RETURN = "neluaj$emitTryReturn";
    private static final String TRY_KIND = "neluaj$tryTransferKind";
    private static final String PARSE_TRY_BODY = "neluaj$parseTryBody";
    private static final String ADD_GOTO = "neluaj$addGoto";
    private static final String ADD_GOTO_DESC = "(" + LUA_STRING_TYPE + "II)V";
    private static final String EMIT_TRY_CALL = "neluaj$emitTryCall";
    private static final String EMIT_SLOT = "neluaj$emitTrySlot";
    private static final String EMIT_SLOT_DESC = "(IILjava/lang/String;I)V";

    private final ClassNode node;
    private final String lex;
    private final String func;
    private final String block;
    private final String constants;
    private final String intPtrType;
    private final boolean editor;

    private RuntimeCompilerPatch(ClassNode node, String packageName) {
        this.node = node;
        lex = packageName + "LexState";
        func = packageName + "FuncState";
        block = func + "$BlockCnt";
        constants = packageName + "Constants";
        intPtrType = "L" + packageName + "IntPtr;";
        editor = packageName.equals(EDITOR);
    }

    static void apply(ClassNode node) {
        switch (node.name) {
            case RUNTIME + "LexState" -> new RuntimeCompilerPatch(node, RUNTIME).patchLexState();
            case EDITOR + "LexState" -> new RuntimeCompilerPatch(node, EDITOR).patchLexState();
            case RUNTIME + "FuncState" -> new RuntimeCompilerPatch(node, RUNTIME).patchFuncState();
            case EDITOR + "FuncState" -> new RuntimeCompilerPatch(node, EDITOR).patchFuncState();
            default -> throw new IllegalArgumentException("Unexpected LuaJ++ compiler class: " + node.name);
        }
    }

    private void patchFuncState() {
        node.fields.add(new FieldNode(ACC_SYNTHETIC, TRY_BODY, "Z", null, null));
        node.fields.add(new FieldNode(ACC_SYNTHETIC, TRANSFERS, "I", null, null));

        // Look for the nearest loop, walking up only from a synthetic try/catch/finally body.
        // An ordinary function can own the target loop, but it cannot be crossed.
        LabelNode searchFunction = new LabelNode();
        LabelNode searchBlock = new LabelNode();
        LabelNode nextBlock = new LabelNode();
        LabelNode nextFunction = new LabelNode();
        LabelNode noTransfer = new LabelNode();
        method(0, CROSSES_TRY, "()Z").instructions.add(code(
                aload(0), new VarInsnNode(ASTORE, 1),
                aload(0), getField(func, TRY_BODY, "Z"), new JumpInsnNode(IFEQ, noTransfer),
                searchFunction, frame(func, func),
                aload(1), getField(func, "f", type(block)), new VarInsnNode(ASTORE, 2),
                searchBlock, frame(func, func, block),
                aload(2), new JumpInsnNode(IFNULL, nextFunction),
                aload(2), getField(block, "f", "Z"), new JumpInsnNode(IFEQ, nextBlock),
                aload(1), aload(0), new JumpInsnNode(IF_ACMPEQ, noTransfer),
                integer(1), op(IRETURN),
                nextBlock, frame(func, func, block),
                aload(2), getField(block, "a", type(block)), new VarInsnNode(ASTORE, 2),
                new JumpInsnNode(GOTO, searchBlock),
                nextFunction, frame(func, func, block),
                aload(1), getField(func, TRY_BODY, "Z"), new JumpInsnNode(IFEQ, noTransfer),
                aload(1), getField(func, "c", type(func)), new VarInsnNode(ASTORE, 1),
                aload(1), new JumpInsnNode(IFNONNULL, searchFunction),
                noTransfer, frame(func, func), integer(0), op(IRETURN)
        ));

        // Record the kind for the enclosing TCALL and return the matching VM transfer marker.
        method(0, EMIT_RETURN, "(I)V").instructions.add(code(
                aload(0), op(DUP), getField(func, TRANSFERS, "I"), iload(1), op(IOR),
                putField(func, TRANSFERS, "I"),
                aload(0), integer(OP_RETURN), integer(0), integer(1), iload(1),
                virtual(func, "b", "(IIII)I"), op(POP), op(RETURN)
        ));
    }

    private void patchLexState() {
        String expressionType = type(lex + "$expdesc");
        String oldTryBodyDesc = "(" + expressionType + "II)Z";
        String tryBodyDesc = "(" + expressionType + "II[I)Z";
        patchTryBody(oldTryBodyDesc, tryBodyDesc);
        patchTryStatement(oldTryBodyDesc, tryBodyDesc);

        // These three conditional paths can normally jump straight to a goto label.
        // Across try, compile the branch body instead, so only the taken branch returns a marker.
        patchConditionalJump(findMethod("a", "(" + intPtrType + ")V"), expressionType);
        patchConditionalJump(findMethod("b", "(" + intPtrType + expressionType + ")V"), expressionType);
        patchConditionalJump(findMethod("b", "(" + intPtrType + ")Z"), expressionType);

        addTransferKind();
        patchGotoStatement();
        addGotoRegistration();
        addTryCall();
        addTrySlot();
    }

    private void patchTryBody(String oldDesc, String newDesc) {
        MethodNode original = findMethod("a", oldDesc);
        requirePlainCode(original);
        MethodNode body = method(ACC_PRIVATE, PARSE_TRY_BODY, newDesc);
        body.instructions.add(original.instructions);
        // The accumulator is argument 4; move the existing non-argument locals up a slot.
        int maskSlot = 4;
        for (AbstractInsnNode instruction : body.instructions) {
            if (instruction instanceof VarInsnNode local && local.var >= maskSlot) {
                local.var++;
            }
        }
        MethodInsnNode open = findCall(body, lex, "a", "(" + type(func) + type(block) + ")V");
        int childSlot = local(body, previous(previous(open)), ALOAD);
        body.instructions.insert(open, code(aload(childSlot), integer(1), putField(func, TRY_BODY, "Z")));

        MethodInsnNode close = findCall(body, lex, "d", "()V");
        // mask[0] |= child.tryTransfers; closing the child restores the parent FuncState.
        body.instructions.insertBefore(previous(close), code(
                aload(maskSlot), integer(0), op(DUP2), op(IALOAD),
                aload(childSlot), getField(func, TRANSFERS, "I"), op(IOR), op(IASTORE)
        ));

        // Keep the legacy overload for callers that only parse the body.
        original.instructions.add(code(
                aload(0), aload(1), iload(2), iload(3), integer(1), new IntInsnNode(NEWARRAY, T_INT),
                privateCall(lex, PARSE_TRY_BODY, newDesc), op(IRETURN)
        ));
    }

    private void patchTryStatement(String oldBodyDesc, String bodyDesc) {
        MethodNode statement = findMethod(editor ? "F" : "H", "()V");
        int maskSlot = statement.maxLocals;
        statement.instructions.insert(code(integer(1), new IntInsnNode(NEWARRAY, T_INT), new VarInsnNode(ASTORE, maskSlot)));

        List<MethodInsnNode> clauses = calls(statement, lex, "a", oldBodyDesc);
        require(clauses.size() == 3, statement, "three try/catch/finally body calls");
        for (MethodInsnNode clause : clauses) {
            statement.instructions.insertBefore(clause, aload(maskSlot));
            statement.instructions.set(clause, privateCall(lex, PARSE_TRY_BODY, bodyDesc));
        }

        MethodInsnNode call = findCall(statement, func, "b", "(IIII)I");
        AbstractInsnNode opcode = previous(previous(previous(previous(call))));
        AbstractInsnNode receiver = previous(opcode);
        AbstractInsnNode discard = next(call);
        require(isLiteral(opcode, OP_TCALL) && receiver.getOpcode() == ALOAD && discard.getOpcode() == POP,
                statement, "standalone codeABC(OP_TCALL, A, B, C)");
        statement.instructions.insertBefore(receiver, aload(0));
        statement.instructions.remove(opcode);
        statement.instructions.insertBefore(call, code(aload(maskSlot), integer(0), op(IALOAD)));
        statement.instructions.set(call, privateCall(lex, EMIT_TRY_CALL, "(" + type(func) + "IIII)V"));
        statement.instructions.remove(discard);
    }

    private void patchConditionalJump(MethodNode method, String expressionType) {
        MethodInsnNode goIfFalse = findCall(method, func, "l", "(" + expressionType + ")V");
        AbstractInsnNode optimizedPath = previous(previous(previous(goIfFalse)));
        for (AbstractInsnNode instruction : method.instructions) {
            if (!isLiteral(instruction, TK_CONTINUE)) continue;
            AbstractInsnNode comparison = next(instruction);
            require(comparison instanceof JumpInsnNode && comparison.getOpcode() == IF_ICMPNE,
                    method, "continue dispatch to the normal branch path");
            LabelNode normalPath = ((JumpInsnNode) comparison).label;
            int tokenSlot = local(method, previous(instruction), ILOAD);
            method.instructions.insertBefore(optimizedPath, code(
                    aload(0), iload(tokenSlot), privateCall(lex, TRY_KIND, "(I)I"), new JumpInsnNode(IFNE, normalPath)
            ));
            return;
        }
        throw unexpected(method, "continue token comparison");
    }

    private void addTransferKind() {
        LabelNode notBreak = new LabelNode();
        LabelNode noTransfer = new LabelNode();
        method(ACC_PRIVATE, TRY_KIND, "(I)I").instructions.add(code(
                aload(0), getField(lex, "o", type(func)), virtual(func, CROSSES_TRY, "()Z"),
                new JumpInsnNode(IFEQ, noTransfer),
                iload(1), integer(TK_BREAK), new JumpInsnNode(IF_ICMPNE, notBreak),
                integer(TRY_BREAK), op(IRETURN),
                notBreak, sameFrame(), iload(1), integer(TK_CONTINUE), new JumpInsnNode(IF_ICMPNE, noTransfer),
                integer(TRY_CONTINUE), op(IRETURN),
                noTransfer, sameFrame(), integer(0), op(IRETURN)
        ));
    }

    private void patchGotoStatement() {
        MethodNode statement = findMethod("j", "(I)V");
        requirePlainCode(statement);
        statement.instructions.clear();
        String testNext = editor ? "t" : "u";
        String checkName = editor ? "D" : "F";
        String token = lex + "$Token";
        LabelNode localJump = new LabelNode();
        LabelNode loopKeyword = new LabelNode();
        LabelNode breakKeyword = new LabelNode();
        LabelNode addGoto = new LabelNode();
        statement.instructions.add(code(
                aload(0), aload(0), getField(lex, "m", type(token)), getField(token, "a", "I"),
                privateCall(lex, TRY_KIND, "(I)I"), new VarInsnNode(ISTORE, 2),
                iload(2), new JumpInsnNode(IFEQ, localJump),
                aload(0), virtual(lex, "s", "()V"),
                aload(0), getField(lex, "o", type(func)), op(DUP), iload(1), virtual(func, "k", "(I)V"),
                iload(2), virtual(func, EMIT_RETURN, "(I)V"), op(RETURN),

                localJump, frame(lex, INTEGER, INTEGER),
                aload(0), getField(lex, "k", "I"), new VarInsnNode(ISTORE, 2),
                aload(0), integer(TK_GOTO), virtual(lex, testNext, "(I)Z"), new JumpInsnNode(IFEQ, loopKeyword),
                aload(0), virtual(lex, checkName, "()" + LUA_STRING_TYPE), new VarInsnNode(ASTORE, 3),
                new JumpInsnNode(GOTO, addGoto),
                loopKeyword, sameFrame(),
                aload(0), integer(TK_CONTINUE), virtual(lex, testNext, "(I)Z"), new JumpInsnNode(IFEQ, breakKeyword),
                new LdcInsnNode("continue"), luaStringValueOf(), new VarInsnNode(ASTORE, 3), new JumpInsnNode(GOTO, addGoto),
                breakKeyword, sameFrame(),
                aload(0), virtual(lex, "s", "()V"), new LdcInsnNode("break"), luaStringValueOf(), new VarInsnNode(ASTORE, 3),
                addGoto, frame(lex, INTEGER, INTEGER, LUA_STRING),
                aload(0), aload(3), iload(2), iload(1), privateCall(lex, ADD_GOTO, ADD_GOTO_DESC), op(RETURN)
        ));
    }

    private void addGotoRegistration() {
        // Shared tail of the original gotostat: grow the goto list, add an entry, then resolve it.
        String dyndata = lex + "$Dyndata";
        String labels = "[" + type(lex + "$Labeldesc");
        method(ACC_PRIVATE, ADD_GOTO, ADD_GOTO_DESC).instructions.add(code(
                aload(0), getField(lex, "t", type(dyndata)), new VarInsnNode(ASTORE, 4),
                aload(4), getField(dyndata, "d", "I"), new VarInsnNode(ISTORE, 5),
                aload(4), aload(4), getField(dyndata, "c", labels), iload(5), integer(1), op(IADD),
                staticCall(constants, "a", "(" + labels + "I)" + labels), putField(dyndata, "c", labels),
                aload(4), iload(5), integer(1), op(IADD), putField(dyndata, "d", "I"),
                aload(0), aload(0), aload(4), getField(dyndata, "c", labels), iload(5), aload(1), iload(2), iload(3),
                virtual(lex, "a", "(" + labels + "I" + LUA_STRING_TYPE + "II)I"),
                virtual(lex, "e", "(I)Z"), op(POP), op(RETURN)
        ));
    }

    private void addTryCall() {
        LabelNode emitCall = new LabelNode();
        LabelNode done = new LabelNode();
        method(ACC_PRIVATE, EMIT_TRY_CALL, "(" + type(func) + "IIII)V").instructions.add(code(
                iload(5), new JumpInsnNode(IFEQ, emitCall),
                iload(3), integer(TCALL_TRANSFER), op(IOR), new VarInsnNode(ISTORE, 3),
                emitCall, sameFrame(),
                aload(1), integer(OP_TCALL), iload(2), iload(3), iload(4), virtual(func, "b", "(IIII)I"), op(POP),
                iload(5), new JumpInsnNode(IFEQ, done),
                aload(0), iload(5), integer(TRY_BREAK), new LdcInsnNode("break"), integer(1),
                privateCall(lex, EMIT_SLOT, EMIT_SLOT_DESC),
                aload(0), iload(5), integer(TRY_CONTINUE), new LdcInsnNode("continue"), integer(0),
                privateCall(lex, EMIT_SLOT, EMIT_SLOT_DESC),
                done, sameFrame(), op(RETURN)
        ));
    }

    private void addTrySlot() {
        LabelNode hasTransfer = new LabelNode();
        LabelNode localLoop = new LabelNode();
        // Reserve both slots. For an absent kind, the first JMP skips the second slot;
        // the second falls through. For a present kind, relay or jump to the nearest loop.
        method(ACC_PRIVATE, EMIT_SLOT, EMIT_SLOT_DESC).instructions.add(code(
                iload(1), iload(2), op(IAND), new JumpInsnNode(IFNE, hasTransfer),
                aload(0), getField(lex, "o", type(func)), integer(OP_JMP), integer(0), iload(4),
                virtual(func, "c", "(III)I"), op(POP), op(RETURN),
                hasTransfer, sameFrame(),
                aload(0), getField(lex, "o", type(func)), virtual(func, CROSSES_TRY, "()Z"),
                new JumpInsnNode(IFEQ, localLoop),
                aload(0), getField(lex, "o", type(func)), iload(2), virtual(func, EMIT_RETURN, "(I)V"), op(RETURN),
                localLoop, sameFrame(),
                aload(0), aload(3), luaStringValueOf(), aload(0), getField(lex, "k", "I"),
                aload(0), getField(lex, "o", type(func)), virtual(func, "c", "()I"),
                privateCall(lex, ADD_GOTO, ADD_GOTO_DESC), op(RETURN)
        ));
    }

    private MethodNode method(int access, String name, String descriptor) {
        MethodNode method = new MethodNode(access | ACC_SYNTHETIC, name, descriptor, null, null);
        node.methods.add(method);
        return method;
    }

    private MethodNode findMethod(String name, String descriptor) {
        return node.methods.stream().filter(method -> method.name.equals(name) && method.desc.equals(descriptor))
                .findFirst().orElseThrow(() -> new IllegalStateException("Missing " + node.name + "." + name + descriptor));
    }

    private MethodInsnNode findCall(MethodNode method, String owner, String name, String descriptor) {
        List<MethodInsnNode> matches = calls(method, owner, name, descriptor);
        require(matches.size() == 1, method, "one call to " + owner + "." + name + descriptor);
        return matches.get(0);
    }

    private static List<MethodInsnNode> calls(MethodNode method, String owner, String name, String descriptor) {
        return java.util.Arrays.stream(method.instructions.toArray())
                .filter(instruction -> instruction instanceof MethodInsnNode call
                        && call.owner.equals(owner) && call.name.equals(name) && call.desc.equals(descriptor))
                .map(MethodInsnNode.class::cast).toList();
    }

    private void requirePlainCode(MethodNode method) {
        require(method.tryCatchBlocks.isEmpty() && (method.localVariables == null || method.localVariables.isEmpty()),
                method, "code without local variable tables or exception handlers");
        for (AbstractInsnNode instruction : method.instructions) {
            require(!(instruction instanceof FrameNode), method, "legacy code without explicit frames");
        }
    }

    private int local(MethodNode method, AbstractInsnNode instruction, int opcode) {
        require(instruction instanceof VarInsnNode && instruction.getOpcode() == opcode, method, "local variable load");
        return ((VarInsnNode) instruction).var;
    }

    private void require(boolean condition, MethodNode method, String expected) {
        if (!condition) throw unexpected(method, expected);
    }

    private IllegalStateException unexpected(MethodNode method, String expected) {
        return new IllegalStateException("Unexpected bytecode in " + node.name + "." + method.name + method.desc + ": expected " + expected);
    }

    private static AbstractInsnNode previous(AbstractInsnNode instruction) {
        do instruction = instruction.getPrevious(); while (instruction != null && instruction.getOpcode() < 0);
        return instruction;
    }

    private static AbstractInsnNode next(AbstractInsnNode instruction) {
        do instruction = instruction.getNext(); while (instruction != null && instruction.getOpcode() < 0);
        return instruction;
    }

    private static boolean isLiteral(AbstractInsnNode instruction, int value) {
        return instruction instanceof IntInsnNode literal && literal.operand == value;
    }

    private static String type(String internalName) {
        return "L" + internalName + ";";
    }

    private static InsnList code(AbstractInsnNode... nodes) {
        InsnList code = new InsnList();
        for (AbstractInsnNode instruction : nodes) code.add(instruction);
        return code;
    }

    private static FrameNode frame(Object... locals) {
        return new FrameNode(F_FULL, locals.length, locals, 0, null);
    }

    private static FrameNode sameFrame() {
        return new FrameNode(F_SAME, 0, null, 0, null);
    }

    private static VarInsnNode aload(int local) {
        return new VarInsnNode(ALOAD, local);
    }

    private static VarInsnNode iload(int local) {
        return new VarInsnNode(ILOAD, local);
    }

    private static InsnNode op(int opcode) {
        return new InsnNode(opcode);
    }

    private static AbstractInsnNode integer(int value) {
        return switch (value) {
            case 0 -> op(ICONST_0);
            case 1 -> op(ICONST_1);
            case 2 -> op(ICONST_2);
            default -> new IntInsnNode(value <= Byte.MAX_VALUE ? BIPUSH : SIPUSH, value);
        };
    }

    private static FieldInsnNode getField(String owner, String name, String descriptor) {
        return new FieldInsnNode(GETFIELD, owner, name, descriptor);
    }

    private static FieldInsnNode putField(String owner, String name, String descriptor) {
        return new FieldInsnNode(PUTFIELD, owner, name, descriptor);
    }

    private static MethodInsnNode virtual(String owner, String name, String descriptor) {
        return new MethodInsnNode(INVOKEVIRTUAL, owner, name, descriptor, false);
    }

    private static MethodInsnNode privateCall(String owner, String name, String descriptor) {
        return new MethodInsnNode(INVOKESPECIAL, owner, name, descriptor, false);
    }

    private static MethodInsnNode staticCall(String owner, String name, String descriptor) {
        return new MethodInsnNode(INVOKESTATIC, owner, name, descriptor, false);
    }

    private static MethodInsnNode luaStringValueOf() {
        return staticCall(LUA_STRING, "valueOf", "(Ljava/lang/String;)" + LUA_STRING_TYPE);
    }
}
