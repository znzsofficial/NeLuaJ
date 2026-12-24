# 单文件重跑对照

[交互工程](Project/main.lua)只用于**全新、只读、可丢弃的 Android 16 x86_64 NeLuaJ_UI 模拟器**。脚本会修改显示、键盘和日志设置，强停测试 IDE 并替换夹具里的配置和依赖。禁止用于日常设备。使用 [交接环境](../../../../docs/HANDOFF.md#本机环境)的专用 ADB 5068、emulator-5576、420 dpi、1536 MiB 和已构建的 Hybrid IDE Debug。等待开机，设置 ANDROID_HOME，从仓库根目录执行，证据目录必须不存在。运行后关闭模拟器，放弃本次只读覆盖层。

```powershell
$out = "D:/NeLuaJ-Test/rerun-$([guid]::NewGuid())"
$steps = @(
    'setup','first','AA1','AA2','edit','B-vm','undo','revert','resource','missing','restored','open','cold',
    'mode:auto','auto1','auto2','edit','B-auto','undo','auto3',
    'mode:async','async1','async2','mode:explicit','explicit1','explicit2','edit','B-explicit','undo','explicit3',
    'tap:更多操作','tap:运行和打包输出','report:explicit','explicit4',
    'mode:auto','auto4','auto5','tap:更多操作','tap:运行和打包输出','report:auto',
    'mode:vm','vm4','vm5','vm6','vm7','mode:auto','auto6','C-auto','mode:explicit','explicit5','C-explicit','off'
)
& ./tools/with-test-temp.ps1 python -X utf8 tests/runtime/art/rerun/measure.py $out @steps
if ($LASTEXITCODE) { throw '检查末次样本，保留现场' }
& ./tools/with-test-temp.ps1 python -X utf8 tests/runtime/art/rerun/results.py $out | Set-Content -Encoding utf8 "$out/results.csv"
```

`edit` 在 marker.lua 行尾输入 2（1 → 12），切回 main.lua，`undo` 用编辑器撤销。A/B 验证非当前草稿，C 在磁盘改变选编目标并恢复。`mode:` 会重启进程；显式编译使用协程页，与 `async` 配对。`auto.xml`、`explicit.xml` 应各有 `DEX  label.lua`。不关信任提示，单计确认耗时。不要跨进程比较命中率。

CSV 时间单位 ms。`frame`、`click` 分别到内容帧提交回调、真实点击处理器设置文字后，扣除 `prompt`。`click` 含主机取日志和发送输入的延时。`injectToClick` 从设备发送输入前取 uptime 起算，精度 10 ms；`nextFrame` 取回调后首个有效标志为 0 的绘制帧完成时间差，无可信结束时间留空。仅限本次 uptime 与 realtime 同步、无休眠的模拟器。屏幕结果另查 XML；这些时间都不能证明物理屏幕呈现时刻。`editToRun` 包含自动化切标签与查控件。RSS 为点击后单点。原始事件和单位见 [RunBench](../../../../runtime/runner-shared/src/main/java/com/nekolaska/runner/RunBench.java)。
