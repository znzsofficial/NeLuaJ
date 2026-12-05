package neluaj.build.runtime;

import java.util.List;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import static org.objectweb.asm.Opcodes.*;

/** The VM half of the LuaJ++ 20261203 try/loop transfer encoding. */
final class RuntimeVmPatch {
    private static final String CLOSURE = "org/luaj/LuaClosure";
    private static final String VALUE = "org/luaj/LuaValue";
    private static final String VALUE_DESC = "L" + VALUE + ";";
    private static final String STACK_DESC = "[" + VALUE_DESC;
    private static final String VARARGS = "Lorg/luaj/Varargs;";
    private static final String BREAK_MARKER = "neluaj$tryBreak";
    private static final String CONTINUE_MARKER = "neluaj$tryContinue";
    private static final String TRY_CALL = "neluaj$tryCall";
    private static final String TRY_CALL_DESC = "(" + STACK_DESC + "III)" + VARARGS;

    private static final int OP_TAILCALL = 30;
    private static final int OP_RETURN = 31;
    private static final int OP_TFOREACH = 52;
    private static final int OP_TCALL = 53;
    private static final int TRY_BREAK = 1;
    private static final int TRY_CONTINUE = 2;
    private static final int POS_B = 23;
    private static final int POS_C = 14;
    private static final int C_MASK = 0x1ff;

    private RuntimeVmPatch() {}

    static void apply(ClassNode node) {
        require(CLOSURE.equals(node.name), "class name");
        MethodNode init = method(node, "<clinit>", "()V");
        require(init.instructions.getLast().getOpcode() == RETURN, "static initializer return");
        MethodNode vm = method(node, "a", "(" + STACK_DESC + VARARGS + ")" + VARARGS);
        TableSwitchInsnNode dispatch = null;
        for (AbstractInsnNode instruction : vm.instructions) {
            if (instruction instanceof TableSwitchInsnNode table && table.min == 0 && table.max == 60) {
                require(dispatch == null, "unique opcode dispatch");
                dispatch = table;
            }
        }
        require(dispatch != null, "opcode dispatch");

        LabelNode oldTry = dispatch.labels.get(OP_TCALL);
        LabelNode oldReturn = dispatch.labels.get(OP_RETURN);
        int word = instructionWord(oldTry);
        require(instructionWord(oldReturn) == word, "instruction word");

        // Use the VM's own error handlers and defer/upvalue/debug cleanup.
        MethodInsnNode buildReturn = findValueCall(oldReturn, dispatch.labels.get(OP_TAILCALL),
                "varargsOf", "(" + STACK_DESC + "II)" + VARARGS);
        AbstractInsnNode returnStore = nextCode(buildReturn);
        int buildReturnIndex = vm.instructions.indexOf(buildReturn);
        List<TryCatchBlockNode> outerHandlers = vm.tryCatchBlocks.stream()
                .filter(block -> vm.instructions.indexOf(block.start) < buildReturnIndex
                        && buildReturnIndex < vm.instructions.indexOf(block.end))
                .toList();
        require(!outerHandlers.isEmpty() && "org/luaj/LuaError".equals(outerHandlers.get(0).type),
                "VM exception handlers");

        LabelNode returnValue = new LabelNode();
        dispatch.labels.set(OP_RETURN, patchReturn(vm, oldReturn, word, returnStore, returnValue));
        dispatch.labels.set(OP_TCALL, patchTry(vm, oldTry, dispatch.labels.get(OP_TFOREACH),
                word, returnValue, outerHandlers));

        addMarker(node, init, BREAK_MARKER);
        addMarker(node, init, CONTINUE_MARKER);
        node.methods.add(tryCall());
    }

    private static LabelNode patchReturn(MethodNode vm, LabelNode oldReturn, int word,
                                        AbstractInsnNode returnStore, LabelNode returnValue) {
        int resultLocal = local(returnStore, ASTORE);
        LabelNode cleanup = new LabelNode();
        vm.instructions.insertBefore(nextCode(returnStore), cleanup);

        LabelNode entry = new LabelNode();
        LabelNode breakReturn = new LabelNode();
        LabelNode continueReturn = new LabelNode();
        InsnList code = new InsnList();
        code.add(entry);
        loadOperand(code, word, POS_C, C_MASK);
        code.add(new TableSwitchInsnNode(TRY_BREAK, TRY_CONTINUE, oldReturn, breakReturn, continueReturn));
        code.add(breakReturn);
        code.add(marker(BREAK_MARKER));
        code.add(new JumpInsnNode(GOTO, returnValue));
        code.add(continueReturn);
        code.add(marker(CONTINUE_MARKER));
        code.add(returnValue);
        code.add(new VarInsnNode(ASTORE, resultLocal));
        code.add(new JumpInsnNode(GOTO, cleanup));
        vm.instructions.insertBefore(oldReturn, code);
        return entry;
    }

    private static LabelNode patchTry(MethodNode vm, LabelNode oldTry, LabelNode nextCase, int word,
                                      LabelNode returnValue, List<TryCatchBlockNode> outerHandlers) {
        // These locals differ between the pinned Android and JSE JARs. Read them from
        // the original stack[A].invoke() and the guard for the empty try result.
        MethodInsnNode invokeTry = findValueCall(oldTry, nextCase, "invoke", "()" + VARARGS);
        AbstractInsnNode arrayLoad = previousCode(invokeTry);
        require(arrayLoad.getOpcode() == AALOAD, "TCALL closure load");
        AbstractInsnNode registerLoad = previousCode(arrayLoad);
        int tryRegister = local(registerLoad, ILOAD);
        AbstractInsnNode stackLoad = previousCode(registerLoad);
        int stack = local(stackLoad, ALOAD);
        int finallyRegister = local(previousCode(stackLoad), ISTORE);
        AbstractInsnNode storedResult = nextCode(invokeTry);
        AbstractInsnNode loadedResult = nextCode(storedResult);
        require(local(storedResult, ASTORE) == local(loadedResult, ALOAD), "TCALL result local");
        AbstractInsnNode jump = nextCode(loadedResult);
        require(jump.getOpcode() == IFNULL, "TCALL empty-result branch");
        LabelNode noTryResult = ((JumpInsnNode) jump).label;
        AbstractInsnNode finallyGuard = nextCode(noTryResult);
        if (finallyGuard.getOpcode() == ALOAD) {
            // The JSE form restores open varargs ahead of the common fallthrough.
            local(nextCode(finallyGuard), ASTORE);
            finallyGuard = nextCode(nextCode(finallyGuard));
        }
        require(local(finallyGuard, ILOAD) == finallyRegister && nextCode(finallyGuard).getOpcode() == IFLE,
                "TCALL finally guard");

        LabelNode entry = new LabelNode();
        LabelNode invokeStart = new LabelNode();
        LabelNode invokeEnd = new LabelNode();
        LabelNode skipOne = new LabelNode();
        LabelNode advance = new LabelNode();
        InsnList code = new InsnList();
        code.add(entry);
        code.add(new VarInsnNode(ILOAD, word));
        code.add(new JumpInsnNode(IFGE, oldTry)); // The transfer flag is bit 8 of B (the sign bit).

        // Copy the PC snapshots used by the outer error handlers when forming a RETURN value.
        AbstractInsnNode snapshot = outerHandlers.get(0).start;
        int pc = local(previousCode(previousCode(snapshot)), ILOAD);
        for (int i = 0; i < 3; i++) {
            AbstractInsnNode storePc = previousCode(snapshot);
            snapshot = previousCode(storePc);
            require(local(snapshot, ILOAD) == pc, "VM error PC snapshot");
            code.add(new VarInsnNode(ILOAD, pc));
            code.add(new VarInsnNode(ISTORE, local(storePc, ISTORE)));
        }
        code.add(invokeStart);
        code.add(new VarInsnNode(ALOAD, stack));
        code.add(new VarInsnNode(ILOAD, tryRegister));
        loadOperand(code, word, POS_B, 0xff); // Strip the flag from B before indexing the stack.
        loadOperand(code, word, POS_C, C_MASK);
        code.add(new MethodInsnNode(INVOKESTATIC, CLOSURE, TRY_CALL, TRY_CALL_DESC, false));
        code.add(invokeEnd);
        code.add(new InsnNode(DUP));
        code.add(marker(BREAK_MARKER));
        code.add(new JumpInsnNode(IF_ACMPEQ, advance));
        code.add(new InsnNode(DUP));
        code.add(marker(CONTINUE_MARKER));
        code.add(new JumpInsnNode(IF_ACMPEQ, skipOne));
        code.add(new InsnNode(DUP));
        code.add(none());
        code.add(new JumpInsnNode(IF_ACMPNE, returnValue));

        // The existing advance executes the first JMP for break. Skip that JMP for
        // continue, or skip both for normal completion. Finally has already run.
        code.add(new IincInsnNode(pc, 1));
        code.add(skipOne);
        code.add(new IincInsnNode(pc, 1));
        code.add(advance);
        code.add(new InsnNode(POP));
        code.add(new InsnNode(ICONST_0));
        code.add(new VarInsnNode(ISTORE, finallyRegister));
        code.add(new JumpInsnNode(GOTO, noTryResult));
        vm.instructions.insertBefore(oldTry, code);
        for (TryCatchBlockNode handler : outerHandlers) {
            vm.tryCatchBlocks.add(new TryCatchBlockNode(invokeStart, invokeEnd, handler.handler, handler.type));
        }
        return entry;
    }

    private static MethodNode tryCall() {
        MethodNode method = new MethodNode(ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC,
                TRY_CALL, TRY_CALL_DESC, null, null);
        InsnList code = method.instructions;
        int stack = 0;
        int tryRegister = 1;
        int catchRegister = 2;
        int finallyRegister = 3;
        int result = 4;
        int pendingFailure = 5;
        int caughtException = 6;

        LabelNode tryStart = new LabelNode();
        LabelNode tryEnd = new LabelNode();
        LabelNode catchException = new LabelNode();
        LabelNode catchEnd = new LabelNode();
        LabelNode catchFailure = new LabelNode();
        LabelNode runFinally = new LabelNode();
        LabelNode discardFinallyResult = new LabelNode();
        LabelNode keepEarlierOutcome = new LabelNode();
        LabelNode loadResult = new LabelNode();
        LabelNode returnResult = new LabelNode();

        code.add(new InsnNode(ACONST_NULL));
        code.add(new VarInsnNode(ASTORE, result));
        code.add(new InsnNode(ACONST_NULL));
        code.add(new VarInsnNode(ASTORE, pendingFailure));
        code.add(tryStart);
        loadClosure(code, stack, tryRegister);
        code.add(new MethodInsnNode(INVOKEVIRTUAL, VALUE, "invoke", "()" + VARARGS, false));
        code.add(new VarInsnNode(ASTORE, result));
        code.add(tryEnd);
        code.add(new JumpInsnNode(GOTO, runFinally));

        code.add(catchException);
        code.add(new VarInsnNode(ASTORE, caughtException));
        code.add(new VarInsnNode(ILOAD, catchRegister));
        code.add(new JumpInsnNode(IFLE, runFinally));
        loadClosure(code, stack, catchRegister);
        code.add(new VarInsnNode(ALOAD, caughtException));
        code.add(new MethodInsnNode(INVOKEVIRTUAL, "java/lang/Exception", "getMessage", "()Ljava/lang/String;", false));
        code.add(new MethodInsnNode(INVOKESTATIC, "org/luaj/lib/jse/CoerceJavaToLua", "coerce",
                "(Ljava/lang/Object;)" + VALUE_DESC, false));
        code.add(new MethodInsnNode(INVOKEVIRTUAL, VALUE, "invoke", "(" + VARARGS + ")" + VARARGS, false));
        code.add(new VarInsnNode(ASTORE, result));
        code.add(catchEnd);
        code.add(new JumpInsnNode(GOTO, runFinally));

        code.add(catchFailure);
        code.add(new VarInsnNode(ASTORE, pendingFailure));
        code.add(runFinally);
        code.add(new VarInsnNode(ILOAD, finallyRegister));
        code.add(new JumpInsnNode(IFLE, keepEarlierOutcome));
        loadClosure(code, stack, finallyRegister);
        code.add(new MethodInsnNode(INVOKEVIRTUAL, VALUE, "invoke", "()" + VARARGS, false));
        code.add(new InsnNode(DUP));
        code.add(new JumpInsnNode(IFNULL, discardFinallyResult));
        code.add(new InsnNode(DUP));
        code.add(none());
        code.add(new JumpInsnNode(IF_ACMPEQ, discardFinallyResult));
        code.add(new InsnNode(ARETURN)); // Finally's return or transfer takes precedence.
        code.add(discardFinallyResult);
        code.add(new InsnNode(POP));

        code.add(keepEarlierOutcome);
        code.add(new VarInsnNode(ALOAD, pendingFailure));
        code.add(new JumpInsnNode(IFNULL, loadResult));
        code.add(new VarInsnNode(ALOAD, pendingFailure));
        code.add(new InsnNode(ATHROW));
        code.add(loadResult);
        code.add(new VarInsnNode(ALOAD, result));
        code.add(new InsnNode(DUP));
        code.add(new JumpInsnNode(IFNONNULL, returnResult));
        code.add(new InsnNode(POP));
        code.add(none());
        code.add(returnResult);
        code.add(new InsnNode(ARETURN));

        method.tryCatchBlocks.add(new TryCatchBlockNode(tryStart, tryEnd, catchException, "java/lang/Exception"));
        method.tryCatchBlocks.add(new TryCatchBlockNode(tryStart, catchEnd, catchFailure, null));
        return method;
    }

    private static void addMarker(ClassNode node, MethodNode init, String name) {
        node.fields.add(new FieldNode(ACC_PRIVATE | ACC_STATIC | ACC_FINAL | ACC_SYNTHETIC,
                name, VALUE_DESC, null, null));
        String userdata = "org/luaj/LuaUserdata";
        InsnList code = new InsnList();
        code.add(new TypeInsnNode(NEW, userdata));
        code.add(new InsnNode(DUP));
        code.add(new TypeInsnNode(NEW, "java/lang/Object"));
        code.add(new InsnNode(DUP));
        code.add(new MethodInsnNode(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false));
        code.add(new MethodInsnNode(INVOKESPECIAL, userdata, "<init>", "(Ljava/lang/Object;)V", false));
        code.add(new FieldInsnNode(PUTSTATIC, CLOSURE, name, VALUE_DESC));
        init.instructions.insertBefore(init.instructions.getLast(), code);
    }

    private static FieldInsnNode marker(String name) {
        return new FieldInsnNode(GETSTATIC, CLOSURE, name, VALUE_DESC);
    }

    private static FieldInsnNode none() {
        return new FieldInsnNode(GETSTATIC, VALUE, "NONE", VALUE_DESC);
    }

    private static void loadOperand(InsnList code, int word, int position, int mask) {
        code.add(new VarInsnNode(ILOAD, word));
        code.add(new IntInsnNode(BIPUSH, position));
        code.add(new InsnNode(IUSHR));
        code.add(new IntInsnNode(SIPUSH, mask));
        code.add(new InsnNode(IAND));
    }

    private static void loadClosure(InsnList code, int stack, int register) {
        code.add(new VarInsnNode(ALOAD, stack));
        code.add(new VarInsnNode(ILOAD, register));
        code.add(new InsnNode(AALOAD));
    }

    private static MethodNode method(ClassNode node, String name, String desc) {
        return node.methods.stream().filter(method -> name.equals(method.name) && desc.equals(method.desc))
                .findFirst().orElseThrow(() -> new IllegalStateException("Missing LuaClosure." + name + desc));
    }

    private static int instructionWord(LabelNode entry) {
        AbstractInsnNode load = nextCode(entry);
        require(nextCode(load) instanceof IntInsnNode shift && shift.getOpcode() == BIPUSH && shift.operand == POS_B,
                "opcode's B operand load");
        return local(load, ILOAD);
    }

    private static MethodInsnNode findValueCall(LabelNode start, LabelNode end, String name, String desc) {
        for (AbstractInsnNode instruction = start; instruction != end && instruction != null;
             instruction = instruction.getNext()) {
            if (instruction instanceof MethodInsnNode call && VALUE.equals(call.owner)
                    && name.equals(call.name) && desc.equals(call.desc)) {
                return call;
            }
        }
        throw new IllegalStateException("Missing LuaClosure VM opcode anchor LuaValue." + name + desc);
    }

    private static int local(AbstractInsnNode instruction, int opcode) {
        require(instruction instanceof VarInsnNode && instruction.getOpcode() == opcode, "VM local load/store");
        return ((VarInsnNode) instruction).var;
    }

    private static AbstractInsnNode nextCode(AbstractInsnNode instruction) {
        do {
            instruction = instruction.getNext();
        } while (instruction != null && instruction.getOpcode() < 0);
        return instruction;
    }

    private static AbstractInsnNode previousCode(AbstractInsnNode instruction) {
        do {
            instruction = instruction.getPrevious();
        } while (instruction != null && instruction.getOpcode() < 0);
        return instruction;
    }

    private static void require(boolean condition, String anchor) {
        if (!condition) throw new IllegalStateException("Unexpected LuaClosure baseline: " + anchor);
    }
}
