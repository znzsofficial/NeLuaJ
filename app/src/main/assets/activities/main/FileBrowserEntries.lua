---@diagnostic disable: undefined-global
import "java.io.File"

local Entries = {}

-- 按打开方式登记扩展名及其图标；同一个图标可以用于不同的打开方式。
local typesByAction = {
    editor = {
        lua = "file_code", aly = "file_code", java = "file_java", kt = "file_code", kts = "file_code",
        gradle = "file_code", sh = "file_code", bat = "file_code",
        html = "file_code", css = "file_code", js = "file_code",
        xml = "file_xml", json = "file_json", yml = "file_json", yaml = "file_json",
        toml = "file_json", cfg = "file_json", ini = "file_json",
        txt = "file_text", md = "file_text", log = "file_text", properties = "file_text",
    },
    image = {
        png = "file_img", jpg = "file_img", jpeg = "file_img", gif = "file_img", bmp = "file_img",
        svg = "file_img", webp = "file_img", heif = "file_img", heic = "file_img", avif = "file_img",
    },
    dex = { dex = "file_dex" },
    install = { apk = "file_apk", aab = "file_apk" },
    external = {
        luac = "file_c_code", class = "file_java", jar = "file_java", jad = "file_java", smali = "file_java",
        alp = "file_zip", zip = "file_zip", bak = "file_zip", idsig = "file_sig",
        flac = "file_audio", mp3 = "file_audio", wav = "file_audio", ogg = "file_audio",
        mp4 = "file_video", m3u8 = "file_video", avi = "file_video", mkv = "file_video",
    },
}
-- Keep SVG preview and external binary handlers when exposing source files.
local packageName = activity and activity.getPackageName and activity.getPackageName()
if packageName == "github.znzsofficial.neluaj" or packageName == "github.znzsofficial.neluaj.ideprobe.workbench" then
    local editor = typesByAction.editor
    for _, ext in ipairs({ "htm", "groovy", "ts", "c", "h", "cpp", "hpp" }) do editor[ext] = "file_code" end
    editor.jsonc, editor.markdown = "file_json", "file_text"
end
local fileTypes = {}
for action, extensions in pairs(typesByAction) do
    for extension, icon in pairs(extensions) do
        fileTypes[extension] = { img = icon, action = action }
    end
end

-- 文件夹名（小写）→ 图标类型
local folderIconByName = {
    mods = "folder_mod",
    mod = "folder_mod",
    modules = "folder_mod",
    ["module"] = "folder_mod", -- module 在 LuaJ 中不可作裸标识符
    plugins = "folder_mod",
    plugin = "folder_mod",
    extensions = "folder_mod",
    extension = "folder_mod",
    libs = "folder_lib",
    lib = "folder_lib",
    library = "folder_lib",
    libraries = "folder_lib",
    dependencies = "folder_lib",
    vendor = "folder_lib",
    node_modules = "folder_lib",
    src = "folder_src",
    source = "folder_src",
    sources = "folder_src",
    java = "folder_java",
    kotlin = "folder_java",
    kotlin_src = "folder_java",
    main = "folder_src",
    res = "folder_res",
    resources = "folder_res",
    resource = "folder_res",
    drawable = "folder_res",
    mipmap = "folder_res",
    layout = "folder_res",
    values = "folder_res",
    raw = "folder_res",
    assets = "folder_assets",
    asset = "folder_assets",
    ["static"] = "folder_assets",
    ["public"] = "folder_assets",
    build = "folder_build",
    builds = "folder_build",
    out = "folder_build",
    output = "folder_build",
    outputs = "folder_build",
    bin = "folder_build",
    dist = "folder_build",
    target = "folder_build",
    release = "folder_build",
    debug = "folder_build",
    intermediate = "folder_build",
    intermediates = "folder_build",
    [".git"] = "folder_git",
    git = "folder_git",
    github = "folder_git",
    gitlab = "folder_git",
    vcs = "folder_git",
    test = "folder_test",
    tests = "folder_test",
    testing = "folder_test",
    androidtest = "folder_test",
    unittest = "folder_test",
    spec = "folder_test",
    specs = "folder_test",
    doc = "folder_doc",
    docs = "folder_doc",
    documentation = "folder_doc",
    javadoc = "folder_doc",
    help = "folder_doc",
    wiki = "folder_doc",
    config = "folder_config",
    configs = "folder_config",
    configuration = "folder_config",
    conf = "folder_config",
    settings = "folder_config",
    gradle = "folder_config",
    meta_inf = "folder_config",
    ["meta-inf"] = "folder_config",
    properties = "folder_config",
    [".gradle"] = "folder_config",
    [".idea"] = "folder_config",
    [".vscode"] = "folder_config",
    [".github"] = "folder_git",
}

local function resolveFolderIcon(name, isProjectsListing)
    if isProjectsListing then return "Project" end
    local key = name:lower()
    local mapped = folderIconByName[key]
    if mapped then return mapped end
    -- 常见后缀 / 模糊匹配
    if key:find("test", 1, true) then return "folder_test" end
    if key:find("build", 1, true) or key:find("output", 1, true) then return "folder_build" end
    if key:sub(1, 1) == "." then return "folder_hidden" end
    return "folder"
end

local function absolutePath(path)
    if type(path) ~= "string" or path:sub(1, 1) ~= "/" or path:find("\0", 1, true) then return nil end
    path = path:gsub("/+", "/"):gsub("/$", "")
    -- Collapsing '..' before resolving links could hide a redirect.
    if (path .. "/"):find("/%.%.?/") then return nil end
    return path ~= "" and path or "/"
end

local function pathPrefix(path)
    return path == "/" and path or path .. "/"
end

local function canonicalPath(file)
    -- A dangling link can canonicalize to its own name. Require a live entry.
    if not file.exists() then return nil end
    local path = tostring(file.getCanonicalPath() or "")
    return path:sub(1, 1) == "/" and path or nil
end

local function canonicalProjectPath(path, root, file)
    path, root = absolutePath(path), absolutePath(root)
    if not path or not root then return nil end
    local prefix = pathPrefix(root)
    if path ~= root and path:sub(1, #prefix) ~= prefix then return nil end

    -- Allow Android's storage aliases above the root, but the root itself
    -- must resolve to a direct child with the same name.
    local expectedRoot = "/"
    if root ~= "/" then
        local parent, name = root:match("^(.*)/([^/]+)$")
        local canonicalParent = canonicalPath(File(parent ~= "" and parent or "/"))
        if not canonicalParent then return nil end
        expectedRoot = pathPrefix(canonicalParent) .. name
    end

    local target = file or File(path)
    local rootFile = path == root and target or File(root)
    if canonicalPath(rootFile) ~= expectedRoot then return nil end
    if path == root then return expectedRoot end

    -- Even a link to another location inside the project can lead to a cycle.
    local expected = pathPrefix(expectedRoot) .. path:sub(#prefix + 1)
    if canonicalPath(target) == expected then return expected end
end

function Entries.projectPath(path, root)
    local ok, canonical = pcall(canonicalProjectPath, path, root)
    if ok then return canonical end
end

function Entries.isProjectPath(path, root)
    return Entries.projectPath(path, root) ~= nil
end

local function isCanonicalChild(file, expected)
    local ok, canonical = pcall(canonicalPath, file)
    return ok and canonical == expected
end

local function sortEntries(a, b)
    if a.isDirectory ~= b.isDirectory then return a.isDirectory end
    return a.file_name < b.file_name
end

local function readDirectory(path, treeRoot, systemRoot, projectsRoot, parentLabel)
    local dir = File(path)
    local canonicalPrefix
    if treeRoot ~= nil then
        local canonical = canonicalProjectPath(path, treeRoot, dir)
        if not canonical then return nil end
        canonicalPrefix = pathPrefix(canonical)
    end

    if not dir.canRead() then return nil end
    local files = dir.listFiles()
    if not files then return nil end

    local list = {}
    local isProjectsListing = treeRoot == nil and path == projectsRoot
    for _, file in (files) do
        local name = tostring(file.getName())
        if name:sub(1, 1) ~= "." and (not canonicalPrefix or isCanonicalChild(file, canonicalPrefix .. name)) then
            local entry = {
                path = tostring(file.getPath()),
                file_name = name,
                isDirectory = file.isDirectory(),
            }
            if entry.isDirectory then
                entry.img = resolveFolderIcon(name, isProjectsListing)
                if isProjectsListing then
                    local icon = File(entry.path .. "/icon.png")
                    if icon.isFile() then entry.iconRevision = icon.lastModified() .. ":" .. icon.length() end
                end
            else
                local extension = name:match("%.([^%.]+)$")
                local fileType = extension and fileTypes[extension:lower()]
                entry.img = fileType and fileType.img or "file"
                entry.openAction = fileType and fileType.action or "external"
            end
            list[#list + 1] = entry
        end
    end
    table.sort(list, sortEntries)

    local parent = treeRoot == nil and path ~= systemRoot and dir.getParent() or nil
    if parent then
        table.insert(list, 1, {
            path = tostring(parent),
            file_name = parentLabel,
            img = "folder_up",
            isDirectory = true,
            is_up = true,
        })
    end
    return list
end

function Entries.read(path, treeRoot, systemRoot, projectsRoot, parentLabel)
    local ok, list = pcall(readDirectory, path, treeRoot, systemRoot, projectsRoot, parentLabel)
    if ok then return list end
    return nil
end

return Entries
