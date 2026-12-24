package com.androlua

import com.nekolaska.mcp.server.parseMcpDocHtml
import com.nekolaska.mcp.server.parseMcpDocMarkdown
import com.nekolaska.language.NeLuaSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.luaj.LuaTable
import org.luaj.lib.jse.JsePlatform
import java.io.File

class AgentToolExecutorVerificationTest {
    @Test
    fun sandboxDocumentationIsRequiredBeforeRunLua() {
        val assets = sequenceOf(File("src/main/assets"), File("legacy/app/src/main/assets"))
            .first { it.isDirectory }
        val source = File(assets, "mods/agent/AgentChat.lua").readText()
        val globals = JsePlatform.standardGlobals()
        globals.get("package").get("loaded").set("mods.agent.ToolRegistry", globals.load(
            File(assets, "mods/agent/ToolRegistry.lua").readText(), "@ToolRegistry.lua"
        ).call())
        val schemas = globals.load(
            File(assets, "mods/agent/ToolSchemas.lua").readText(), "@ToolSchemas.lua"
        ).call()
        val systemPrompt = source.substringBefore("function _M.getSystemPrompt")
        val runLuaTool = (1..schemas.length()).map { schemas.get(it).get("function") }
            .first { it.get("name").tojstring() == "run_lua" }.get("description").tojstring()

        for (section in listOf(systemPrompt, runLuaTool)) {
            assertTrue(section.contains("read_file"))
            assertTrue(section.contains("res/doc/sandbox_zh.html"))
            assertTrue(section.contains("res/doc/sandbox_en.html"))
        }
        assertTrue(systemPrompt.contains("当前会话上下文尚未包含沙盒文档"))
        assertTrue(runLuaTool.contains("不得猜测 API"))
    }

    @Test
    fun trustedDocumentationApprovalIsLimitedToReadTools() {
        val assets = sequenceOf(File("src/main/assets"), File("legacy/app/src/main/assets"))
            .first { it.isDirectory }
        val globals = JsePlatform.standardGlobals()
        globals.get("package").set("path", assets.absolutePath.replace('\\', '/') + "/?.lua;" + globals.get("package").get("path").tojstring())
        globals.get("package").get("loaded").set("mods.agent.ToolRegistry", globals.load(
            File(assets, "mods/agent/ToolRegistry.lua").readText(), "@ToolRegistry.lua"
        ).call())
        val toolExecutor = globals.load(
            File(assets, "mods/agent/ToolExecutor.lua").readText(),
            "@ToolExecutor.lua"
        ).call()
        globals.set("ToolExecutor", toolExecutor)

        globals.load(
            File(assets, "mods/agent/AgentChat.lua").readText(),
            "@AgentChat.lua"
        )
        globals.load(
            File(assets, "mods/agent/ChatUI.lua").readText(),
            "@ChatUI.lua"
        )
        globals.load(
            """
            local networkAutoApprove = "1"
            local sandboxAutoRun = nil
            ToolExecutor.configure({
              canonicalPath = function(path)
                if path:sub(1, 1) == "/" then return path end
                return "/project/" .. path
              end,
              normalizePath = function(path) return path end,
              getProjectDir = function() return "/project" end,
              getPathType = function(path)
                if path == "/project/main.lua" then return "file" end
              end,
              isTrustedReadPath = function(path)
                return path == "res/doc/agent_docs.md"
                  or path == "/app/res/doc/agent_docs.md"
              end,
              getSharedData = function(key, defaultValue)
                if key == "ai_auto_approve_network" then return networkAutoApprove end
                if key == "ai_auto_run_sandbox" and sandboxAutoRun ~= nil then
                  return sandboxAutoRun
                end
                return defaultValue or "0"
              end,
            })

            local doc = { path = "res/doc/agent_docs.md" }
            assert(ToolExecutor.shouldAutoApprove("read_file", doc))
            assert(not ToolExecutor.requiresConfirmation("read_file", doc))
            ToolExecutor.setSandboxDocRead(true)
            assert(ToolExecutor.shouldAutoApprove("read_files", {
              paths = { "/app/res/doc/agent_docs.md", "/project/main.lua" },
            }))
            assert(not ToolExecutor.shouldAutoApprove("read_files", {
              paths = { "/app/res/doc/agent_docs.md", "/private/secret" },
            }))
            assert(ToolExecutor.requiresConfirmation("read_files", {
              paths = { "/app/res/doc/agent_docs.md", "/private/secret" },
            }))
            assert(not ToolExecutor.shouldAutoApprove("list_dir", {
              path = "/app/res/doc",
            }))
            assert(ToolExecutor.requiresConfirmation("list_dir", {
              path = "/app/res/doc",
            }))
            assert(ToolExecutor.requiresConfirmation("create_file", {
              path = "/app/res/doc/new.md",
            }))
            local fetch = {
              url = "https://example.com",
            }
            local networkedLua = {
              code = "return http.request('https://example.com')",
              network_hosts = { "example.com" },
            }
            local localLua = { code = "return 1" }
            local malformedNetworkedLua = {
              code = "return 1",
              network_hosts = { host = "example.com" },
            }
            local sparseNetworkedLua = {
              code = "return 1",
              network_hosts = { [2] = "example.com" },
            }
            local blankNetworkedLua = {
              code = "return 1",
              network_hosts = { "  " },
            }
            local mcp = "mcp::context7::query"

            local normalizedHosts = ToolExecutor.normalizeNetworkHosts({ " example.com ", "", "api.example.com" })
            assert(#normalizedHosts == 2)
            assert(normalizedHosts[1] == "example.com")
            assert(normalizedHosts[2] == "api.example.com")
            assert(ToolExecutor.normalizeNetworkHosts({ host = "example.com" }) == nil)
            assert(ToolExecutor.normalizeNetworkHosts({ [2] = "example.com" }) == nil)

            assert(ToolExecutor.shouldAutoApprove("fetch_url", fetch))
            assert(not ToolExecutor.requiresConfirmation("fetch_url", fetch))
            assert(ToolExecutor.shouldAutoApprove("run_lua", networkedLua))
            assert(not ToolExecutor.requiresConfirmation("run_lua", networkedLua))
            assert(ToolExecutor.shouldAutoApprove("run_lua", localLua))
            assert(not ToolExecutor.requiresConfirmation("run_lua", localLua))
            assert(ToolExecutor.shouldAutoApprove("run_lua", malformedNetworkedLua))
            assert(not ToolExecutor.requiresConfirmation("run_lua", malformedNetworkedLua))
            assert(ToolExecutor.shouldAutoApprove("run_lua", sparseNetworkedLua))
            assert(not ToolExecutor.requiresConfirmation("run_lua", sparseNetworkedLua))
            assert(ToolExecutor.shouldAutoApprove("run_lua", blankNetworkedLua))
            assert(not ToolExecutor.requiresConfirmation("run_lua", blankNetworkedLua))
            assert(ToolExecutor.shouldAutoApprove(mcp, {}))
            assert(not ToolExecutor.requiresConfirmation(mcp, {}))

            networkAutoApprove = "0"
            assert(not ToolExecutor.shouldAutoApprove("fetch_url", fetch))
            assert(ToolExecutor.requiresConfirmation("fetch_url", fetch))
            assert(not ToolExecutor.shouldAutoApprove("run_lua", networkedLua))
            assert(ToolExecutor.requiresConfirmation("run_lua", networkedLua))
            assert(ToolExecutor.shouldAutoApprove("run_lua", localLua))
            assert(not ToolExecutor.requiresConfirmation("run_lua", localLua))
            assert(ToolExecutor.shouldAutoApprove(mcp, {}))
            assert(not ToolExecutor.requiresConfirmation(mcp, {}))

            sandboxAutoRun = "0"
            networkAutoApprove = "1"
            assert(not ToolExecutor.shouldAutoApprove("run_lua", localLua))
            assert(ToolExecutor.requiresConfirmation("run_lua", localLua))
            assert(not ToolExecutor.shouldAutoApprove("run_lua", networkedLua))
            assert(ToolExecutor.requiresConfirmation("run_lua", networkedLua))
            """.trimIndent(),
            "@trusted_doc_policy_test"
        ).call()
    }

    @Test
    fun bundledDocumentsResolveFromTheAppRootAndRequireActualSandboxGuideReads() {
        val assets = sequenceOf(File("src/main/assets"), File("legacy/app/src/main/assets")).first { it.isDirectory }
        val globals = JsePlatform.standardGlobals()
        val pkg = globals.get("package")
        pkg.set("path", assets.absoluteFile.invariantSeparatorsPath + "/?.lua;" + pkg.get("path").tojstring())
        globals.set("bundledAssets", LuaTable().apply {
            assets.resolve("res/doc").listFiles().orEmpty().filter { it.isFile }.forEach {
                set(it.name, it.readText(Charsets.UTF_8))
            }
        })
        val source = assets.resolve("mods/agent/AgentChat.lua").readText(Charsets.UTF_8)
        val reader = source.substring(source.indexOf("local function resolvePath("), source.indexOf("--- 文件变更和打包预检"))
        val endOfReads = source.indexOf("registerTool(\"list_dir\"")
        val handlers = source.substring(source.indexOf("local platformHandlers = {}"), endOfReads)
        globals.load(
            """
            local _M = {}
            local BundledDocs = require "mods.agent.BundledDocs"
            local TextUtil = require "mods.utils.TextUtil"
            local ToolRegistry = require "mods.agent.ToolRegistry"
            local executor = require "mods.agent.ToolExecutor"
            local app, project = "/app/files", "/project"
            activity = {
              getLuaDir = function() return app .. "/activities/main" end,
              getLuaPath = function(path) return app .. "/" .. path end,
            }
            Bean = { Path = { this_dir = project } }
            local function canonical(path)
              return (path:gsub("/%.%/", "/"))
            end
            local files, lastRead, failRead = {}, nil, false
            for name, text in pairs(bundledAssets) do files[app .. "/res/doc/" .. name] = text end
            files[project .. "/res/doc/agent_docs.md"] = "project catalog"
            files[project .. "/res/doc/sandbox_zh.html"] = "project guide"
            files[project .. "/res/doc/not_bundled.md"] = "project only"
            file = {
              exists = function(path) return files[canonical(path)] ~= nil end,
              info = function(path) return { size = #files[canonical(path)] } end,
              readall = function(path)
                lastRead = canonical(path)
                if failRead then error("read failed") end
                return files[lastRead]
              end,
            }
            luajava = { bindClass = function()
              return function(path)
                return {
                  getCanonicalPath = function() return canonical(path) end,
                  isFile = function() return file.exists(path) end,
                }
              end
            end }
            $reader
            $handlers
            executor.configure({
              resolvePath = resolvePath,
              resolveReadPath = resolveReadablePath,
              canonicalPath = function(path) return canonical(resolvePath(path)) end,
              isTrustedReadPath = BundledDocs.isTrusted,
              getProjectDir = function() return project end,
              getSharedData = function(_, fallback) return fallback end,
              scheduleTimeout = function() return function() end end,
              platformExecute = function(name, args) return platformHandlers[name](args) end,
            })

            local guide = "res/doc/sandbox_zh.html"
            for name in pairs(bundledAssets) do
              local args = { path = "res/doc/" .. name, max = 64000 }
              assert(not executor.requiresConfirmation("read_file", args), args.path)
              local text, ok = executor.executeTool("read_file", args)
              assert(ok and lastRead == app .. "/" .. args.path and not text:find("已截断", 1, true), args.path)
            end
            executor.setSandboxDocRead(false)
            local text, ok = executor.executeTool("read_file", { path = "./" .. guide })
            assert(ok and text:find("project guide", 1, true) and not executor.hasReadSandboxDoc())
            assert(resolveReadablePath("agent_docs.md") == app .. "/res/doc/agent_docs.md")
            local absent = { path = "res/doc/not_bundled.md" }
            assert(resolveReadablePath(absent.path) == app .. "/" .. absent.path)
            assert(executor.requiresConfirmation("read_file", absent))
            assert(not select(2, executor.executeTool("read_file", absent)))
            assert(not BundledDocs.isTrusted(app .. "/res/doc"))
            local article = "res/doc/module_loadlayout.html"
            local first = executor.executeTool("read_file", { path = article, max = 1000 })
            local nextLine = assert(tonumber(first:match("offset=(%d+)")))
            local nextPage = executor.executeTool("read_file", { path = article, offset = nextLine })
            assert(nextPage:match("^%s*(%d+)|") == tostring(nextLine))

            local runWorker, deliver
            xTask = function(worker, callback)
              runWorker, deliver = worker, callback
              return { cancel = function() end }
            end
            local function dispatch(name, args, cancel)
              local readOk
              local job = executor.executeToolAsync(name, args, function(_, flag) readOk = flag end)
              assert(not executor.hasReadSandboxDoc())
              local record = runWorker()
              assert(not executor.hasReadSandboxDoc())
              if cancel then job.cancel() end
              deliver(record)
              return readOk
            end
            assert(dispatch("read_file", { path = guide, offset = 2 }))
            assert(not executor.hasReadSandboxDoc())
            assert(dispatch("read_file", { path = guide, max = 256 }))
            assert(not executor.hasReadSandboxDoc())
            failRead = true
            assert(dispatch("read_file", { path = guide }) == false)
            failRead = false
            assert(dispatch("read_file", { path = guide }, true) == nil)
            assert(executor.requiresConfirmation("run_lua", { code = "return 1" }))
            assert(dispatch("read_files", { paths = { guide, "res/doc/agent_docs.md" }, max = 9000 }))
            assert(not executor.requiresConfirmation("run_lua", { code = "return 1" }))
            """.trimIndent(),
            "@bundled_documentation_reads"
        ).call()
    }

    private fun docRoots(): List<File> {
        val root = if (File("legacy/app/src/main/assets").isDirectory) File(".") else File("../..")
        return listOf("legacy/app", "ide/content").map { root.resolve("$it/src/main/assets/res/doc") }
    }

    @Test
    fun documentationCatalogListsEveryBundledFile() {
        val catalog = docRoots().first().resolve("agent_docs.md").readText()
        val documented = Regex("`res/doc/([^`]+)`")
            .findAll(catalog)
            .map { it.groupValues[1] }
            .toSet()
        val bundled = docRoots().flatMap { docs ->
            docs.walkTopDown().filter(File::isFile).map { it.relativeTo(docs).invariantSeparatorsPath }
        }.toSet()

        assertEquals(bundled, documented)
    }

    @Test
    fun bundledLuaCodeBlocksCompileAsIndependentChunks() {
        val globals = JsePlatform.standardGlobals()
        val luaFence = Regex("(?ms)^ {0,3}```lua[ \\t]*\\r?\\n(.*?)^ {0,3}```[ \\t]*\\r?$")
        var compiled = 0
        for (file in docRoots().flatMap { it.listFiles().orEmpty().toList() }.filter { it.isFile }) {
            val sections = when (file.extension) {
                "md" -> parseMcpDocMarkdown(file.readText(), file.name)
                "html" -> parseMcpDocHtml(file.readText(), file.name)
                else -> continue
            }.sections
            for (section in sections) {
                for (example in luaFence.findAll(section.text)) {
                    val source = example.groupValues[1]
                    val name = "@${file.name}: ${section.title}"
                    if (file.name.startsWith("nelua_") || com.nekolaska.editor.EditorDialect.usesNeLua(source)) {
                        val preview = NeLuaSource.preview(source)
                        assertTrue("$name · ${preview.error}", preview.code != null)
                    } else {
                        globals.load(source, name)
                    }
                    compiled++
                }
            }
        }
        assertTrue("No Lua examples were checked", compiled > 0)
    }

}
