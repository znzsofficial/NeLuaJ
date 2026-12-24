--- Bundled documentation shared by the catalog and the reader's route resolver.
local S = res.string
local language = tostring(res.language or "")
local chinese = language:match("^zh") ~= nil
local japanese = language:match("^ja") ~= nil
local docLanguage = chinese and "zh" or "en"
local alternateLanguage = chinese and "en" or "zh"

local function localize(zh, en, ja)
  if japanese and ja then return ja end
  return chinese and zh or en
end

local function bilingual(item)
  item.alternateFile = item.file:gsub("_" .. docLanguage .. "%.html$", "_" .. alternateLanguage .. ".html")
  return item
end

local function section(zh, en, ja, items)
  return { title = localize(zh, en, ja), tags = zh .. " " .. en, items = items }
end

local catalog = {
  section("NeLua 新引擎", "NeLua preview", "NeLua プレビュー", {
    { title = localize("NeLua 手机工程与打包", "NeLua projects (Chinese)", "NeLua プロジェクト（中国語）"),
      desc = localize("原生 IDE、迁移、备份、打包与排障", "Native IDE, migration, backup and APK export", "移行・バックアップ・APK 出力"),
      file = "nelua_project.html", tags = "NeLua 工程 打包 导出 Builder APK JVM 排障" },
    { title = localize("NeLua 语言入门", "NeLua guide (Chinese)", "NeLua 入門（中国語）"),
      desc = localize("类型、空安全、函数与异步示例", "Types, functions and async", "型・関数・非同期"),
      file = "nelua_language.html", tags = "NeLua 语法 async await type" },
    { title = localize("NeLua 布局属性", "NeLua layouts (Chinese)", "NeLua レイアウト（中国語）"),
      desc = localize("控件、尺寸、样式和资源引用", "Widgets, sizes, styles and resources", "部品・サイズ・スタイル・リソース"),
      file = "nelua_layout.html", tags = "NeLua 布局 属性 控件 style PhotoView List" },
    { title = localize("NeLua AI 速查", "NeLua AI reference (Chinese)", "NeLua AI リファレンス（中国語）"),
      desc = localize("复制 Markdown 给代码助手", "Copy Markdown for coding assistants", "AI 用 Markdown をコピー"),
      file = "nelua_ai.html", tags = "NeLua AI Markdown" },
  }),
  section("Agent 与 MCP", "Agent and MCP", "Agent と MCP", {
    bilingual { title = S.ai_chat or localize("AI 助手", "AI Chat", "AI チャット"), routeAlias = "agent",
      desc = localize("模型、会话、Agent 工具与 MCP 连接", "Models, conversations, Agent tools, and MCP connections", "モデル、会話、Agent ツール、MCP 接続"),
      file = "agent_" .. docLanguage .. ".html", tags = "AI Agent 助手 模型 API 文件 MCP Skill" },
    bilingual { title = localize("AI Lua 沙盒", "AI Lua Sandbox", "AI Lua サンドボックス"), titleAlias = "AI Lua 沙盒",
      desc = localize("AI 临时代码的可用库与限制", "Available libraries and limits for temporary AI code", "AI が実行する一時コードで使えるライブラリと制限"),
      file = "sandbox_" .. docLanguage .. ".html", tags = "AI 沙盒 sandbox 运行 Lua 安全" },
  }),
  section("工程与配置", "Projects and configuration", "プロジェクトと設定", {
    bilingual { title = localize("首页与工程管理", "Home and projects", "ホームとプロジェクト管理"),
      desc = localize("创建、打开、搜索、会话与保存失败恢复", "Create, open, search, chat and recover from save failures", "作成・検索・チャットと保存に失敗したときの対処"),
      file = "home_" .. docLanguage .. ".html", tags = "首页 工程 项目 保存 恢复 home project workspace" },
    bilingual { title = S.migration_guide,
      desc = localize("从旧版 AndroLua / NeLuaJ 迁移", "Move from older versions of AndroLua or NeLuaJ", "旧バージョンの AndroLua や NeLuaJ からの移行"),
      file = "migration_" .. docLanguage .. ".html", tags = "迁移 升级 兼容 migration upgrade compatibility" },
    bilingual { title = "init.lua",
      desc = localize("包名、SDK、主题名与权限", "Package names, SDK, themes and permissions", "パッケージ名、SDK、テーマ、権限"),
      file = "init_lua_" .. docLanguage .. ".html", tags = "配置 权限 SDK 主题 config" },
    bilingual { title = "welcome.lua",
      desc = localize("打包时的启动页背景、图标或整页图", "Splash screen backgrounds, icons and full-screen images", "ビルド時に設定する起動画面の背景、アイコン、全画面画像"),
      file = "welcome_" .. docLanguage .. ".html", tags = "启动页 welcome 打包 splash" },
    { title = S.md3_design, desc = localize("MD3 组件与间距圆角约定（取色见 Color）", "MD3 components, spacing and corner shapes", "Material 3 のコンポーネント、間隔、角の形状"),
      file = "md3_design.html", tags = "MD3 组件 设计 design" },
    { title = localize("颜色与主题", "Colors and themes", "配色とテーマ"), titleAlias = "颜色与主题",
      desc = localize("dynamicColor、?attr/、themeUtil 怎么选", "When to use dynamicColor, ?attr/, or themeUtil", "dynamicColor、?attr/、themeUtil の使い分け"),
      file = "color_api.html", tags = "颜色 动态取色 attr 主题 color theme" },
    { title = S.layout_reference, desc = localize("布局属性、单位与控件示例", "Layout properties, units and examples", "レイアウトの属性、単位、ウィジェットの例"),
      file = "layout_reference.html", tags = "布局 控件 单位 dp" },
    { title = localize("布局 style / theme", "Layout style and theme", "レイアウトのスタイルとテーマ"), titleAlias = "布局 style / theme",
      desc = localize("styleAttr、styleRes、MaterialTextField 构造", "styleAttr, styleRes and MaterialTextField construction", "styleAttr、styleRes、MaterialTextField の作成"),
      file = "layout_style.html", tags = "布局 style theme Material" },
  }),
  section("语言与环境", "Language and runtime", "言語と実行環境", {
    { title = S.global, desc = localize("this / activity / 全局模块", "this, activity and global modules", "this、activity、グローバルモジュール"),
      file = "global_env.html", tags = "全局 this activity" },
    { title = "LuaJ++", desc = localize("switch、lambda、import、try 等", "switch, lambda, import, try and more", "switch、lambda、import、try などの構文"),
      file = "LuaJ++.html", tags = "语法 syntax" },
    { title = localize("Java 互操作", "Java interoperability", "Java との連携"), titleAlias = "Java 互操作",
      desc = localize("bindClass、proxy、override", "bindClass, proxy and override", "bindClass、proxy、override"),
      file = "java_interop.html", tags = "java luajava proxy override" },
    { title = S.backup_crash, desc = localize("崩溃日志与代码备份", "Crash logs and code backups", "クラッシュログの確認とコードのバックアップ"),
      file = "backup_crash.html", tags = "崩溃 备份 日志" },
    { title = S.utility_api, desc = localize("常用工具速查（详文见各模块）", "Quick reference for common utilities", "よく使うユーティリティの早見表"),
      file = "utility_api.html", tags = "工具 速查" },
  }),
  section("模块", "Modules", "モジュール", {
    { title = "res", desc = "string / drawable / layout / raw", file = "module_res.html", tags = "资源 字符串 布局" },
    { title = "loadlayout", desc = localize("表驱动布局（style 见「布局 style / theme」）", "Build layouts from Lua tables", "Lua テーブルからレイアウトを作成"),
      file = "module_loadlayout.html", tags = "布局 loadlayout style theme" },
    { title = "file", desc = localize("读写与目录", "Read and write files and work with directories", "ファイルの読み書きとフォルダー操作"),
      file = "module_file.html", tags = "文件 读写" },
    { title = "LuaFileUtil", desc = localize("工程内文件复制、删除、搜索", "Copy, delete and search project files", "プロジェクト内のファイルのコピー、削除、検索"),
      file = "LuaFileUtil.html", tags = "文件 复制 删除 搜索 LuaFileUtil" },
    { title = "okhttp", desc = localize("同步 / 异步 HTTP", "Synchronous and asynchronous HTTP", "同期・非同期の HTTP 通信"),
      file = "module_okhttp.html", tags = "网络 http" },
    { title = "saf", desc = localize("存储访问框架", "Storage Access Framework", "ストレージアクセスフレームワーク"),
      file = "module_saf.html", tags = "存储 SAF" },
    { title = "ext", desc = localize("二进制 pack / unpack", "Binary pack and unpack", "バイナリデータの pack と unpack"),
      file = "module_ext.html", tags = "二进制 pack" },
    { title = "lazy", desc = localize("延迟求值", "Lazy evaluation", "遅延評価"), file = "lazy.html", tags = "延迟 lazy" },
    { title = "xTask", desc = localize("协程异步任务", "Asynchronous tasks with coroutines", "コルーチンを使った非同期タスク"),
      file = "xTask.html", tags = "异步 协程" },
  }),
  section("组件", "Components", "コンポーネント", {
    { title = "LuaActivity", desc = localize("生命周期、结果、权限", "Lifecycle, results and permissions", "ライフサイクル、結果、権限"),
      file = "LuaActivity.html", tags = "Activity 权限" },
    { title = "LuaFragment", desc = "Lua Fragment", file = "LuaFragment.html", tags = "Fragment" },
    { title = "LuaFragmentAdapter", desc = localize("ViewPager2 Fragment 适配器", "Fragment adapter for ViewPager2", "ViewPager2 用の Fragment アダプター"),
      file = "LuaFragmentAdapter.html", tags = "ViewPager2" },
    { title = "LuaPagerAdapter", desc = localize("ViewPager 适配器", "Adapter for ViewPager", "ViewPager 用のアダプター"),
      file = "LuaPagerAdapter.html", tags = "ViewPager" },
    { title = "LuaRecyclerAdapter", desc = localize("表驱动 RecyclerView", "Table-driven RecyclerView", "Lua テーブルで設定する RecyclerView"),
      file = "LuaRecyclerAdapter.html", tags = "RecyclerView" },
    { title = "LuaCustRecyclerAdapter", desc = localize("自定义 RecyclerView", "Custom RecyclerView adapter", "カスタム RecyclerView アダプター"),
      file = "LuaCustRecyclerAdapter.html", tags = "RecyclerView 自定义" },
    { title = "LuaPreferenceFragment", desc = localize("Preference 设置页", "Preference-based settings pages", "Preference を使った設定画面"),
      file = "LuaPreferenceFragment.html", tags = "Preference" },
    { title = "LuaThemeUtil", desc = localize("themeUtil 字段表（用法见颜色与主题）", "themeUtil field reference", "themeUtil のフィールド一覧"),
      file = "LuaThemeUtil.html", tags = "themeUtil 字段" },
    { title = "MaterialTextField", desc = localize("Material 输入框", "Material text input", "Material のテキスト入力欄"),
      file = "MaterialTextField.html", tags = "输入框" },
    { title = "Coil", desc = localize("图片加载", "Image loading", "画像の読み込み"), file = "Coil.html", tags = "图片 Coil" },
  }),
  section("其它", "Other", "その他", {
    { title = "FileObserver", desc = localize("目录文件变更监听", "Watch for changes in a directory", "フォルダー内の変更を監視"),
      file = "other_FileObserver.html", tags = "监听 文件" },
    { title = "FastScrollerBuilder", desc = localize("列表快速滚动条", "Add a fast scrollbar to a list", "リストの高速スクロールバーを追加"),
      file = "other_FastScrollerBuilder.html", tags = "滚动条" },
  }),
}

catalog.localize = localize

local function lookup(target, acceptTitle)
  for _, group in ipairs(catalog) do
    for _, item in ipairs(group.items) do
      if target == item.file or target == item.alternateFile then return item, target end
      if acceptTitle and (target == item.title or target == item.titleAlias or target == item.routeAlias) then
        return item, item.file
      end
    end
  end
end

function catalog.isArticleFile(file)
  return file ~= nil and lookup(file, false) ~= nil
end

function catalog.resolve(name)
  if type(name) ~= "string" or name:find("%c") then return nil end
  local target, fragment = name:match("^([^#]+)(.*)$")
  if not target then return nil end
  local item, file = lookup(target, true)
  if item then return item, file .. fragment end
end

return catalog
