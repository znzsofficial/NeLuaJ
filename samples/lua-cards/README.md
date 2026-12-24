# Lua 卡片

## 手机工程

将 [phone 目录](phone/nelua.json) 的内容作为工程根目录，`nelua.json` 和 `main.lua` 放在同一级。内置运行和 Builder 默认直接编译同一组模块。主界面使用声明式布局、主题和日夜色值，目录从 `pages.catalog` 打开。题库由 `asset.read` 读取，按题目名称保存掌握状态。只有点击在线按钮才会请求 `endpoints.index`。版本号解析使用 Lua 文本函数，无需启用 Java 权限。

回归时从空存储开始，翻面、标记掌握、打开目录、选第二题，再进入目录返回。切换系统夜间模式后确认当前题目和进度，尝试在线请求、取消和重试。独立安装的应用应从自己的存储起步，重新打开后恢复它自己的进度。内置运行与导出包共用宿主行为，存储互相隔离。

## 原生按钮与 Java 混编

[翻卡工程](mixed/phone/nelua.json)沿用题库的「条件判断」。把 `mixed/phone` 作为工程根目录，在支持 Java 编译的开发版 IDE 中打开 [main.lua](mixed/phone/main.lua)。核对源码后信任并运行。点题目查看答案，再点一次回到题目。此例无需联网或读写存储。

Lua 创建原生 `Button` 并提供题面与答案。[Card.java](mixed/phone/java/cards/Card.java) 保存当前正反面，[Flip.java](mixed/phone/java/cards/Flip.java) 绑定匿名监听器。每个按钮只持有自己的卡片状态。

对照时只替换工程内 `java/cards/Flip.java` 的内容。工程外另存[默认接口方法](mixed/variants/default/Flip.java)、[Lambda](mixed/variants/lambda/Flip.java)、[方法引用](mixed/variants/reference/Flip.java)。后两种需要支持 Java 8 脱糖的新版混编开发包。四份源码声明同一个类，不要一起放进工程。原有 `phone` 工程仍可在不开启 Java 权限时使用。

### 八题版与第三方依赖

八题版沿用同一工程身份，使用[原题库](src/main/data/cards.tsv)、[Lua 布局](mixed/deck/main.lua)、[Deck.java](mixed/deck/java/cards/Deck.java) 和方法引用版 Flip。题库是随包提供的约 1 KiB 小文件，由 Java 在页面初始化时从 `R.raw.cards` 读取。Commons CSV 解析制表符，CircleImageView 显示状态。点题目翻面，点「下一题」切题，最后一题显示绿色圆点，再点回到第一题。大文件需改为后台读取。

在仓库根目录用 PowerShell 7 执行下列命令。本地 `libs` 目录需先准备 [Commons CSV 1.10.0](https://repo.maven.apache.org/maven2/org/apache/commons/commons-csv/1.10.0/commons-csv-1.10.0.jar) 与 [CircleImageView 3.1.0](https://repo.maven.apache.org/maven2/de/hdodenhof/circleimageview/3.1.0/circleimageview-3.1.0.aar)。[组装脚本](mixed/prepare-deck.ps1) 离线核对两份 SHA-256，只创建新目录。将生成目录作为工程根目录，使用支持依赖 Lambda 脱糖的混编开发包。第三方二进制不随样例提供；分发前另行核对许可与声明，特别是 AAR 的许可文本。

```powershell
./samples/lua-cards/mixed/prepare-deck.ps1 -CsvJar ./libs/commons-csv-1.10.0.jar -CircleAar ./libs/circleimageview-3.1.0.aar -Destination ./build/LuaFlipDeck
```

## Android 专用宿主对照

八张离线学习卡支持翻面、前后切换和恢复进度。点“标为掌握”记录当前题，再点一次撤销。目录显示题目、当前项和已掌握数。点题目返回学习页并切换卡片，直接返回保留原卡片和正反面。点击“在线一题”才访问 [Lua 官方下载目录](https://www.lua.org/ftp/)，按数字比较正式三段版本号，生成一道版本题。在线卡不修改本地进度，上一张或下一张可返回本地。读取期间可以取消。网络失败和目录变化会显示提示，保留已打开的卡片。

- [main.lua](src/main/assets/main.lua) 控制翻面、请求、取消和过期结果丢弃。`generation += 1` 经过自研前端展开。
- [ui.lua](src/main/assets/ui.lua) 用[通用控件接口](../../runtime/host/src/android/java/com/nekolaska/ui/LuaUi.java) 创建滚动页、容器、文本、按钮和进度条，设置样式、绑定事件并挂载。所有 Android 控件由主线程持有。
- [catalog.lua](src/main/assets/catalog.lua) 用可回收行的原生 ListView 展示目录。目录和学习页使用不同的 Lua 状态。子页只向父页返回从 1 开始的题号，题库与偏好由应用级存储队列串行访问。题名作为掌握记录的键，修改题名会使原记录不再匹配。当前卡片位置仍按序号保存。
- [study.deck](src/main/assets/study/deck.lua) 保存页内共享 Table，通过 await 读取[题库](src/main/data/cards.tsv)和保存进度。退出不会撤销已开始的偏好写入。
- [CardsApplication](src/main/java/com/nekolaska/cards/CardsApplication.java) 提供题库摘要、单题和分页查询。[CardsActivity](src/main/java/com/nekolaska/cards/CardsActivity.java) 在[通用宿主](../../runtime/host/README.md#android-页面)上登记目录路由和 HTTP 地址，显式启用受信任 Java 调用。main.lua 通过签名调用 [VersionIndex](src/main/java/com/nekolaska/cards/VersionIndex.java) 解析正文。网络内容仅作数据处理。
- 目录按每页四条请求，先加载当前题所在页。分页偏移从零开始，点选题号从一开始。加载失败时点击进度文字重试。

编译时通过 [APPLICATION 方言](../../compiler/vm/README.md#应用模块编译) 检查四个模块及静态依赖，保留目录结构输出调试字节码。APK 的应用资源包含四份预编译模块、编译器生成的 modules.list 和题库。候选 VM 执行随包字节码。没有外部代码加载入口，不依赖 IDE 或 Builder。

## 构建和验证

日常修改可先执行 `./tools/with-test-temp.ps1 ./gradlew.bat :runtime-host:test`。[跨页回归](../../runtime/host/src/test/java/com/nekolaska/modules/StudyFlowTest.java) 在 JVM 加载实际应用字节码，以替身模拟控件与存储，验证进入目录、选择返回、重复回复、保存失败后仍可翻面。原生控件、真实点击和页面释放由设备脚本覆盖。

在仓库根目录使用 JDK 21、SDK 37.2 和[固定上游检出及 ASM 缓存](../../tests/README.md#独立-art-取样)。HostBundle 不需要 Class 后端测试夹具。每次选择新输出路径。最后一步只在已有、已启动的临时只读 NeLuaJ_UI 模拟器执行。测试脚本拒绝同包覆盖。

```powershell
$d = 'D:/NeLuaJ-Test/cardsNext'
New-Item -ItemType Directory -Path $d
./tools/with-test-temp.ps1 pwsh -NoProfile -File tests/runtime/art/build.ps1 -Checkout D:/NeLuaJ-Test/runtimeA/luajvm -Sdk D:/Programs/AndroidSDK -OutputJar "$d/host.jar" -HostBundle
./tools/with-test-temp.ps1 ./gradlew.bat --offline --no-parallel "-PneluaHostJar=$d/host.jar" :lua-cards:assembleDebug :lua-cards:assembleMinified :lua-cards:assembleFixture
./tools/with-test-temp.ps1 pwsh -NoProfile -File samples/lua-cards/verify.ps1 -Serial emulator-5580 -Sdk D:/Programs/AndroidSDK -Evidence "$d/device" -WithFixture
```

[验证脚本](verify.ps1) 保存安装前包状态、安装哈希、UI 层次和生命周期日志。三版均使用调试密钥，包名和存储独立。Debug 与 minified 使用 HTTPS，fixture 为独立 R8 测试包，只访问回环地址。启用 WithFixture 需本机 Python 3。脚本通过 adb reverse 临时映射设备端口 18731 到[回环服务](fixture.py)，验证错误、取消、重试和退出后清理。入口应用的 [R8 规则](cards.pro) 保留线程服务、通用控件接口和 VersionIndex 的静态方法。minified 另核对滑动到末页、点选和强停后恢复。新增 Java API 时需同步检查压缩版。
