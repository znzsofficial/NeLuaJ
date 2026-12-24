package com.nekolaska.editor

import com.nekolaska.language.NeLuaSource
import com.nekolaska.language.SemanticChecks
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RequestOptionsTest {
    @get:Rule val temp = TemporaryFolder()
    private val main by lazy { temp.newFile("main.lua").canonicalFile }
    private val engine = NativeCompletion()
    private fun query(marked: String, drafts: Map<File, String> = emptyMap()) =
        engine.query(temp.root.canonicalPath, main.path, marked.replace("|", ""), marked.indexOf('|'), overlays = drafts)

    @Test fun fileAndHttpRequestsShareColdTaskChecksAndSignatures() {
        val names = query("return appfile.|")!!.rows.map { it.label.substringBefore('(') }.toSet()
        assertEquals(setOf("read", "write", "readBytes", "writeBytes", "exists", "list", "delete"), names)
        assertEquals("bytes", query("return appfile.writeBytes('x', |)")!!.rows.single().active)
        assertEquals("options", query("return http.request(|)")!!.rows.single().active)
        val source = "appfile.list('')\nhttp.request({endpoint='index'})"
        val parsed = NeLuaSource.analyze(source)
        assertEquals(2, SemanticChecks.modern(source, parsed).count { "任务创建后未使用" in it.message })
        val plan = NeLuaProject.snapshot(temp.root, main, source, direct = true)
        assertEquals(plan.report, source, plan.sources["main.lua"])
    }

    @Test fun fieldsAreOnlyOfferedInTheDirectUnshadowedOptionTable() {
        val marked = "return http.request({method='POST', |})"
        val result = requireNotNull(query(marked))
        assertEquals(setOf("endpoint", "query", "headers", "body"), result.rows.map { it.label }.toSet())
        val row = result.rows.single { it.label == "endpoint" }
        val edit = result.replacementPlan(row, main.path, marked.replace("|", ""), marked.indexOf('|'))
        assertEquals("endpoint = ", edit?.text)
        assertEquals("headers", query("return http.request({hea|")!!.rows.single().label)
        for (text in listOf("local http={}\n$marked", "return http.request({query={|}})",
                "return http.request({[key]=1, |})", "return other.request({|})"))
            assertFalse(text, query(text)?.rows.orEmpty().any { it.label == "endpoint" })
    }

    @Test fun endpointNamesUseConfigDraftAndRejectStaleOrComputedReferences() {
        val config = temp.newFile("nelua.json").canonicalFile
        val base = """{"appName":"Demo","packageName":"org.demo"}"""
        config.writeText(base)
        val declarations = mapOf(config to base.dropLast(1) +
            ""","endpoints":{"index":"https://www.lua.org/ftp/"}}""")
        val text = "return http.request({headers={}, endpoint='in|'})"
        val result = requireNotNull(query(text, declarations))
        assertEquals("index", result.rows.single().label)
        assertTrue(result.validate(declarations))
        assertFalse(result.validate())
        for (bad in listOf("local http={}\n$text", "return http.request({query={endpoint='in|'}})",
                "return http.request({endpoint='in|', [key]='x'})"))
            assertFalse(query(bad, declarations)?.rows.orEmpty().any { it.label == "index" })
        val call = text.replace("in|", "index")
        fun report(source: String, inputs: Map<File, String>) = NeLuaProject.snapshot(
            temp.root, main, source, includeAdvice = true, direct = true, overlays = inputs).report
        assertTrue("未声明「index」" in report(call, emptyMap()))
        assertFalse("未声明「index」" in report(call, declarations))
        assertFalse("未声明「index」" in report("local http={}\n$call", emptyMap()))
    }
}
