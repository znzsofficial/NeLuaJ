package com.nekolaska.compiler;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Inspect the same frozen program classes delivered to D8, including library bytecode. */
final class JavaBootstrap extends ClassVisitor {
    boolean lambda;
    int unsupportedLine;

    private JavaBootstrap() { super(Opcodes.ASM9); }

    static boolean needsLambda(String descriptor, byte[] bytes) throws java.io.IOException {
        var result = new JavaBootstrap();
        try {
            var reader = new ClassReader(bytes);
            if (!descriptor.equals("L" + reader.getClassName() + ";"))
                throw new java.io.IOException("Java 类与描述符不一致：" + descriptor);
            reader.accept(result, ClassReader.SKIP_FRAMES);
        } catch (RuntimeException | StackOverflowError failure) {
            throw new java.io.IOException("无法读取 Java 调用信息：" + descriptor, failure);
        }
        if (result.unsupportedLine != 0) throw new java.io.IOException(
                "不支持的 Java 动态调用：" + descriptor + " 第 " + result.unsupportedLine + " 行");
        return result.lambda;
    }

    @Override public MethodVisitor visitMethod(int access, String name, String descriptor,
                                                String signature, String[] exceptions) {
        return new MethodVisitor(Opcodes.ASM9) {
            private int line = 1;

            @Override public void visitLineNumber(int number, Label start) { line = Math.max(1, number); }

            @Override public void visitInvokeDynamicInsn(String name, String descriptor, Handle bootstrap, Object... args) {
                if (bootstrap.getTag() == Opcodes.H_INVOKESTATIC
                        && bootstrap.getOwner().equals("java/lang/invoke/LambdaMetafactory")
                        && (bootstrap.getName().equals("metafactory") || bootstrap.getName().equals("altMetafactory"))) {
                    lambda = true;
                } else if (!bootstrap.getOwner().equals("java/lang/invoke/StringConcatFactory") && unsupportedLine == 0) {
                    unsupportedLine = line;
                }
            }
        };
    }
}
