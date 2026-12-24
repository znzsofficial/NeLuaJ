package com.nekolaska.compiler

import com.nekolaska.editor.LuaLocalLowering.Dialect
import com.nekolaska.language.NeLuaSource
import com.nekolaska.language.SemanticType
import org.junit.Assert.*
import org.junit.Test

class BoundTypeFactsTest {
    @Test fun namedReferencesUseUnitSpellingAndPreserveModuleIdentity() {
        val source = """
            -- 🎯
            import type 'cards.Row' as Item
            import type 'other.Row' as Other
            type Row = { next: Row? }
            export type Page = { rows: Item[], other: Other, localRow: Row }
        """.trimIndent()
        val input = prepare(source)
        val refs = input.typeFacts.namedTypes
        assertEquals(4, refs.size)
        assertEquals(BoundTypeFacts.Imported("cards", "Row"), refs["Item"])
        assertEquals(BoundTypeFacts.Imported("other", "Row"), refs["Other"])
        assertEquals(BoundTypeFacts.Local(source.indexOf("Row ="), false), refs["Row"])
        assertEquals(BoundTypeFacts.Local(source.indexOf("Page ="), true), refs["Page"])
        assertTrue(input.metadata.imports.isEmpty())
        assertTrue(prepare("return 1").typeFacts.namedTypes.isEmpty())
    }

    private fun prepare(source: String): CompilerInput.Locals {
        val result = Preparation.prepare(source, Dialect.APPLICATION, NeLuaSource.analyze(source))
        return result.input as? CompilerInput.Locals ?: error("${result.status}: ${result.modernIssues}")
    }

    @Test fun partitionsShareUnitFactsEvenWhenThereAreNoNumericHints() {
        val input = prepare("type Row = {} local function score(x: Number) return x + 1 end return score")
        assertTrue(input.numericHints.isEmpty())
        assertTrue(input.typeFacts.namedTypes.containsKey("Row"))
        val split = requireNotNull(FunctionPartition.plan("main.lua", input) { candidate ->
            assertSame(input.typeFacts, candidate.typeFacts)
            null
        })
        assertSame(input.typeFacts, split.vm.typeFacts)
        assertSame(input.typeFacts, split.companionInput.typeFacts)
    }

    @Test fun shadowingAndCapturedReadsFollowDeclarationsWithoutPromotingInference() {
        val source = """
            -- 🎯
            local x: Integer = 1
            local y = 2.5
            local z = 3
            z = 4
            local function f(x: Int?) return x,y,z end
            return x
        """.trimIndent()
        val input = prepare(source)
        val facts = input.typeFacts
        val outer = source.indexOf("x:")
        val function = input.body[4] as Statement.LocalFunction
        val inner = function.parameters.single()
        val reads = (function.body.single() as Statement.Exit).values
        assertEquals("Integer", source.substring(facts.declarations.getValue(outer).range))
        assertTrue(facts.declarations.getValue(inner).type is SemanticType.Nullable)
        assertSame(facts.declarations.getValue(inner).type, facts.typeOf(reads[0]))
        assertEquals(SemanticType.of("float"), facts.stableTypes[source.indexOf("y =")])
        assertSame(facts.stableTypes.getValue(source.indexOf("y =")), facts.typeOf(reads[1]))
        assertSame(SemanticType.Unknown, facts.typeOf(reads[2]))
        assertEquals(SemanticType.of("integer"), facts.typeOf((input.body.last() as Statement.Exit).values.single()))
        assertEquals(mapOf(outer to NumericHint.INTEGER), input.numericHints)
    }

    @Test fun defaultTestAndInitializerShareSpanButHaveDifferentFacts() {
        val input = prepare("local function f(x: Number = 1.25) return x end")
        val fn = input.body.single() as Statement.LocalFunction
        val arm = (fn.body.first() as Statement.Choose).arms.single()
        val test = arm.test as Value.Binary
        val initializer = (arm.body.single() as Statement.Store).value
        assertEquals(test.left.span, test.right.span)
        assertEquals(test.left.span, initializer.span)
        assertEquals(ValueKind.FLOAT, initializer.kind)
        assertEquals(listOf("number", "nil", "float"), listOf(test.left, test.right, initializer).map {
            input.typeFacts.typeOf(it).canonical
        })
        assertTrue(input.numericHints.isEmpty())
    }

    @Test fun floatingConstantsStayDistinctFromUnknownAndOpenValues() {
        val input = prepare("return 0xffff, 9223372036854775808, 0x1.8, true, 's', nil, ...")
        val values = (input.body.single() as Statement.Exit).values
        assertEquals(listOf("integer", "float", "float", "boolean", "string", "nil", null),
            values.map { input.typeFacts.typeOf(it).canonical })
        assertEquals(Results.OPEN, (values.last() as Value.Varargs).results)
        val synthetic = Value.Constant("?", ValueKind.DYNAMIC, values[1].span)
        assertSame(SemanticType.Unknown, input.typeFacts.typeOf(synthetic))
        fun leaf(literal: Value.Constant): LeafShape? {
            val add = Value.Binary(Value.Read(1, literal.span), "+", literal, literal.span)
            return LeafShape.of(listOf(1), listOf(Statement.Exit(listOf(add), literal.span)))
        }
        assertNull(leaf(synthetic))
        assertEquals(LeafShape.FLOATING, leaf(values[1] as Value.Constant))
    }

    @Test fun structuredContractsKeepReturnWidthsSeparateFromSlots() {
        val source = """
            local function none(): () end
            local function one(): (nil) return nil end
            local function use(cb: (Int)->(String,Int?), items: Int[]) return cb(1) end
        """.trimIndent()
        val input = prepare(source)
        val facts = input.typeFacts
        val use = input.body.last() as Statement.LocalFunction
        assertTrue(facts.declarations.getValue(use.parameters[0]).type is SemanticType.Callback)
        assertTrue(facts.declarations.getValue(use.parameters[1]).type is SemanticType.ListType)
        assertEquals(listOf("()", "(nil)"), facts.returnContracts.toSortedMap().values.map { it.canonical })
        assertTrue(input.numericHints.isEmpty())
    }
}
