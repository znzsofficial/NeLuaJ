package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*
import com.nekolaska.editor.LuaAstParser
import org.junit.Assert.*
import org.junit.Test

class DestructureTest {
    private fun project(source: String): ModernLua.Result {
        val result = ModernLua.analyze(source)
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        assertEquals(source.length, result.editorText.length)
        assertNotNull(result.editorText, LuaAstParser.parse(LuaLexer.tokenize(result.editorText)))
        assertNotNull(result.text, LuaAstParser.parse(LuaLexer.tokenize(result.text)))
        return result
    }

    @Test fun shapesFlowThroughRenamesAndRespectNarrowing() {
        val prefix = "--!nelua\ntype Child = {score: Int}\ntype Parent = {child: Child}\n" +
            "local p: Parent? = get()\n"
        val body = "local {child=c} = p local {score} = c local s: String = score"
        val narrowed = NeLuaSource.analyze(prefix + "if p then $body end")
        assertTrue(narrowed.issues.toString(), narrowed.issues.single().message.contains("integer"))
        assertTrue(NeLuaSource.analyze(prefix + body).issues.any { "nil" in it.message })
    }

    @Test fun objectKeysAndBoundNamesRemainDistinct() {
        val code = "local name=source local {name=user,\r\n age,} = load(name) return user,age"
        val result = project(code)
        val syntax = result.parsed!!
        val pattern = syntax.tree.statements[1] as Local
        assertEquals(listOf("name", "age"), pattern.destructure.map { it.key })
        assertEquals(listOf("user", "age"), pattern.names.map { syntax.tokens[it.start].text })
        val arguments = (pattern.values.single() as Call).arguments
        val original = (syntax.tree.statements.first() as Local).names.single()
        assertEquals(original.start, syntax.facts.owners[arguments.single().start])
        assertEquals(code.indexOf("load"), result.originalOffset(result.text.indexOf("load")))
        assertEquals(1, result.text.count { it == '\n' })
        assertEquals(result.text.indexOf("load(name)"), result.text.lastIndexOf("load(name)"))
        assertTrue(result.text.indexOf(".name") < result.text.indexOf(".age"))
    }

    @Test fun sequenceReadsFromOneAndEvaluatesBeforeIntroducingBindings() {
        val source = "local __nl0=p local [x, y]=__nl0?.coords ?? {0,1} return x+y"
        val result = project(source)
        val pattern = result.parsed!!.tree.statements[1] as Local
        assertEquals(listOf("1", "2"), pattern.destructure.map { it.key })
        assertTrue(result.text.contains("__nl1[1]"))
        assertTrue(result.text.contains("__nl1[2]"))
        assertFalse("??" in result.text)
        assertNull(LuaAstParser.parse(LuaLexer.tokenize(source)))
        project("local a = p local {a} = a return a")
    }

    @Test fun nestedReadsAreOrderedAndPreserveInnerTrailingCommas() {
        val source = "local {a={x,}, b=[u,{v=w,},], tail}=fetch() return x,u,w,tail"
        val result = project(source)
        val reads = (result.parsed!!.tree.statements.first() as Local).destructure
        assertEquals(listOf("a","x","b","1","2","v","tail"), reads.map { it.key })
        assertEquals(listOf(null,0,null,2,2,4,null), reads.map { it.parent })
        assertEquals(listOf(null,0,null,1,null,2,3), reads.map { it.binding })
        assertEquals(source.indexOf("fetch"), result.originalOffset(result.text.indexOf("fetch")))
    }

    @Test fun nestedShapeChecksUseTheImmediateParent() {
        val code = "--!nelua\ntype Child = {score: Int}\ntype Parent = {child: Child}\n" +
            "local p: Parent = get() local {child={score=n}} = p local s: String = n"
        val typed = NeLuaSource.analyze(code)
        assertTrue(typed.issues.toString(), typed.issues.single().message.contains("integer"))
        val optional = NeLuaSource.analyze(code.replace("child: Child", "child: Child?"))
        assertTrue(optional.issues.toString(), optional.issues.single().message.contains("nil"))
    }

    @Test fun rejectsAmbiguousOrIncompletePatterns() {
        for (code in listOf("local {}=x", "local {a,a}=x", "local {a=b,b}=x", "local [x=y]=p",
            "local {a=b}=p,q", "local {user={name},name}=p", "local {p=[],x}=p",
            "local {p={x},p={y}}=p", "local [x,y] =", "local " + "{x=".repeat(80) + "v" + "}".repeat(80) + "=p")) {
            assertTrue(code, ModernLua.analyze(code).issues.isNotEmpty())
        }
    }
}
