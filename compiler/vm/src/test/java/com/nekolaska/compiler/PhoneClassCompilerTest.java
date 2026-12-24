package com.nekolaska.compiler;

import org.junit.Test;
import static org.junit.Assert.*;

public class PhoneClassCompilerTest {
    @Test public void desktopAndAndroidEmitIdenticalDynamicClasses() {
        String name = "study/模块.lua";
        String source = "local n=0\nreturn function() n+=1 return n end";
        var phone = PhoneClassCompiler.compile(name, source);
        var desktop = (JvmClassBackend.Compiled) JvmClassBackend.compileDynamic(name, source);
        assertEquals(desktop.binaryName(), phone.binaryName());
        assertEquals(desktop.functionLines(), phone.functionLines());
        assertArrayEquals(desktop.bytecode(), phone.bytecode());
        phone.bytecode()[0] = 0;
        assertArrayEquals(desktop.bytecode(), phone.bytecode());
    }

    @Test public void rejectedInputsKeepTheirOriginalLocation() {
        for (String source : new String[]{"-- module\r\nreturn missing", "-- module\nreturn await('tick')"}) {
            var failure = assertThrows(IllegalArgumentException.class,
                    () -> PhoneClassCompiler.compile("study/sub.lua", source));
            assertTrue(failure.getMessage(), failure.getMessage().contains("study/sub.lua:2:"));
        }
    }
}
