package com.nekolaska.home

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MavenResolverTest {
    private val repo = mutableMapOf<String, ByteArray>()
    private val requested = mutableListOf<String>()
    private val resolver = MavenResolver({ path, limit ->
        requested.add(path)
        assertTrue(limit > 0)
        repo[path] ?: throw AssertionError("unexpected request $path")
    })

    private fun zip(name: String, text: String): ByteArray {
        val sink = ByteArrayOutputStream()
        ZipOutputStream(sink).use {
            it.putNextEntry(ZipEntry(name))
            it.write(text.toByteArray())
        }
        return sink.toByteArray()
    }

    private fun gav(a: String, v: String? = "1") =
        "<groupId>org.demo</groupId><artifactId>$a</artifactId>" + (v?.let { "<version>$it</version>" } ?: "")

    private fun dep(a: String, extra: String = "", v: String? = "1") =
        "<dependency>${gav(a, v)}$extra</dependency>"

    private fun publish(a: String, dependencies: String = "", extra: String = "", pkg: String = "jar") {
        val base = "org/demo/$a/1/$a-1"
        repo["$base.pom"] = """<project xmlns="http://maven.apache.org/POM/4.0.0">
            <modelVersion>4.0.0</modelVersion>${gav(a)}<packaging>$pkg</packaging>$extra
            <dependencies>$dependencies</dependencies></project>""".toByteArray()
        if (pkg == "jar") repo["$base.jar"] = zip("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\n\r\n")
        if (pkg == "aar") repo["$base.aar"] = zip("AndroidManifest.xml", """<manifest package="org.demo.$a"/>""")
    }

    @Test fun scopesExclusionsAndDeduplicationArePathSensitive() {
        publish("root", dep("middle", "<exclusions><exclusion>${gav("leaf", null)}</exclusion></exclusions>") +
            dep("test", "<scope>test</scope>") + dep("optional", "<optional>true</optional>") +
            dep("provided", "<scope>provided</scope>"))
        publish("middle", dep("leaf", "<scope>runtime</scope>", "[1]"))
        publish("leaf", pkg = "aar")
        assertEquals(2, resolver.resolve(listOf("org.demo:root:1")).files.size)
        requested.clear()
        val plan = resolver.resolve(listOf("org.demo:root:1", "org.demo:middle:1", "org.demo:root:1"))
        assertEquals(listOf("libs/root-1.jar", "libs/middle-1.jar", "libs/leaf-1.aar"), plan.files.keys.toList())
        assertEquals(6, requested.distinct().size)
        assertEquals(6, requested.size)
        for (item in plan.artifacts) {
            assertSame(repo[item.repositoryPath], plan.files[item.path])
            assertTrue(item.sha256.matches(Regex("[0-9a-f]{64}")))
        }
    }

    @Test fun parentPropertiesAndImportedBomNeverSelectRepositoriesOrPlugins() {
        publish("parent", extra = "<properties><bom.version>1</bom.version></properties>", pkg = "pom")
        publish("bom", extra = "<dependencyManagement><dependencies>${dep("api")}</dependencies></dependencyManagement>", pkg = "pom")
        publish("api")
        publish("root", dep("api", v = null), """<parent>${gav("parent")}<relativePath>../other</relativePath></parent>
            <repositories><repository><url>file:/untrusted</url></repository></repositories>
            <build><plugins><plugin>${gav("unused")}</plugin></plugins></build>
            <dependencyManagement><dependencies>
            ${dep("bom", "<type>pom</type><scope>import</scope>", "${'$'}{bom.version}")}
            </dependencies></dependencyManagement>""")
        val plan = resolver.resolve(listOf("org.demo:root:1"))
        assertEquals(listOf("org.demo:root:1", "org.demo:api:1"), plan.artifacts.map { it.coordinate })
    }

    @Test fun testClassifierDoesNotEraseTheRuntimeDependencyOrPoisonItsManagedVersion() {
        val tests = "<classifier>tests</classifier>"
        publish("api")
        publish("root", dep("api", v = null) + dep("api", "$tests<scope>test</scope>"),
            "<dependencyManagement><dependencies>" + dep("api", tests, "2") + dep("api") +
                "</dependencies></dependencyManagement>")
        val plan = resolver.resolve(listOf("org.demo:root:1"))
        assertEquals(listOf("org.demo:root:1", "org.demo:api:1"), plan.artifacts.map { it.coordinate })
        publish("root", dep("api", tests))
        assertThrows(IllegalArgumentException::class.java) { resolver.resolve(listOf("org.demo:root:1")) }
    }

    @Test fun rejectsCyclesAndVersionConflictsBeforeDownloadingBinaries() {
        publish("root", dep("api"))
        for (version in listOf("1", "2")) {
            publish("api", dep("root", v = version))
            assertThrows(IllegalArgumentException::class.java) { resolver.resolve(listOf("org.demo:root:1")) }
        }
        assertTrue(requested.all { it.endsWith(".pom") })
    }

    @Test fun refusesUnsafeMetadataAndInvalidBinary() {
        for (coordinate in listOf("org.demo:root:1+", "g:a:LATEST", "g:a:1-SNAPSHOT", "a:b:[1,2)", "a:../x:1", "a:b:1:all"))
            assertThrows(IllegalArgumentException::class.java) { resolver.resolve(listOf(coordinate)) }
        assertTrue(requested.isEmpty())
        val path = "org/demo/root/1/root-1.pom"
        publish("root")
        val original = repo.getValue(path)
        for (bad in listOf(ByteArray(256 * 1024 + 1), "<!DOCTYPE project SYSTEM 'file:/never'>".toByteArray() + original,
            String(original).replace("root", "forged").toByteArray())) {
            repo[path] = bad
            assertThrows(IllegalArgumentException::class.java) { resolver.resolve(listOf("org.demo:root:1")) }
        }
        repo[path] = original
        repo["org/demo/root/1/root-1.jar"] = zip("unsafe.dex", "x")
        assertThrows(IOException::class.java) { resolver.resolve(listOf("org.demo:root:1")) }
    }

    @Test fun cancellationAfterTransportStopsBeforeParsing() {
        var stopped = false
        val loader = MavenResolver({ _, _ -> stopped = true; byteArrayOf(0) }, { stopped })
        assertThrows(CancellationException::class.java) { loader.resolve(listOf("org.demo:root:1")) }
    }
}
