// Exercise an allowed package without adding a test-only exception to the host allowlist.
package org.json.catalogtest

import com.nekolaska.editor.JavaCatalog
import com.nekolaska.editor.JavaCatalog.Member
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private object Watch {
    var touched = false
}

class JavaCatalogTest {
    private val catalog = JavaCatalog()

    class Probe(vararg values: Int) {
        init { Watch.touched = true }
        @JvmField val data = values
        fun instance() { Watch.touched = true }
        private fun hidden() = Unit

        companion object {
            init { Watch.touched = true }
            @JvmField val value = 42
            @JvmStatic fun factory() { Watch.touched = true }
        }
    }

    @Test fun publicMetadataNeverInitializesOrExecutesInspectedCode() {
        val name = Probe::class.java.name
        val statics = catalog.members(name, true)
        val instances = catalog.members(name, false)
        assertTrue(Member("value", "int", null) in statics)
        assertTrue(Member("factory", "void", emptyList()) in statics)
        assertTrue(Member("data", "[I", null) in instances)
        assertTrue(Member("instance", "void", emptyList()) in instances)
        assertFalse(instances.any { it.name in listOf("value", "factory", "hidden") })
        assertFalse(statics.any { it.name in listOf("data", "instance", "hidden") })
        assertEquals(listOf(Member("Probe", name, listOf("[I"), true)), catalog.constructors(name))
        assertFalse(Watch.touched)
    }

    @Test fun overloadsArraysAndVarargsKeepBinaryNamesInStableOrder() {
        val methods = catalog.members("java.lang.String", false)
        assertEquals(listOf(listOf("int"), listOf("int", "int")),
            methods.filter { it.name == "substring" }.map { it.parameters })
        assertEquals(methods.map { it.name }.sorted(), methods.map { it.name })
        assertEquals(methods, JavaCatalog().members("java.lang.String", false))
        assertTrue(Member("format", "java.lang.String", listOf("java.lang.String",
            "[Ljava.lang.Object;"), true) in catalog.members("java.lang.String", true))
        assertTrue(Member("String", "java.lang.String", listOf("[B")) in
            catalog.constructors("java.lang.String"))
    }

    interface First { fun read(): String }
    interface Second { fun read(): String }
    interface Both : First, Second

    @Test fun inheritedSignaturesAreUniqueAndBridgeMethodsAreExcluded() {
        val reads = catalog.members(Both::class.java.name, false).filter { it.name == "read" }
        assertEquals(listOf(Member("read", "java.lang.String", emptyList())), reads)
        val strings = catalog.members("java.lang.String", false)
        assertEquals(listOf(Member("compareTo", "int", listOf("java.lang.String"))),
            strings.filter { it.name == "compareTo" })
        assertTrue(strings.any { it.name == "getClass" })
    }

    private class Hidden

    @Test fun projectContextLoaderCannotSupplyTypesEvenUnderAllowedPrefixes() {
        val thread = Thread.currentThread()
        val original = thread.contextClassLoader
        val missing = "org.json.catalogtest.ProjectOnly"
        try {
            thread.contextClassLoader = object : ClassLoader(original) {
                override fun loadClass(name: String): Class<*> {
                    if (name == missing) throw AssertionError("Project loader consulted")
                    return super.loadClass(name)
                }
            }
            assertTrue(catalog.members(missing, true).isEmpty())
            assertTrue(catalog.members(missing, false).isEmpty())
            assertTrue(catalog.constructors(missing).isEmpty())
        } finally {
            thread.contextClassLoader = original
        }
    }

    @Test fun unsupportedNamesAndInaccessibleTypesReturnNoCandidates() {
        for (name in listOf("org.junit.Assert", "com.nekolaska.editor.JavaCatalog",
                Hidden::class.java.name, "java.lang.NoSuchType", "java.lang.String[]",
                "[Ljava.lang.String;", "java/lang/String", "java." + "a".repeat(300))) {
            assertTrue(name, catalog.members(name, true).isEmpty())
            assertTrue(name, catalog.members(name, false).isEmpty())
            assertTrue(name, catalog.constructors(name).isEmpty())
        }
        assertTrue(catalog.constructors("java.util.List").isEmpty())
        assertTrue(catalog.constructors("java.io.InputStream").isEmpty())
        assertTrue(catalog.constructors("java.lang.Math").isEmpty())
    }
}
