package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModuleSuggestionTest {
    @get:Rule val temp = TemporaryFolder()
    private val root get() = temp.root.canonicalFile
    private val main by lazy { root.resolve("main.lua").apply { writeText("-- disk") } }
    private val provider by lazy { root.resolve("user/init.lua").apply {
        parentFile!!.mkdirs()
        writeText("--!nelua\nreturn {load=function() return {old=1} end}")
    } }
    private val source = """--!nelua
        type Profile = { name: String }
        type User = { id: Int, profile: Profile }
        local function load(): User
            local row = {id=1, profile={name="Neko"}}
            return row
        end
        return {load=load}
    """
    private val header = "--!nelua\nlocal api=require('user')\n"
    private val use = "local u=api.load()\n"
    private fun query(code: String, draft: String = source) =
        ProjectCompletion.complete(root.path, main.path, header + code, (header + code).length, mapOf(provider to draft))

    @Test fun draftFieldsAreTypedAndRevalidatedBeforeUse() {
        assertEquals("load", query("api.lo")?.items?.rows?.single()?.label)
        val fields = requireNotNull(query(use + "u."))
        assertEquals(mapOf("profile" to "table", "id" to "integer"), fields.items.rows.associate { it.label to it.detail })
        val nested = requireNotNull(query(use + "u.profile.n"))
        assertEquals("string", nested.items.rows.single().detail)
        assertEquals("name", nested.items.rows.single().insert)
        assertTrue(nested.valid(root, main, mapOf(provider to source)))
        assertFalse(nested.valid(root, main))
        root.resolve("user.lua").writeText(source)
        assertFalse(nested.valid(root, main, mapOf(provider to source)))
        assertNull(query(use + "u."))
    }

    @Test fun noGuessesAfterMutationOrEscape() {
        for (bad in listOf("u.id=42", "u.profile.name=1", "mutate(u)", "local u={}", "api.load=nil")) {
            assertNull(bad, query(use + bad + "\nu.profile."))
        }
    }

    @Test fun asyncRequiresAwait() {
        val async = source.replace("local function", "local async function")
        assertNull(query(use + "u.", async))
        assertEquals("name", query("local u=await api.load()\nu.profile.", async)?.items?.rows?.single()?.label)
    }

    @Test fun onlyInsertableFieldsAndMethodsAreOffered() {
        val module = """--!nelua
            return {load=function()
                return {name="N", ["not.a.key"]=1, ["1bad"]=2, save=function() end}
            end}
        """
        assertEquals(listOf("name", "save"), query(use + "u.", module)?.items?.rows?.map { it.label })
        assertEquals("save", query(use + "u:", module)?.items?.rows?.single()?.label)
    }
}
