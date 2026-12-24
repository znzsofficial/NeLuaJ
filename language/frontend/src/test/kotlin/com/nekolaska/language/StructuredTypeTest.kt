package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class StructuredTypeTest {
    @Test fun conditionalAndReturnedValuesShareTheParsedContract() {
        val source = "local items:Map<String,Int?[]> = load()\n" +
            "local copy = if flag then items else items\n" +
            "local function get() if flag then return copy else return nil end end\n" +
            "local maybe = get()"
        val result = NeLuaSource.analyze(source)
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        val type = result.annotations.single().semanticType
        assertSame(type, result.stableTypes[source.indexOf("copy")])
        val maybe = result.stableTypes.getValue(source.indexOf("maybe")) as SemanticType.Nullable
        assertSame(type, maybe.value)
    }

    @Test fun typeSpansComeFromTheOriginalTokensAndKeepNestedNullability() {
        val raw = "Map<String, -- 🌙\r\n (Integer?[], java.lang.String)->(Int?, Row[])?>[]?"
        val source = "-- 🌙\r\ntype Row = { next: Row? }\r\nlocal fetch: $raw = nil\r\nreturn fetch"
        val result = NeLuaSource.analyze(source)
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        val annotation = result.annotations.single()
        assertEquals(raw, source.substring(annotation.range))
        assertEquals("Map<String,(Integer?[],java.lang.String)->(Int?,Row[])?>[]?", annotation.type)
        val list = (annotation.semanticType as SemanticType.Nullable).value as SemanticType.ListType
        val map = list.element as SemanticType.MapType
        val callback = (map.element as SemanticType.Nullable).value as SemanticType.Callback
        assertEquals("string", map.key.canonical)
        assertEquals(listOf("integer?[]", "java.lang.String"), callback.parameters.map { it.canonical })
        assertEquals(listOf("integer?", "Row[]"), callback.returns.map { it.canonical })
        assertEquals(annotation.semanticType, SemanticType.of(annotation.type))
        assertEquals(annotation.type, result.semanticModel!!.symbolAt(source.lastIndexOf("fetch"))!!.displayType)
        assertEquals("Row?", result.parsed!!.fieldContracts.getValue("Row").getValue("next").canonical)
    }

    @Test fun firstOnlyAndExactResultsHaveDifferentStructures() {
        val parts = listOf("Int", "(Int)", "()", "(nil)", "(Int)->()")
        for (part in parts) {
            val code = "local function f(): $part end"
            val parsed = requireNotNull(ModernLua.analyze(code).parsed)
            val type = parsed.returnContracts.getValue(code.indexOf(')'))
            assertEquals(SemanticType.of(part), type)
            assertEquals(part, code.substring(parsed.contractRanges.getValue(code.indexOf(')'))))
            when (part) {
                "Int" -> assertTrue(type is SemanticType.Named)
                "(Int)->()" -> assertTrue(type is SemanticType.Callback)
                "()" -> assertTrue((type as SemanticType.Tuple).slots.isEmpty())
                "(nil)" -> assertSame(SemanticType.Nil, (type as SemanticType.Tuple).slots.single())
                else -> assertEquals("integer", (type as SemanticType.Tuple).slots.single().canonical)
            }
        }
    }

    @Test fun callbackVarianceAndMutableContainerInvarianceUseNodes() {
        val contract = SemanticType.of("(Int)->(String?)")
        assertFalse(contract.rejects(SemanticType.of("(Integer?)->(String)")))
        assertTrue(SemanticType.of("(Int?)->(String)").rejects(contract))
        assertTrue(SemanticType.of("Int?[]").rejects(SemanticType.of("Int[]")))
        assertFalse(SemanticType.of("Int[]?").rejects(SemanticType.of("integer[]")))
        assertTrue(SemanticType.of("Map<Int,String>").rejects(SemanticType.of("String[]")))
    }
}
