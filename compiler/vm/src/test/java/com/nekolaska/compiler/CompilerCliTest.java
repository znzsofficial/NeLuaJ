package com.nekolaska.compiler;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.*;
import static org.junit.Assert.*;

public class CompilerCliTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void chooseTargetAndNeverOverwrite() throws IOException {
        Path root = temp.getRoot().toPath();
        Path source = Files.writeString(root.resolve("example.lua"), "local n=2 n+=1 return n");
        Path output = root.resolve("classes");
        assertThrows(IOException.class, () -> CompilerCli.compile("vm", source, output));
        assertFalse(Files.exists(output));
        var file = CompilerCli.compile("jvm", source, output);
        assertEquals(0xca, Files.readAllBytes(file)[0] & 255);
        assertThrows(FileAlreadyExistsException.class, () -> CompilerCli.compile("jvm", source, output));
        var vm = CompilerCli.compile("vm-local", source, output);
        assertEquals(0x1b, Files.readAllBytes(vm)[0]);
        var direct = CompilerCli.compile("vm-direct", source, root.resolve("direct"));
        assertEquals(0x1b, Files.readAllBytes(direct)[0]);
        assertThrows(FileAlreadyExistsException.class, () -> CompilerCli.compile("vm-direct", source, direct.getParent()));
        assertEquals("local n=2 n+=1 return n", Files.readString(source));
    }

    @Test public void malformedTextAndUnsupportedInputProduceNothing() throws IOException {
        Path root = temp.getRoot().toPath();
        Path source = Files.write(root.resolve("test.lua"), new byte[]{ (byte) 0xff });
        Path output = root.resolve("output");
        assertThrows(IOException.class, () -> CompilerCli.compile("vm", source, output));
        Files.writeString(source, "return 'hello'");
        assertThrows(IOException.class, () -> CompilerCli.compile("jvm", source, output));
        assertThrows(IllegalArgumentException.class, () -> CompilerCli.compile("auto", source, output));
        assertFalse(Files.exists(output));
    }
}
