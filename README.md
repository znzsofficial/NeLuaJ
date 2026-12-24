<div align="center">

# NeLuaJ+

[![Android CI](https://github.com/znzsofficial/NeLuaJ/actions/workflows/android.yml/badge.svg)](https://github.com/znzsofficial/NeLuaJ/actions/workflows/android.yml)
[![License](https://img.shields.io/badge/license-Apache%202.0-blue)](LICENSE)
[![Platform](https://img.shields.io/badge/platform-Android-green)](https://developer.android.com)

**Build Android apps in Lua on your phone**

[English](README.md) | [简体中文](README_CN.md)

</div>

## NeLua IDE · single-APK preview

**0.1 Preview is in internal testing.** [Installation and migration](docs/PREVIEW_0_1.md#安装与迁移) · [Compilation modes](docs/PREVIEW_0_1.md#怎么选编译策略) · [Changes and limitations](docs/PREVIEW_0_1.md#更新日志) · [Release checklist](docs/language-runtime/07-preview.md#发布前仍需闭环)

The development build supports multiple documents and source diagnostics. Long-press the title to switch files. Open the overflow menu to save or search commands. See [draft recovery and file conflicts](docs/manual/phone-project.md#文件草稿与恢复). The [in-editor Lua debugger](docs/manual/phone-project.md#调试当前脚本和工程模块) runs in an isolated VM with cross-file breakpoints, step into/over/out, stack frames and bounded table inspection. Use run output to locate errors in Android pages and Java callbacks.

The development build supports annotations for [Lua lists and dictionaries](docs/manual/language.md#列表与字典), [callbacks and multiple return values](docs/manual/language.md#回调与多返回值), and [types shared across modules](docs/manual/language.md#跨文件复用结构类型). Type imports do not execute the module. Eligible synchronous modules on coroutine pages can [compile `for … in`, `defer`, and `try/catch/finally` to JVM bytecode and DEX](docs/language-runtime/16-execution.md#同步泛型循环).

One IDE includes the Lua VM, automatic AOT, Java compilation, local JAR/AAR files and explicit Maven imports. Review dependency permissions before running a project. Android resource previews require Android 11 or later. Install the exported application to test manifest components or native libraries.

**Internal testing only.** The new IDE runs projects and exports signed, standalone APKs on Android 8.0 or later. One installation includes the packager and the Lite, AndroidX and Material runtime templates. The published [Legacy 77](#neluaj-77-legacy) uses a separate Builder.

**Build from source.** Install JDKs 17 and 21, Android SDK Platform 37.2 and Build Tools 37.0.0. Run Gradle with JDK 21 from the repository root. On Windows use `.\gradlew.bat` in place of `bash ./gradlew`.

```sh
bash ./gradlew --no-parallel "-PneluaPhoneD8=${R8_DIR:?}/r8lib.jar" :native-ide:assembleDebug
```

Install `apps/ide/build/outputs/apk/debug/native-ide-debug.apk`. Create a Counter project, open `main.lua`, run it and tap the counter. To export your app, check its package name in `nelua.json` and follow the [phone guide](docs/manual/phone-project.md).

- Run only trusted projects. The runner and packager share the IDE’s Android permissions. All five built-in templates enable Java access and experimental main-thread UI.
- In the development build, the [native list example](tests/runtime/pipeline/ProbeL4/main.lua) uses Android views, properties and listeners, handles Back and menu actions, and receives external Activity results.
- The [async example](tests/runtime/pipeline/ProbeL5/main.lua) keeps a button responsive while two Lua tasks wait. `Task.gather` preserves each return tuple. See [timeouts and cancellation](docs/manual/language.md#用普通监听器启动和取消组合) and [tested configurations](docs/language-runtime/06-validation.md#b5-前的压缩点核对).
- The preview installs alongside Legacy. Migrate a copy of an `init.lua` project and review its dependencies. Legacy bytecode and APIs may need changes.
- Set `R8_DIR` to the directory containing the [pinned compiler and mapping](docs/language-runtime/19-d8-toolchain.md) before building. Distribution review is pending. Builds without D8 are for internal regression tests.

[Developer manual](docs/manual/README.md) · [Build and APK checks](docs/language-runtime/09-project-build.md#新版单包) · [Release criteria](docs/language-runtime/07-preview.md)

## NeLuaJ+ 77 (Legacy)

The rest of this README covers the published Legacy IDE and its companion tools.

**NeLuaJ+** is a mobile IDE for building Android apps in Lua — with an AI coding agent built into the workflow. Declarative UIs from Lua tables, on-device execution, and a project-scoped agent that can read, patch, search, run, and even package your code alongside you.

Version 77 adds local reference highlighting, read/write navigation, Lua table completions and Sora controls for scrolling, the cursor and indentation.

[Changelog](./CHANGELOG.md) · [Release notes](./docs/legacy/RELEASE_NOTES.md) · [Builder 1.3.4](https://github.com/znzsofficial/NeLuaJ-Builder)

| Install | When to use it |
|---|---|
| NeLuaJ+ IDE | Write and run projects on Android. Sora Editor is the default. Choose **Code → Switch · LuaEditor** to go back. |
| Builder | Turn a project into a signed APK. Builder uses the installed IDE as its default base. |
| Standard Runtime (optional) | Install it on the build device and select it in **Builder → Build options → Base runtime** to exclude Sora, Agent and MCP implementations from the base. |

Both bases require API 26 or higher. Apps built from them run independently. An IDE-based export retains the IDE's DEX code even if you switch editors. See the [runtime comparison](./docs/legacy/RUNTIME_INVENTORY.md#签名版-77-的底包边界).

## ✨ Highlights

### Editing and navigation

- Follow `require` and module members to their definitions, find references and return to the previous cursor position.
- See Lua module completions, Java imports, fields, methods and overload hints beside the cursor. Tap a diagnostic underline for details.
- Highlight common source and configuration files. Switching editors saves the current file and resets undo history. A save conflict cancels the switch.
- Static analysis uses the current buffer and bounded project reads. Dynamic module names and ambiguous assignments may yield no result.

### 🤖 Built-in AI Agent (`mods/agent`)

- **Agentic loop with real tools** — `AgentTurn` drives file operations, patches, search, layout queries, project execution and builder handoff. Tool rounds are unlimited by default, with an optional configured limit. The [tool registry](./legacy/app/src/main/assets/mods/agent/ToolRegistry.lua) is the source of the tool inventory.
- **Per-model protocol** — OpenAI Chat Completions and Responses, Claude Messages, and Gemini GenerateContent support streaming and multi-turn tool calls. Configure the protocol your provider or relay exposes in the [model settings](./docs/legacy/AIAgent.md#模型与协议).
- **Parallel reads & delegation** — eligible read-only batches run concurrently; `run_subtask` runs one isolated child task at a time. File changes normally require confirmation; project-local auto-approval is configurable. MCP tools currently execute without confirmation: connect only servers you trust.
- **Safe code execution** — model-written Lua runs in a separate `:lua_sandbox` process with no filesystem or Android access, strict timeouts, and an allow-listed HTTPS egress. Network reads go through a hardened public-only fetcher.
- **Recoverable file changes** — supported file tools use `ChangeSet` snapshots, fingerprint conflict detection and per-project undo/redo. Multi-file recovery attempts rollback; it is not a filesystem-wide transaction or a substitute for backups.
- **Context that manages itself** — automatic history compression against the model's context window, todo tracking injected into the prompt, local `SKILL.md` skills, and an **auxiliary model route** for cheap work (titles, compression, lightweight subagents).
- **MCP support** — connect the built-in Agent to external tools, or expose a selected phone project to another assistant through the [local MCP server](./docs/legacy/MCP_SERVER.md). Desktop clients can connect through ADB forwarding.
- **Conversation workspace** — named conversations persisted per project, auto-generated titles, per-conversation token usage, in-panel search, export, regenerate / edit-resend, and markdown rendering with tables. See [docs/legacy/AIAgent.md](./docs/legacy/AIAgent.md).

### ☕ Java interop beyond stock LuaJ

- **Proxies that behave like Java objects** — implement single-method interfaces with plain functions (`Runnable(function() ... end)`), combine multiple interfaces in one `luajava.createProxy(...)`, and subclass Java **classes** with `override` (interfaces are rejected and must use `createProxy`). The first argument of an overridden method is a `superCall` into the original implementation. Call Java members with a dot; a colon passes `self` and breaks overload resolution. Primitive returns are unboxed by kind (`Boolean`, `Character`, or `Number`), so a Lua `nil` becomes a typed zero instead of a bad cast. Proxies get Java-default `equals` / `hashCode` / `toString`, so they can safely live inside `HashMap` and friends.
- **Deterministic member selection** — `luajava.constructor` / `luajava.method` pick members by exact public parameter types when overload scoring is ambiguous; automatic numeric scoring is range-aware over full 64-bit Lua integers, so `byte` / `short` / `char` / `int` overloads are chosen by value, not by truncation.
- **Kotlin-first bridging, no kotlin-reflect** — `luajava.kotlinObject` / `luajava.kotlinCompanion` reach Kotlin `object` and companion singletons; `@JvmStatic` members are callable straight from `bindClass`. Java and Kotlin members share uniform dot-call semantics.
- **Collections as first-class citizens** — generic-`for` iteration over arrays, `Map`, `Iterable` / `Iterator` and Kotlin `Sequence` via `luajava.iterate`; `#` works on maps and every collection; `luajava.toTable` / `toList` / `toSet` / `toMap` convert between Lua tables and Java containers.
- **Plugin-safe dynamic loading** — `loadDex` / `loadJar` classes resolve through a loader-aware cache (`JavaClass` keyed by `Class<?>` with weak references; package caches invalidated on loader change), so same-named classes from different `DexClassLoader`s stay distinct and unloaded projects can be garbage-collected.
- **Maintained in-tree** — key `org.luaj.lib.jse` bridge classes are overridden from project source at build time, with UTF-8-correct string internals and coroutine-backed `xTask`; regression-covered by local unit tests. See [docs/legacy/LuaJRuntime.md](./docs/legacy/LuaJRuntime.md).

```lua
import "java.lang.Runnable"
import "java.util.ArrayList"

-- single-method interface from a plain function
local r = Runnable(function() print("run") end)

-- subclass a Java class; superCall invokes the original method
local List = ArrayList.override {
  add = function(superCall, v)
    print("add:", v)
    return superCall(v)
  end,
}

-- iterate Java containers with generic for
local items = ArrayList()
items.add("Hello")
for i, item in luajava.iterate(items) do
  print(i, item)
end
```

### 🧪 Engineering

- Desktop Lua suites are discovered by `pwsh -File tests/run_tests.ps1`; JVM tests run through Gradle. Counts come from test output, not a handwritten README total. See [testing](./tests/README.md).
- CI runs documentation/runner checks, Lua and JVM tests, runtime JAR takeover verification, and Debug/Release builds. Build success does not prove Android rendering or lifecycle correctness.

### Home and project workflow

Search projects by app name, folder or package; continue from actual open history, open an existing project folder, or create a project and enter its `main.lua`. Conversation lists read metadata and provide project-aware navigation. The home shell switches between native bottom navigation and a rail by available width. See the [home guide](./legacy/app/src/main/assets/res/doc/home_en.html) and [implementation boundaries](./docs/legacy/HOME.md).

## 🛠️ Getting Started

Use JDK 17 and the checked-in Gradle wrapper. The current source compiles against Android SDK 37.2, targets API 33 and supports devices from API 26; these are different requirements. Use Android Studio compatible with the pinned plugins. See [building](./docs/legacy/BUILDING.md) for setup, verification, versioning and signing boundaries.

```bash
git clone https://github.com/znzsofficial/NeLuaJ.git
cd NeLuaJ
chmod +x gradlew
./gradlew :app:assembleDebug
```

To package your Lua projects into standalone APKs, use the companion builder: [NeLuaJ-Builder](https://github.com/znzsofficial/NeLuaJ-Builder). The IDE ⇄ builder handoff protocol is documented in [docs/legacy/BuilderHandoff.md](./docs/legacy/BuilderHandoff.md).

## 📝 Hello World

```lua
import "android.widget.*"

local layout = {
  LinearLayout,
  orientation = "vertical",
  layout_width = "match_parent",
  layout_height = "match_parent",
  gravity = "center",
  {
    TextView,
    text = "Hello, NeLuaJ+!",
    textSize = "24sp",
  },
  {
    Button,
    text = "Click Me",
    onClick = function()
      print("Clicked!")
    end,
  },
}

activity.setContentView(loadlayout(layout))
```

The Lua runtime keeps the familiar declarative ergonomics — `loadlayout`, `luajava` bridging, `task` / `thread` / `timer`, `okHttp`, `json`, dynamic dex loading — documented in [docs/legacy/LuaJRuntime.md](./docs/legacy/LuaJRuntime.md), [docs/legacy/LuaActivity.md](./docs/legacy/LuaActivity.md) and [docs/legacy/LuaLayout.md](./docs/legacy/LuaLayout.md).

## 📚 Documentation

- **Start here:** [documentation index](./docs/README.md) · [build from source](./docs/legacy/BUILDING.md).
- **Use the IDE / write Lua apps:** [home guide](./legacy/app/src/main/assets/res/doc/home_en.html) · [bundled API catalog](./legacy/app/src/main/assets/res/doc/agent_docs.md).
- **Maintain the project:** [maintenance](./docs/legacy/MAINTENANCE.md) · [tests](./tests/README.md) · [device acceptance](./docs/legacy/HOME_VALIDATION.md).
- **Implementation:** [home/editor](./docs/legacy/HOME.md) · [Agent](./docs/legacy/AIAgent.md) · [tool tasks](./docs/legacy/TOOL_TASKS.md) · [file transactions](./docs/legacy/FILE_MUTATIONS.md) · [MCP server](./docs/legacy/MCP_SERVER.md) · [runtime](./docs/legacy/LuaJRuntime.md) · [Activity](./docs/legacy/LuaActivity.md) · [layout](./docs/legacy/LuaLayout.md) · [builder handoff](./docs/legacy/BuilderHandoff.md).
- **History:** [historical design index](./docs/legacy/README.md#历史设计与记录) — retained for context, not current capability guarantees.

Repository maintenance documents are primarily Chinese; bundled guides include English versions where listed. Open bundled HTML through the app's Help page or a local browser; GitHub may show its source instead of rendering it.

`tests/bench_override.lua` is a device-only benchmark of the override/dx pipeline. A desktop JVM can generate the dex bytes, but it cannot load them.

## 📄 License

NeLuaJ+ is licensed under the [Apache License 2.0](LICENSE). Sora Editor 0.24.7 is distributed under [LGPL 2.1 or later](./ide/sora/src/main/assets/Sora-LICENSE.txt). See the [source and replacement instructions](./ide/sora/src/main/assets/Sora-NOTICE.txt) for the IDE and IDE-based exports.

---
**Note**: This project is under active development. APIs may change between versions; refer to the source and the docs above for the current state.
