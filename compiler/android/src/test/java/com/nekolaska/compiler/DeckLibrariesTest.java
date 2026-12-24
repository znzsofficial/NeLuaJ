package com.nekolaska.compiler;

import com.nekolaska.config.ProjectLibraries;
import com.nekolaska.config.ProjectClasses;
import com.nekolaska.config.ModuleSelection;
import com.nekolaska.language.RunDiagnostic;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.Assert.*;
import static org.junit.Assume.*;

/** Optional real-library check. Only inspect bytecode; never put user libraries on the test classpath. */
public class DeckLibrariesTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void compileDeckAgainstRealArchivesAndDiagnoseMissingInputs() throws Exception {
        String location = System.getProperty("neluaDeckLibs");
        assumeNotNull(location);
        assumeTrue(PhoneBuild.hasD8());
        var archives = new TreeMap<String, byte[]>();
        for (String file : Set.of("commons-csv-1.10.0.jar", "circleimageview-3.1.0.aar")) {
            archives.put("libs/" + file, Files.readAllBytes(Path.of(location, file)));
        }
        var deps = new TreeMap<>(ProjectLibraries.read(archives, () -> false).classes());
        deps.putAll(ResourceClasses.generate(Set.of("org.example.luaflip"), Map.of("raw", Map.of("cards", 0x7f010001)), Map.of()));
        var sample = Path.of("../../samples/lua-cards/mixed");
        var sources = Map.of("java/cards/Deck.java", Files.readAllBytes(sample.resolve("deck/java/cards/Deck.java")),
                "java/cards/Card.java", Files.readAllBytes(sample.resolve("phone/java/cards/Card.java")),
                "java/cards/Flip.java", Files.readAllBytes(sample.resolve("variants/reference/Flip.java")));
        var classes = new TreeMap<>(ProjectJavaCompiler.compile(sources, deps, () -> false));
        assertEquals(Set.of("Lcards/Card;", "Lcards/Deck;", "Lcards/Flip;"), classes.keySet());
        deps.forEach((name, bytes) -> classes.put("L" + name.replace('.', '/') + ";", bytes));
        var lua = Map.of("main.lua", Files.readAllBytes(sample.resolve("deck/main.lua")));
        var mixed = MixedPack.compile(lua, java.util.List.of(), () -> false, null, false, stop -> classes, null);
        var inventory = ProjectClasses.read(new java.io.ByteArrayInputStream(ProjectClasses.encode(mixed.projectDescriptors())));
        var owners = new java.util.TreeSet<String>();
        for (String name : inventory) {
            String owner = ProjectClasses.lambdaOwner(name);
            if (owner != null) owners.add(owner);
        }
        assertEquals(Set.of("cards.Flip", "cards.Deck", "org.apache.commons.csv.CSVFormat$Builder",
                "org.apache.commons.csv.CSVFormat", "org.apache.commons.csv.CSVPrinter", "org.apache.commons.csv.CSVRecord"), owners);
        String jar = "libs/commons-csv-1.10.0.jar";
        var onlyJar = PhoneBuild.compile(temp.getRoot(), Map.of(jar, archives.get(jar), "main.lua",
                "return 1".getBytes(java.nio.charset.StandardCharsets.UTF_8)), ModuleSelection.VM, true, () -> false);
        var names = ProjectClasses.read(new java.io.ByteArrayInputStream(onlyJar.assets().get("assets/nelua.classes")));
        assertTrue(names.stream().anyMatch(n -> "org.apache.commons.csv.CSVFormat$Builder".equals(ProjectClasses.lambdaOwner(n))));
        assertFalse(names.stream().anyMatch(n -> n.startsWith("cards.")));
        for (String missing : Set.of("org.apache.commons.csv.", "de.hdodenhof.circleimageview.", "org.example.luaflip.R")) {
            var incomplete = new TreeMap<>(deps);
            assertTrue(incomplete.keySet().removeIf(name -> name.startsWith(missing)));
            var error = assertThrows(IOException.class, () -> ProjectJavaCompiler.compile(sources, incomplete, () -> false));
            var diagnostic = RunDiagnostic.from(error);
            assertEquals(error.getMessage(), "java/cards/Deck.java", diagnostic.module());
            assertTrue(error.getMessage(), diagnostic.line() > 1 && diagnostic.column() > 1);
        }
    }
}
