<div align="center">

# NeLuaJ+

[![Android CI](https://github.com/znzsofficial/NeLuaJ/actions/workflows/android.yml/badge.svg)](https://github.com/znzsofficial/NeLuaJ/actions/workflows/android.yml)
[![License](https://img.shields.io/badge/license-Apache%202.0-blue)](LICENSE)
[![Platform](https://img.shields.io/badge/platform-Android-green)](https://developer.android.com)

**在手机上用 Lua 开发 Android 应用**

[English](README.md) | [简体中文](README_CN.md)

</div>

## NeLua IDE · 单包预览版

**0.1 Preview 目前仅供内部试用。** [安装与迁移](docs/PREVIEW_0_1.md#安装与迁移) · [编译策略](docs/PREVIEW_0_1.md#怎么选编译策略) · [更新日志与已知限制](docs/PREVIEW_0_1.md#更新日志) · [发布清单](docs/language-runtime/07-preview.md#发布前仍需闭环)

工作台支持多文档和源码诊断。长按标题可查看已打开文件；「更多操作」提供保存、分组与命令搜索。外部文件有变化时，参见[草稿恢复和冲突处理](docs/manual/phone-project.md#文件草稿与恢复)。开发版可在编辑器内[调试 Lua 脚本](docs/manual/phone-project.md#调试当前脚本和工程模块)，设置跨文件断点、步入、越过、步出并查看调用栈和有限的 Table 字段。Android 页面和 Java 回调通过运行输出定位错误。

开发版可标注 [Lua 列表与字典](docs/manual/language.md#列表与字典)、[回调和多返回值](docs/manual/language.md#回调与多返回值)，也可[跨文件复用结构类型](docs/manual/language.md#跨文件复用结构类型)。类型导入不执行模块。协程页面中符合条件的同步模块可将 `for … in`、`defer` 和 `try/catch/finally` [编译为 JVM 字节码并生成 DEX](docs/language-runtime/16-execution.md#同步泛型循环)。

同一个 IDE 支持纯 VM 工程、自动 AOT、Java 源码编译、本地 JAR/AAR 及按需导入 Maven 依赖。请先核对工程和依赖的权限。Android 原生资源预览需要 Android 11 及以上系统，清单组件和原生库需安装导出的应用后验证。

**目前仅供内部试用。** 新版 IDE 支持在 Android 8.0 及以上设备运行工程、签名并导出可独立安装的 APK。一个安装包已包含打包器和 Lite、AndroidX、Material 三档运行时模板。已发布的 [Legacy 77](#neluaj-77-legacy) 仍使用独立 Builder。

**从源码构建。** 安装 JDK 17 和 21、Android SDK Platform 37.2 和 Build Tools 37.0.0。使用 JDK 21 在仓库根目录运行 Gradle。Windows 上将 `bash ./gradlew` 换成 `.\gradlew.bat`。

```sh
bash ./gradlew --no-parallel "-PneluaPhoneD8=${R8_DIR:?}/r8lib.jar" :native-ide:assembleDebug
```

安装 `apps/ide/build/outputs/apk/debug/native-ide-debug.apk`。新建「计数器」工程，打开 `main.lua`，运行后点击按钮查看计数变化。导出应用前先核对 `nelua.json` 的包名，再按[手机开发指南](docs/manual/phone-project.md)操作。

- 试运行和打包进程共享 IDE 的 Android 权限，只运行可信工程。五个内置模板均开启 Java 访问和实验性主线程界面。
- 开发版[原生列表示例](tests/runtime/pipeline/ProbeL4/main.lua)演示 Android 控件、属性、重载和监听器，以及系统返回、工具栏菜单和外部 Activity 结果。
- [异步示例](tests/runtime/pipeline/ProbeL5/main.lua)在等待两项任务时仍可点击按钮。`Task.gather` 保留每项的多返回值。另见[整组超时与主动取消](docs/manual/language.md#用普通监听器启动和取消组合)及[已验范围](docs/language-runtime/06-validation.md#b5-前的压缩点核对)。
- 新版可与 Legacy 并存。迁移 `init.lua` 工程时请先创建副本并核对依赖。旧字节码和部分 API 可能需要调整。
- 构建前将 `R8_DIR` 指向[固定编译器与映射](docs/language-runtime/19-d8-toolchain.md)所在目录。PowerShell 可直接传入 JAR 绝对路径。省略 D8 的构建只用于内部回归，完整 IDE 分发条件仍在核查。

[开发者手册](docs/manual/README.md) · [构建与 APK 校验](docs/language-runtime/09-project-build.md#新版单包) · [发布条件](docs/language-runtime/07-preview.md)

## NeLuaJ+ 77 (Legacy)

以下内容介绍已发布的 Legacy 版及其配套工具。

**NeLuaJ+** 是一个在手机上用 Lua 构建 Android 应用的 IDE，并把 AI 编码代理内建进了开发流程。用 Lua 表声明式写界面、在设备上直接运行，还有一个面向当前工程的智能体，能随你一起读写、打补丁、搜索、运行乃至打包代码。

77 版新增局部变量引用高亮、读写定位和 Lua 表补全，可在设置页调整 Sora 的滚动、光标与缩进。

[更新日志](./CHANGELOG.md) · [发版说明](./docs/legacy/RELEASE_NOTES.md) · [Builder 1.3.4](https://github.com/znzsofficial/NeLuaJ-Builder)

| 安装包 | 适用场景 |
|---|---|
| NeLuaJ+ 本体 | 在 Android 上编写、运行工程。默认使用 Sora，可在「代码 → 切换 · LuaEditor」回退。 |
| Builder | 将工程打包为签名 APK，默认使用已安装的本体作为底包。 |
| Standard Runtime（可选） | 在打包设备上安装，在「Builder → 打包选项 → 底包」中选择。此底包排除了 Sora、Agent 和 MCP 实现。 |

两种底包均要求 API 26 或更高版本。导出的应用可以独立运行。切换编辑器不会移除默认底包中的 IDE 类，详见[底包对照](./docs/legacy/RUNTIME_INVENTORY.md#签名版-77-的底包边界)。

## ✨ 核心亮点

### 编辑与导航

- 从 `require` 或模块成员跳转到定义、查找跨文件引用，再返回原光标位置。
- 在光标旁查看 Lua 模块成员、Java 导入路径、字段、方法和重载参数。点按波浪线查看诊断详情。
- 支持常见源码和配置文件高亮。切换编辑器前自动保存，切换成功后清空撤销历史，保存冲突时保留原编辑器。
- 静态分析使用未保存正文和项目内的有限文件读取。遇到动态路径或有歧义的赋值时可能没有结果。

### 🤖 内建 AI 代理（`mods/agent`）

- **带真实工具的代理循环** —— `AgentTurn` 驱动文件操作、补丁、搜索、布局查询、运行和构建器交接。工具轮数默认不限，可配置上限；完整清单以[工具注册表](./legacy/app/src/main/assets/mods/agent/ToolRegistry.lua)为准。
- **并行读取与任务委托** —— 符合条件的只读工具批量并发；`run_subtask` 同时运行一个隔离子任务。文件变更通常需要确认，可配置工程内自动批准；MCP 工具当前不经确认执行，只连接可信服务器。
- **安全的代码执行** —— 模型生成的 Lua 跑在独立的 `:lua_sandbox` 进程里：无文件系统与 Android 访问、严格超时、白名单 HTTPS 出口；公开网页读取也经加固的只许公网的抓取器。
- **可恢复的文件变更** —— 支持的文件工具由 `ChangeSet` 保存快照，进行 fingerprint 冲突检测和按工程撤销/恢复；多路径恢复失败时尝试回滚，不是整个文件系统的事务，也不能替代备份。
- **上下文自我管理** —— 按模型上下文窗口自动压缩历史、待办计划注入提示词、本地 `SKILL.md` 技能，以及供廉价任务（标题、压缩、轻量子代理）使用的**辅助模型路由**。
- **MCP 支持** —— 经 Streamable HTTP 挂载外部 MCP 服务器，一键 `context7` / `deepwiki` 预设，单服务器连接测试。
- **会话工作台** —— 会话按工程持久化、自动生成标题、按会话的 token 用量、面板内搜索、导出、重新生成 / 编辑重发，以及带表格的 Markdown 渲染。详见 [docs/legacy/AIAgent.md](./docs/legacy/AIAgent.md)。

### ☕ 超越原版 LuaJ 的 Java 互操作

- **行为像 Java 对象的代理** —— 单方法接口直接用函数实现（`Runnable(function() ... end)`）；`luajava.createProxy(...)` 一个代理组合多个接口；`override` 只继承 Java **类**（传入接口会直接报错，应改用 `createProxy`）。被覆写方法的第一个参数是调用原实现的 `superCall`。Java 成员用点调用，冒号会把 `self` 当成额外参数，重载会选错。原始返回值按种类拆箱（`Boolean` / `Character` / `Number`），Lua 返回 `nil` 时变成类型化零值，而不是错误的强制转换。代理默认获得 Java 语义的 `equals` / `hashCode` / `toString`，可安全放进 `HashMap` 等容器。
- **确定性的成员选择** —— 重载评分有歧义时，`luajava.constructor` / `luajava.method` 按精确 public 参数类型选择成员；自动数值评分基于完整 64 位 Lua 整数判断范围，`byte` / `short` / `char` / `int` 重载按值而非截断结果胜出。
- **Kotlin 优先的桥接，不依赖 kotlin-reflect** —— `luajava.kotlinObject` / `luajava.kotlinCompanion` 访问 Kotlin `object` 与 companion 单例；`@JvmStatic` 成员可从 `bindClass` 直接调用。Java 与 Kotlin 成员统一使用点调用。
- **集合是一等公民** —— `luajava.iterate` 支持数组、`Map`、`Iterable` / `Iterator` 与 Kotlin `Sequence` 的泛型 `for` 遍历；`#` 对 Map 和所有集合生效；`luajava.toTable` / `toList` / `toSet` / `toMap` 在 Lua 表与 Java 容器间转换。
- **插件安全的动态加载** —— `loadDex` / `loadJar` 的类经 loader 感知缓存解析（`JavaClass` 以 `Class<?>` 为键、弱引用持有，loader 变更时失效包缓存），不同 `DexClassLoader` 的同名类相互独立，卸载的工程可被正常回收。
- **桥接层在项目源码内维护** —— 关键 `org.luaj.lib.jse` 桥接类在构建时由项目源码接管，UTF-8 正确的字符串内部实现、协程驱动的 `xTask`，均有本地单元测试回归。详见 [docs/legacy/LuaJRuntime.md](./docs/legacy/LuaJRuntime.md)。

```lua
import "java.lang.Runnable"
import "java.util.ArrayList"

-- 单方法接口用普通函数实现
local r = Runnable(function() print("run") end)

-- 继承 Java 类；superCall 调用原实现
local List = ArrayList.override {
  add = function(superCall, v)
    print("add:", v)
    return superCall(v)
  end,
}

-- 泛型 for 遍历 Java 容器
local items = ArrayList()
items.add("Hello")
for i, item in luajava.iterate(items) do
  print(i, item)
end
```

### 🧪 工程化

- `pwsh -File tests/run_tests.ps1` 自动发现桌面 Lua 套件，JVM 单测通过 Gradle 运行。数量以运行输出为准，不在 README 手写；详见[测试说明](./tests/README.md)。
- CI 执行文档/runner 检查、Lua 和 JVM 测试、运行时 JAR 接管校验及 Debug/Release 构建。构建通过不等于 Android 渲染或生命周期已经验收。

### 首页与工程工作流

按应用名、目录名或包名搜索工程，从实际打开记录继续开发，打开已有工程目录，或创建工程后进入 `main.lua`。会话列表读取元数据并按工程跳转；首页按可用宽度切换原生底栏与导航轨。见[首页指南](./legacy/app/src/main/assets/res/doc/home_zh.html)及[实现边界](./docs/legacy/HOME.md)。

## 🛠️ 快速开始

使用 JDK 17 和仓库内 Gradle wrapper。当前源码以 Android SDK 37.2 编译、target API 33，设备最低支持 API 26，三者含义不同；Android Studio 需兼容仓库锁定的插件版本。环境、验证、版本号与签名边界见[构建说明](./docs/legacy/BUILDING.md)。

```bash
git clone https://github.com/znzsofficial/NeLuaJ.git
cd NeLuaJ
chmod +x gradlew
./gradlew :app:assembleDebug
```

要把 Lua 工程打包成独立 APK，请使用配套构建器：[NeLuaJ-Builder](https://github.com/znzsofficial/NeLuaJ-Builder)。IDE ⇄ 构建器的交接协议见 [docs/legacy/BuilderHandoff.md](./docs/legacy/BuilderHandoff.md)。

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
    text = "点我",
    onClick = function()
      print("Clicked!")
    end,
  },
}

activity.setContentView(loadlayout(layout))
```

Lua 运行时保留了熟悉的声明式开发体验——`loadlayout`、`luajava` 桥接、`task` / `thread` / `timer`、`okHttp`、`json`、动态 dex 加载——文档见 [docs/legacy/LuaJRuntime.md](./docs/legacy/LuaJRuntime.md)、[docs/legacy/LuaActivity.md](./docs/legacy/LuaActivity.md) 与 [docs/legacy/LuaLayout.md](./docs/legacy/LuaLayout.md)。

## 📚 文档

- **先从这里开始：**[文档总索引](./docs/README.md) · [源码构建](./docs/legacy/BUILDING.md)。
- **使用 IDE / 编写 Lua 应用：**[首页指南](./legacy/app/src/main/assets/res/doc/home_zh.html) · [应用内 API 文档目录](./legacy/app/src/main/assets/res/doc/agent_docs.md)。
- **维护项目：**[维护约束](./docs/legacy/MAINTENANCE.md) · [测试说明](./tests/README.md) · [设备验收](./docs/legacy/HOME_VALIDATION.md)。
- **实现说明：**[首页与编辑器](./docs/legacy/HOME.md) · [Agent](./docs/legacy/AIAgent.md) · [运行时](./docs/legacy/LuaJRuntime.md) · [Activity](./docs/legacy/LuaActivity.md) · [布局](./docs/legacy/LuaLayout.md) · [构建器交接](./docs/legacy/BuilderHandoff.md)。
- **历史背景：**[历史设计与记录](./docs/legacy/README.md#历史设计与记录)，不作为当前能力保证。

新版 IDE 的「参考」用原生控件显示[六本离线手册](./docs/manual/README.md)。以上 Legacy 指南按目录提供中英文版本，可在旧版帮助页或本地浏览器阅读 HTML。

`tests/bench_override.lua` 是仅真机可运行的 override/dx 基准。桌面 JVM 能生成 dex 字节，但不能加载。

## 📄 许可证

本项目基于 [Apache License 2.0](LICENSE) 开源。Sora Editor 0.24.7 采用 [LGPL 2.1 或后续版本](./ide/sora/src/main/assets/Sora-LICENSE.txt)。本体及使用本体底包的成品参见[源码和替换说明](./ide/sora/src/main/assets/Sora-NOTICE.txt)。

---
**注**：项目处于活跃开发中，API 可能随版本变化；请以源码与上述文档为准。
