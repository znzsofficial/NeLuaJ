package neluaj.build.runtime;

import java.util.Arrays;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

import static org.objectweb.asm.Opcodes.INVOKESTATIC;
import static org.objectweb.asm.Opcodes.INVOKEVIRTUAL;

/** Adds stream ownership to the two file-loading entry points in the App runtime. */
final class RuntimeGlobalsPatch {
    private static final String GLOBALS = "org/luaj/Globals";
    private static final String STRING = "Ljava/lang/String;";
    private static final String VALUE = "Lorg/luaj/LuaValue;";
    private static final String LOAD_ARGS = "Ljava/io/InputStream;" + STRING + STRING + VALUE;
    private static final String LOAD = "(" + LOAD_ARGS + ")" + VALUE;
    private static final String LOAD_OWNED = "(L" + GLOBALS + ";" + LOAD_ARGS + ")" + VALUE;

    private RuntimeGlobalsPatch() {}

    static void apply(ClassNode node) {
        if (!GLOBALS.equals(node.name)) {
            throw new IllegalArgumentException("Unexpected LuaJ++ Globals class: " + node.name);
        }
        patchLoadfile(node, "(" + STRING + ")" + VALUE);
        patchLoadfile(node, "(" + STRING + VALUE + ")" + VALUE);
    }

    private static void patchLoadfile(ClassNode node, String descriptor) {
        var method = node.methods.stream()
                .filter(candidate -> candidate.name.equals("loadfile") && candidate.desc.equals(descriptor))
                .findFirst().orElseThrow(() -> new IllegalStateException("Missing Globals.loadfile" + descriptor));
        var calls = Arrays.stream(method.instructions.toArray())
                .filter(instruction -> instruction instanceof MethodInsnNode call
                        && call.getOpcode() == INVOKEVIRTUAL && !call.itf && call.owner.equals(GLOBALS)
                        && call.name.equals("load") && call.desc.equals(LOAD))
                .map(MethodInsnNode.class::cast).toList();
        if (calls.size() != 1) {
            throw new IllegalStateException("Expected one Globals.load stream call in Globals.loadfile" + descriptor);
        }

        // The receiver becomes the first argument, leaving the stack and exception handlers intact.
        method.instructions.set(calls.get(0), new MethodInsnNode(
                INVOKESTATIC, "org/luaj/LuaResourceLoader", "loadOwned", LOAD_OWNED, false));
    }
}
