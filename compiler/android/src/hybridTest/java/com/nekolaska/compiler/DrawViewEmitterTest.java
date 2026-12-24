package com.nekolaska.compiler;

import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;
import static org.objectweb.asm.Opcodes.*;

public class DrawViewEmitterTest {
    @Test public void exactParentCallsPrecedeFrameConstructionAndDispatch() throws Exception {
        var reader = new ClassReader(DrawViewEmitter.emit("demo.MeterView"));
        assertEquals("demo/MeterView", reader.getClassName());
        assertEquals("android/view/View", reader.getSuperName());
        assertEquals(ACC_PUBLIC | ACC_FINAL | ACC_SUPER, reader.getAccess());
        var calls = new ArrayList<String>();
        reader.accept(new ClassVisitor(ASM9) {
            @Override public MethodVisitor visitMethod(int access, String name, String descriptor,
                                                       String signature, String[] exceptions) {
                calls.add(access + " " + name + descriptor);
                return new MethodVisitor(ASM9) {
                    @Override public void visitMethodInsn(int opcode, String owner, String method,
                                                          String desc, boolean isInterface) {
                        calls.add(opcode + " " + owner + "." + method + desc);
                    }
                };
            }
        }, 0);
        assertEquals(List.of(
                ACC_PUBLIC + " <init>(Landroid/content/Context;Lcom/nekolaska/ui/ViewFrame$Painter;)V",
                INVOKESPECIAL + " android/view/View.<init>(Landroid/content/Context;)V",
                INVOKESPECIAL + " com/nekolaska/ui/ViewFrame.<init>(Lcom/nekolaska/ui/ViewFrame$Painter;)V",
                ACC_PROTECTED + " onDraw(Landroid/graphics/Canvas;)V",
                INVOKESPECIAL + " android/view/View.onDraw(Landroid/graphics/Canvas;)V",
                INVOKEVIRTUAL + " com/nekolaska/ui/ViewFrame.draw(Landroid/view/View;Landroid/graphics/Canvas;)V"), calls);
    }
}
