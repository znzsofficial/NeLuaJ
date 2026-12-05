package neluaj.build.runtime;

import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import static org.objectweb.asm.Opcodes.*;

/** Preserves the pinned App runtime's ordinary LuaTable copy path. */
final class RuntimeTablePatch {
    private static final String TABLE = "org/luaj/LuaTable";
    private static final String TABLE_DESC = "L" + TABLE + ";";
    private static final String COPY_ARGS = "II" + TABLE_DESC + "I";

    private RuntimeTablePatch() {}

    static void apply(ClassNode node) {
        if (!TABLE.equals(node.name)) throw new IllegalStateException("Expected " + TABLE);
        String descriptor = "(" + COPY_ARGS + ")" + TABLE_DESC;
        var copy = node.methods.stream()
                .filter(method -> method.name.equals("copy") && method.desc.equals(descriptor))
                .findFirst().orElseThrow(() -> new IllegalStateException("Missing LuaTable.copy" + descriptor));

        AbstractInsnNode writeStart = null;
        for (AbstractInsnNode instruction : copy.instructions) {
            if (instruction instanceof MethodInsnNode call && call.getOpcode() == INVOKEVIRTUAL
                    && call.owner.equals(TABLE) && call.name.equals("length") && call.desc.equals("()I")) {
                writeStart = call.getPrevious();
                break;
            }
        }
        if (!(writeStart instanceof VarInsnNode loadTarget) || loadTarget.getOpcode() != ALOAD || loadTarget.var != 3
                || !(loadTarget.getPrevious() instanceof LabelNode writeEntry)
                || writeEntry.getPrevious().getOpcode() != ARETURN) {
            throw new IllegalStateException("Unexpected LuaTable.copy bytecode");
        }

        // After the empty-range return, locals 2 and 5 hold the clamped endpoints.
        InsnList code = new InsnList();
        LabelNode originalPath = new LabelNode();
        code.add(new VarInsnNode(ALOAD, 0));
        code.add(new VarInsnNode(ILOAD, 2));
        code.add(new VarInsnNode(ILOAD, 5));
        code.add(new VarInsnNode(ALOAD, 3));
        code.add(new VarInsnNode(ILOAD, 4));
        code.add(new MethodInsnNode(INVOKESTATIC, "org/luaj/LuaTableRangeCopy", "copyIfNeeded",
                "(" + TABLE_DESC + COPY_ARGS + ")Z", false));
        code.add(new JumpInsnNode(IFEQ, originalPath));
        code.add(new VarInsnNode(ALOAD, 3));
        code.add(new InsnNode(ARETURN));
        code.add(originalPath);
        copy.instructions.insertBefore(writeStart, code);
    }
}
