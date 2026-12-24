package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class ModuleContractsTest {
    @Test fun primitiveContainersTransferButLocalShapeNamesDoNot() {
        val library = "return {take=function(a:Map<String,Int[]>) end, read=function():String[] return {} end}"
        val warnings = checkModule(library, "local wrong: Map<String,Boolean[]> = {} u.take(wrong) local xs:Int[] = u.read()")
        assertEquals(warnings.toString(), 2, warnings.size)
        assertTrue(checkModule(library, "local xs:Map<string,Integer[]> = {} u.take(xs)").isEmpty())
        assertTrue(checkModule("return {take=function(a:Row[]) end}", "local xs:Other[] = {} u.take(xs)").isEmpty())
    }

    @Test fun localEmptyTailAndExplicitNilReachImportedCallsDifferently() {
        val lib = "return {receive=function(x:Int) end}"
        val body = "local function none() end local function one() return nil end " +
            "u.receive(none()) u.receive(one()) u.receive(dynamic())"
        val warnings = checkModule(lib, body)
        assertEquals(warnings.toString(), 2, warnings.size)
        assertTrue(warnings.any { "实际传入 0" in it })
        assertTrue(warnings.any { "实际为 nil" in it })
    }

    @Test fun localTupleReachesImportedParameter() {
        val lib = "local function receive(a:Int,b:Boolean) end return {receive=receive}"
        val body = "local function pair() return 1,'bad' end u.receive(pair()) u.receive((pair()))"
        val warnings = checkModule(lib, body)
        assertEquals(2, warnings.size)
        assertTrue(warnings.single { "第 2 个参数" in it }.contains("string"))
        assertTrue(warnings.single { "预计接收" in it }.contains("实际传入 1"))
    }

    private fun checkModule(lib: String, body: String): List<String> {
        val index = ModuleContracts()
        fun add(name: String, text: String) {
            val result = index.analyze(name, "--!nelua\n$text")
            assertTrue(result.issues.toString(), result.issues.isEmpty())
        }
        add("main.lua", "local u=require('user')\n$body")
        add("user/init.lua", lib)
        return index.warnings()
    }

    @Test fun tailCallsExpandIntoFixedParametersWithoutExpandingAliasesOrParentheses() {
        val lib = """
            local function pair() return 1, "two" end
            local function receive(a: Int, b: Boolean, ...) end
            return {pair=pair, receive=receive}
        """
        val warnings = checkModule(lib, """
            u.receive(u.pair())
            u.receive((u.pair()))
            u.receive(u.pair(), false)
            local x = u.pair()
            u.receive(x)
            u.receive(1, u.pair())
        """)
        assertEquals(warnings.toString(), 4, warnings.size)
        assertTrue("第 2 个参数" in warnings[0] && warnings[0].endsWith("string"))
        assertTrue("实际传入 1" in warnings[1])
        assertTrue("实际传入 1" in warnings[2])
        assertTrue("第 2 个参数" in warnings[3] && warnings[3].endsWith("integer"))
    }

    @Test fun variadicContractsCheckOnlyFixedPrefixAndKnownReturnSlots() {
        val warnings = checkModule("local function f(n: Int, ...) return true, ... end return {f=f}", """
            u.f()
            u.f(2, 'extra', true)
            local ok: String, unknown: Boolean = u.f(false, 3)
        """)
        assertEquals(warnings.toString(), 3, warnings.size)
        assertTrue("至少 1" in warnings[0])
        assertTrue("第 1 个参数" in warnings[1])
        assertTrue("返回 boolean" in warnings[2])
    }

    @Test fun exportedMethodAndAsyncResultUseOriginalCallSite() {
        val lib = "local M={} async function M.load(flag: Boolean, n: Int = 1): Int return n end return M"
        val calls = checkModule(lib, "local x: String = await u.load(42)\nu.load()")
        assertEquals(calls.toString(), 3, calls.size)
        assertTrue(calls[0], "main.lua:3" in calls[0] && "boolean" in calls[0])
        assertTrue("返回 integer" in calls[1])
        assertTrue("实际传入 0" in calls[2])
        assertTrue(checkModule(lib, "local x: Int = await u.load(false, nil)").isEmpty())
    }

    @Test fun aliasesShadowingAndMutationDoNotCreateFalseMatches() {
        val prefix = "local function f(n: Int): Int return n end local M={} M.load=f "
        val call = "return u.load(false)"
        assertEquals(1, checkModule(prefix + "return M", call).size)
        for (extra in listOf("M.load=f", "local copy=M", "M[k]=f", "if flag then M.load=f end"))
            assertTrue(extra, checkModule(prefix + extra + " return M", call).isEmpty())
        for (extra in listOf("u.load=g", "local other=u", "local u={}", "u[k]=g"))
            assertTrue(extra, checkModule(prefix + "return M", "$extra $call").isEmpty())
    }

    @Test fun workerEntriesUseModuleParametersAndAwaitedResults() {
        val project = ModuleContracts()
        project.analyze("jobs/double.lua", "--!nelua\nreturn function(n: Int): Int return n * 2 end")
        project.analyze("main.lua", """--!nelua
            local bad: Boolean = await Task.request("worker", "jobs.double", "nine")
            local ok: Int = await Task.request("worker", "jobs.double", 9)
            await Task.request("worker", "missing")
            local Task = {}
            Task.request("worker", "local")
        """)
        val warnings = project.warnings()
        assertEquals(warnings.toString(), 3, warnings.size)
        assertTrue(warnings[0].contains("Worker jobs.double"))
        assertTrue(warnings.last().contains("Worker missing"))
    }

    @Test fun stableReturnSlotsReachTypedDeclarationsAndAssignments() {
        val lib = """
            local function read(flag: Boolean)
                local code = 42
                local alias = code
                if flag then return alias, "first" end
                return 0, "second"
            end
            return {read=read}
        """
        val errors = checkModule(lib, """
            local x: String, y: Boolean = u.read(true)
            local a: Int, b: Boolean = 1, true
            a, b = u.read(false)
            local first: Int, second: Boolean = u.read(true), true
            local grouped: Int, missing: Boolean = (u.read(false))
        """)
        assertEquals(errors.toString(), 3, errors.size)
        assertTrue("返回 integer" in errors.first())
        assertTrue(errors.drop(1).all { "第 2 个返回值为 string" in it })
    }

    @Test fun stableAliasesKeepSourceSlotsAtTypedReadsButNeverAfterWrites() {
        val warnings = checkModule("return {read=function() return 1,'name' end}", """
            local a,b=u.read()
            local copy=b
            local wrong: Boolean=copy
            local s: String='ok'
            s=a
            do local b=true local ok: Boolean=b end
            local changed=u.read()
            changed=false
            local ok: Boolean=changed
        """)
        assertEquals(warnings.toString(), 2, warnings.size)
        assertTrue(warnings[0].contains("第 2 个返回值为 string"))
        assertTrue(warnings[1].contains("返回 integer"))
    }

    @Test fun freshDestructuredResultsFollowRenamesAndRetainFieldProvenance() {
        val lib = "return {read=function() return {user={id=1},name='ok'} end, use=function(x: Int) end}"
        val warnings = checkModule(lib, """
            local {user={id=uid},name=label}=u.read()
            local bad: Boolean=uid
            u.use(label)
            local {name}=u.read()
            name=1
            u.use(name)
            local saved=u.read()
            saved.name=2
            local {name=changed}=saved
            u.use(changed)
        """)
        assertEquals(warnings.toString(), 2, warnings.size)
        assertTrue(warnings[0].contains("字段 user.id 为 integer"))
        assertTrue(warnings[1].contains("实际为 string"))
    }

    @Test fun importedOptionalResultIsNarrowedOnlyInsideGuard() {
        val lib = "local function get(): String? return nil end return {get=get}"
        val warnings = checkModule(lib, """
            local text=u.get()
            if text~=nil then local inside: String=text end
            local outside: String=text
        """.trimIndent())
        assertEquals(warnings.toString(), 1, warnings.size)
        assertTrue(warnings.single(), warnings.single().startsWith("main.lua:5 · user.get "))
    }

    @Test fun unknownAndDifferingPathsAreNotInvented() {
        assertTrue(checkModule(
            "if flag then return {read=function() return true end} end return {read=function() return 1 end}",
            "local b: Boolean = u.read()"
        ).isEmpty())
        for (body in listOf(
            "if flag then return 1, 'x' end",
            "if flag then return 1, 'x' else return 2, true end",
            "local v='x' local function change() v=true end change() return 1,v",
            "local function many() return true end return 1, many()",
            "local function inner() return 1,'x' end return 1"
        )) {
            val lib = "local function read(flag) $body end return {read=read}"
            assertTrue(body, checkModule(lib, "local x: Int, y: Boolean = u.read(true)").isEmpty())
        }
    }

    @Test fun asyncReturnsNeedAwaitAndStableArgumentsKeepTheirTypes() {
        val lib = "local async function read(n: Int) return n, false end return {read=read}"
        val errors = checkModule(lib, """
            local text = "wrong"
            local x: Int, y: String = await u.read(text)
            local pending: String, other: String = u.read(1)
        """)
        assertEquals(errors.toString(), 2, errors.size)
        assertTrue("第 1 个参数" in errors.first())
        assertTrue("第 2 个返回值为 boolean" in errors.last())
    }

    @Test fun forwardingAcrossModulesRespectsTailAdjustmentCyclesAndInvalidation() {
        val project = ModuleContracts()
        fun add(name: String, body: String) {
            val result = project.analyze("$name.lua", "--!nelua\n$body")
            assertTrue(result.issues.toString(), result.issues.isEmpty())
        }
        add("main", """
            local f = require("facade")
            local a: String, b: Boolean, c: Int = f.read()
            local d: Boolean, e: Int = f.one()
            local g: Boolean = f.loop()
        """)
        add("facade", """
            local s = require("source")
            return {
                read=function() return true, s.pair() end,
                one=function() return (s.pair()) end,
                loop=function() return s.loop() end
            }
        """)
        add("source", """
            local f = require("facade")
            return {pair=function() return 1, "x" end, loop=function() return f.loop() end}
        """)
        val warnings = project.warnings()
        assertEquals(warnings.toString(), 4, warnings.size)
        assertTrue(warnings.any { "第 3 个返回值为 string" in it })
        project.exclude("source")
        assertEquals(1, project.warnings().size)
    }

    @Test fun importedResultsReachOtherModulesAfterAllFilesAreIndexed() {
        val project = ModuleContracts()
        fun add(path: String, source: String) {
            val result = project.analyze(path, "--!nelua\n$source")
            assertTrue(result.issues.toString(), result.issues.isEmpty())
        }
        add("main.lua", """
            local a = require("producer")
            local b = require("consumer")
            local tag, first, second = true, a.read()
            local copy = second
            b.write(copy)
            b.write(first)
            b.write((a.read()))
            b.write(await a.fetch())
            b.write(a.fetch())
            local one, missing = (a.read())
            b.write(missing)
            local changed = a.read()
            changed = false
            b.write(changed)
        """)
        add("consumer.lua", "return {write=function(value: Boolean) end}")
        add("producer.lua", """
            local function read() return 1, "two" end
            local async function fetch() return 3 end
            return {read=read, fetch=fetch}
        """)
        val warnings = project.warnings()
        assertEquals(warnings.toString(), 4, warnings.size)
        assertTrue(warnings.all { "consumer.write 第 1 个参数需要 boolean" in it })
        assertTrue(warnings.first().endsWith("string"))
        assertTrue(warnings.drop(1).all { it.endsWith("integer") })
        add("mutator.lua", "local p=require('producer') p.read=other")
        assertTrue(project.warnings().isEmpty())
    }

    @Test fun freshTableFieldsReachTypedReadsAndArguments() {
        val lib = """
            local function read(flag)
                local key = "abc"
                if flag then return {id=1, name=key, extra=true} end
                return {name="def", id=2, extra="maybe"}
            end
            local async function fetch() return true, {id=3} end
            local function use(n: Int) end
            return {read=read, fetch=fetch, use=use}
        """
        val warnings = checkModule(lib, """
            local row = u.read(true)
            local id: String = row.id
            local value: Boolean = false
            value = u.read(false).name
            local _, other = await u.fetch()
            local bad: Boolean = other.id
            u.use(row.name)
            u.use(row.id)
            local uncertain: Int = row.extra
            local unknown: String = row.unknown
        """)
        assertEquals(warnings.toString(), 4, warnings.size)
        assertTrue("user.read" in warnings[0] && "id" in warnings[0] && "integer" in warnings[0])
        assertTrue("name" in warnings[1] && "string" in warnings[1])
        assertTrue("user.fetch" in warnings[2] && "integer" in warnings[2])
        assertTrue("user.use 第 1 个参数需要 integer，实际为 string" in warnings[3])
    }

    @Test fun tableFieldsDropOnEscapeMutationAndUncertainConstruction() {
        val lib = "return {read=function() return {id=1} end}"
        for (extra in listOf("row.id=true", "row[k]=true", "escape(row)", "local copy=row",
            "row:mutate()", "local function mutate() row.id=true end", "function row.id() end",
            "row={id=true}", "local saved = {row}")) {
            val warnings = checkModule(lib, "local row=u.read() $extra local bad: Boolean=row.id")
            assertTrue("$extra $warnings", warnings.isEmpty())
        }
        for (body in listOf("return {id=1, [k]=false}", "return {id=1, id=false}",
            "local t={id=1} t.id=false return t", "if flag then return {id=1} end",
            "if flag then return {id=1} else return {} end")) {
            val warnings = checkModule("return {read=function() $body end}", "local bad: Boolean=u.read().id")
            assertTrue("$body $warnings", warnings.isEmpty())
        }
    }

    @Test fun forwardedFieldsRequireAnUnbrokenFreshResult() {
        val project = ModuleContracts()
        fun add(name: String, source: String) {
            val result = project.analyze("$name.lua", "--!nelua\n$source")
            assertTrue(result.issues.toString(), result.issues.isEmpty())
        }
        add("main", """
            local m = require("facade")
            local a: Boolean = m.fresh().id
            local b: Boolean = m.saved().id
            local c: Boolean = m.id()
        """)
        add("facade", """
            local u = require("source")
            return {
                fresh=function() return u.read() end,
                saved=function() local row=u.read() row.id=false return row end,
                id=function() local row=u.read() return row.id end
            }
        """)
        add("source", "return {read=function() return {id=1} end}")
        val warnings = project.warnings()
        assertEquals(warnings.toString(), 2, warnings.size)
        assertTrue("facade.fresh" in warnings.first())
        assertTrue("facade.id" in warnings.last())
        project.exclude("source")
        assertTrue(project.warnings().isEmpty())
    }

    @Test fun nestedFieldsIntersectByCompletePathAndRemainBounded() {
        val lib = """
            local function read(flag)
                if flag then return {id=1, profile={name="a", rank=2, detail={ok=true}}} end
                return {profile={name="b", rank="?", detail={ok=false}}, id=2}
            end
            return {read=read, use=function(n: Int) end}
        """
        val warnings = checkModule(lib, """
            local row=u.read(true)
            local id: Int=row.id
            local bad: Boolean=row.profile.name
            local mixed: Boolean=row.profile.rank
            local absent: Boolean=row.other.name
            local deep: String=u.read(false).profile.detail.ok
            u.use(row.profile.name)
        """)
        assertEquals(warnings.toString(), 3, warnings.size)
        assertTrue("profile.name" in warnings[0] && "string" in warnings[0])
        assertTrue("profile.detail.ok" in warnings[1] && "boolean" in warnings[1])
        assertTrue("user.use" in warnings[2] && "string" in warnings[2])
        val deep = "return {read=function() return {a={b={c={d=1,e={f=1}}}}} end}"
        val limited = checkModule(deep, "local x: Boolean=u.read().a.b.c.d local y: Boolean=u.read().a.b.c.e.f")
        assertEquals(limited.toString(), 2, limited.size)
        assertTrue(limited.toString(), limited.any { "a.b.c.d" in it } && limited.any { "a.b.c.e.f" in it })
        val fields = (1..80).joinToString(",") { "k$it=1" }
        val wide = "return {read=function() return {a={$fields},b={$fields}} end}"
        assertEquals(2, checkModule(wide, "local x: Boolean=u.read().a.k1 local y: Boolean=u.read().b.k80").size)
    }

    @Test fun nestedFieldsDoNotSurvivePrefixEscapeOrDynamicWrites() {
        val lib = "return {read=function() return {profile={name='a'}} end}"
        for (extra in listOf("local p=row.profile p.name=true", "escape(row.profile)",
            "row.profile:edit()", "row.profile[k]=true", "row.profile.name=true",
            "local copy={item=row.profile}", "local function change() row.profile.name=true end")) {
            val warnings = checkModule(lib, "local row=u.read() $extra local bad: Boolean=row.profile.name")
            assertTrue("$extra $warnings", warnings.isEmpty())
        }
        for (body in listOf("local p={name='a'} return {profile=p}",
            "return {profile={name='a', [k]=false}}", "return {profile={name='a', name=false}}")) {
            val warnings = checkModule("return {read=function() $body end}", "local bad: Boolean=u.read().profile.name")
            assertTrue("$body $warnings", warnings.isEmpty())
        }
    }

    @Test fun quotedKeysShareIdentifierPathsButKeepDottedNamesDistinct() {
        val lib = """
            local function load(flag)
                if flag then return {['profile']={name='A'}, ['profile.name']=1, ['my-id']=true} end
                return {profile={["name"]='B'}, ["profile.name"]=2, ["my-id"]=false}
            end
            return {["load"]=load, use=function(n: Int) end}
        """
        val warnings = checkModule(lib, """
            local row=u.load(true)
            local bad: Boolean=u.load(false)['profile'].name
            local text: String=row.profile["name"]
            local key: String=row["profile.name"]
            local ok: Boolean=row["my-id"]
            local x: Int=1
            x=row['my-id']
            u.use(row['profile']['name'])
        """)
        assertEquals(warnings.toString(), 4, warnings.size)
        assertTrue("profile.name" in warnings[0] && "string" in warnings[0])
        assertTrue("[\"profile.name\"]" in warnings[1] && "integer" in warnings[1])
        assertTrue("[\"my-id\"]" in warnings[2] && "boolean" in warnings[2])
        assertTrue("user.use" in warnings[3] && "string" in warnings[3])
    }

    @Test fun quotedKeysCannotBypassMutationEscapeOrDuplicateChecks() {
        val lib = "return {load=function() return {profile={['name']='A'}} end}"
        for (extra in listOf("row['profile'].name=false", "row.profile['name']=false",
            "local p=row['profile'] p.name=false", "escape(row.profile)", "row[k].name=false",
            "row['profile'][k]=false", "local x=row[k]", "u['load']=other")) {
            val warnings = checkModule(lib, "local row=u.load() $extra local bad: Boolean=row['profile']['name']")
            assertTrue("$extra $warnings", warnings.isEmpty())
        }
        for (fields in listOf("name='A', ['name']='B'", "['name']='A', [k]='B'",
            "['name']='A', ['na\\109e']='B'")) {
            val warnings = checkModule("return {load=function() return {$fields} end}", "local bad: Boolean=u.load()['name']")
            assertTrue("$fields $warnings", warnings.isEmpty())
        }
        assertTrue(checkModule(lib, "local k='profile' local x: Boolean=u.load()[k].name").isEmpty())
    }
}
