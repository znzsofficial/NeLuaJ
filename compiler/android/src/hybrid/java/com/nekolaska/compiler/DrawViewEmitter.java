package com.nekolaska.compiler;

import com.nekolaska.rules.DrawViewContract;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;

import java.io.IOException;

import static org.objectweb.asm.Opcodes.*;

final class DrawViewEmitter {
    private static final String CALLBACK_DESC = "L" + DrawViewContract.FRAME + ";";

    private DrawViewEmitter() {}

    static byte[] emit(String binaryName) throws IOException {
        String owner = binaryName.replace('.', '/');
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        writer.visit(V1_8, ACC_PUBLIC | ACC_FINAL | ACC_SUPER, owner, null,
                DrawViewContract.PARENT, null);
        writer.visitField(ACC_PRIVATE | ACC_FINAL, "callback", CALLBACK_DESC, null, null).visitEnd();

        MethodVisitor ctor = writer.visitMethod(ACC_PUBLIC, "<init>", DrawViewContract.CTOR, null, null);
        ctor.visitCode();
        ctor.visitVarInsn(ALOAD, 0);
        ctor.visitVarInsn(ALOAD, 1);
        ctor.visitMethodInsn(INVOKESPECIAL, DrawViewContract.PARENT, "<init>",
                DrawViewContract.SUPER_CTOR, false);
        ctor.visitVarInsn(ALOAD, 0);
        ctor.visitTypeInsn(NEW, DrawViewContract.FRAME);
        ctor.visitInsn(DUP);
        ctor.visitVarInsn(ALOAD, 2);
        ctor.visitMethodInsn(INVOKESPECIAL, DrawViewContract.FRAME, "<init>",
                "(" + DrawViewContract.PAINTER + ")V", false);
        ctor.visitFieldInsn(PUTFIELD, owner, "callback", CALLBACK_DESC);
        ctor.visitInsn(RETURN);
        ctor.visitMaxs(0, 0);
        ctor.visitEnd();

        MethodVisitor draw = writer.visitMethod(ACC_PROTECTED, DrawViewContract.METHOD,
                DrawViewContract.DRAW, null, null);
        draw.visitCode();
        draw.visitVarInsn(ALOAD, 0);
        draw.visitVarInsn(ALOAD, 1);
        draw.visitMethodInsn(INVOKESPECIAL, DrawViewContract.PARENT, DrawViewContract.METHOD,
                DrawViewContract.DRAW, false);
        draw.visitVarInsn(ALOAD, 0);
        draw.visitFieldInsn(GETFIELD, owner, "callback", CALLBACK_DESC);
        draw.visitVarInsn(ASTORE, 2);
        Label done = new Label();
        draw.visitVarInsn(ALOAD, 2);
        draw.visitJumpInsn(IFNULL, done);
        draw.visitVarInsn(ALOAD, 2);
        draw.visitVarInsn(ALOAD, 0);
        draw.visitVarInsn(ALOAD, 1);
        draw.visitMethodInsn(INVOKEVIRTUAL, DrawViewContract.FRAME, "draw", DrawViewContract.DISPATCH, false);
        draw.visitLabel(done);
        draw.visitInsn(RETURN);
        draw.visitMaxs(0, 0);
        draw.visitEnd();

        writer.visitEnd();
        return writer.toByteArray();
    }
}
