package com.nekolaska.editor

import com.nekolaska.layout.LayoutClass
import org.junit.Assert.*
import org.junit.Test

class JavaSetterCatalogTest {
    @Test fun multiMethodListenersRemainRecognizedWithoutOfferingSingleFunctionStubs() {
        val catalog = JavaCatalog()
        val type = requireNotNull(LayoutClass.resolve("android.widget.ListView"))
        val members = catalog.members(type.name, false)
        assertTrue(members.single { it.name == "setOnScrollListener" }.listenerSetter)
        assertFalse(members.single { it.name == "setDividerHeight" }.listenerSetter)
        val items = LayoutMembers.suggestions(type, catalog)
        assertFalse(items.any { it.name == "onScroll" })
        assertTrue(items.single { it.name == "onItemClick" }.event)
        assertTrue(LayoutMembers.suggestions(type, catalog.restricted { it != type.name }).isEmpty())
    }
}
