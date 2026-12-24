package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class ModernStableTypesTest {
    @Test fun exportOnlyReadsExistingInference() {
        val source = "-- 🌙\r\nlocal n=1 do local n='inner' end local changed=2 changed=3 local x=unknown()"
        val result = ModernLua.analyze(source)
        val syntax = requireNotNull(result.parsed)
        val types = ModernTypes(result, syntax)
        assertTrue(types.stableTypes().isEmpty())
        assertEquals(0, syntax.typeAnalysisCount)
        types.analyze(bindingsOnly = true)
        val expected = mapOf(source.indexOf("n=1") to SemanticType.of("Int"),
            source.indexOf("n='") to SemanticType.of("String"))
        assertEquals(expected, types.stableTypes())
        assertEquals(expected, types.evidence().query().stableTypes())
        assertEquals(1, syntax.typeAnalysisCount)
    }

    @Test fun aliasesReuseAnnotationsAndTupleSlotsKeepTheirContracts() {
        val source = "local data: Map<String,Integer[]> = get() local copy=data " +
            "local function pair(): (Int,Boolean) return 1,'bad' end local a,b=pair()"
        val (result, checker) = NeLuaSource.checked(source)
        val types = requireNotNull(checker).stableTypes()
        val annotation = result.annotations.single()
        assertEquals("Map<String,Integer[]>", annotation.type)
        assertFalse(types.containsKey(annotation.offset))
        assertSame(annotation.semanticType, types[source.indexOf("copy")])
        assertSame(result.parsed!!.returnContracts.values.single(), checker.evidence().functionReturns.values.single())
        assertEquals(SemanticType.of("Boolean"), types[source.indexOf("b=pair")])
        assertEquals("第 2 个返回值 需要 boolean，实际为 string", result.issues.single().message)
        assertEquals(source.indexOf("'bad'"), result.issues.single().offset)
        assertEquals(1, result.parsed.typeAnalysisCount)
    }

    @Test fun destructuringAndIterationReuseFieldAndElementContracts() {
        val source = "type Row = {items: Integer?[]}\nlocal row: Row = get()\n" +
            "local {items=values} = row\nfor index,item in ipairs(values) do print(item) end"
        val result = NeLuaSource.analyze(source)
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        val field = result.parsed!!.fieldContracts.getValue("Row").getValue("items") as SemanticType.ListType
        assertSame(field, result.stableTypes[source.indexOf("values")])
        assertSame((field.element as SemanticType.Nullable).value, result.stableTypes[source.indexOf("item in")])
        assertEquals("integer?[]", result.patternTypes[source.indexOf("values")])
    }

    @Test fun conflictingDocDoesNotRestoreTheExplicitType() {
        val source = "---@param value string\nlocal function f(value: Int) local copy=value end"
        val (result, checker) = NeLuaSource.checked(source)
        assertEquals("类型标注与 LuaDoc 声明不一致", result.issues.single().message)
        assertFalse(requireNotNull(checker).stableTypes().containsKey(source.indexOf("copy")))
    }
}
