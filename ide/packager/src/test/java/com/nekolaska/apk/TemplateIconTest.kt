package com.nekolaska.apk

import com.reandroid.arsc.chunk.TableBlock
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import org.junit.Assert.*
import org.junit.Test

class TemplateIconTest {
    @Test fun matchesDebugAndOptimizedReleasePaths() {
        for (name in listOf("res/drawable/nelua_icon.png", "res/X-.png")) {
            assertEquals(name, RuntimeTemplate.iconEntry(sequenceOf(name, name)))
        }
    }

    @Test fun rejectsMissingAmbiguousOrInvalidResources() {
        for (paths in listOf(emptyList(), listOf("res/../x.png"), listOf("res/a.png", "res/b.png"),
            listOf("assets/icon.png"), listOf("res/a.xml"))) {
            assertThrows(IllegalArgumentException::class.java) { RuntimeTemplate.iconEntry(paths.asSequence()) }
        }
    }

    private fun shell() = AndroidManifestBlock().apply {
        packageName = "example.shell"
        getOrCreateApplicationElement()
        addUsesPermission("android.permission.INTERNET")
    }

    @Test fun resolvesManifestIconAmongLibraryPngs() {
        val manifest = shell()
        val table = TableBlock()
        val pkg = table.newPackage(0x7f, manifest.packageName)
        val library = pkg.getOrCreate("", "drawable", "other")
        library.setValueAsString("res/a.png")
        val icon = pkg.getOrCreate("", "drawable", "nelua_icon")
        icon.setValueAsString("res/X-.png")
        manifest.iconResourceId = icon.resourceId
        assertEquals("res/X-.png", RuntimeTemplate.iconPath(manifest, table))
        manifest.roundIconResourceId = library.resourceId
        assertThrows(IllegalArgumentException::class.java) { RuntimeTemplate.iconPath(manifest, table) }
    }

    @Test fun rejectsMergedProvidersAndPermissionsBeforeRenaming() {
        RuntimeTemplate.checkManifest(shell())
        for (tag in listOf("provider", "permission", "uses-permission-sdk-23")) {
            val manifest = shell()
            val owner = if (tag == "provider") manifest.applicationElement else manifest.manifestElement
            owner.newElement(tag)
            assertThrows(IllegalArgumentException::class.java) { RuntimeTemplate.checkManifest(manifest) }
        }
        val manifest = shell()
        manifest.addUsesPermission("android.permission.CAMERA")
        assertThrows(IllegalArgumentException::class.java) { RuntimeTemplate.checkManifest(manifest) }
        RuntimeTemplate.checkManifest(manifest, setOf("android.permission.CAMERA"))
    }
}
