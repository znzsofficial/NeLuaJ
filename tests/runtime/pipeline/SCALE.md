# Android 14 低内存工程验收

在仓库根目录运行（Python 3.8+ 标准库，保留同目录的 Probe26）：

```powershell
python -B tests/runtime/pipeline/generate_scale.py D:/NeLuaJ-Test/scale-01
```

输出目录必须不存在。每档生成 Auto、Vm 两份独立包名的工程目录及各自的 ZIP，逐个导入 ZIP。控制台给出实际字节数。Auto 省略 `jvmModules`，Vm 写入 `[]`。同档 Lua 源码一致，校验函数取自 Probe26。

| 档位 | Lua 总数（含布局） | 64 KiB 文本资产 | 最长 Lua | 预期 |
| --- | ---: | ---: | ---: | --- |
| Medium | 32 | 8（512 KiB） | 约 64 KiB | Accepted 406 |
| Large | 120 | 64（4 MiB） | 约 120 KiB | Accepted 6786 |
| Over | 129 | 64（4 MiB） | 约 120 KiB | 拒绝：Lua 模块超过 128 个 |

1. 中、大档打开 `stock/shop001.lua`，滚到末尾。长文件用注释控制字节数，重点测读取、编辑与快照。预览 `res/layout/main.lua`，检查字符串资源显示对应工程名。
2. 带 D8 的 IDE 内置运行，空输入点 Check 得 `Required`，输入 Alice 再点得上表结果。`total.lua` 静态加载所有门店并求和。将首店末行 `return 1` 改成 `return 2`，保存重跑应多 1；恢复并保存后再打包。
3. 核对运行与打包报告：Auto 预期仅 `validate.lua` 进入 DEX，Vm 全走 VM。安装独立 APK，强停 IDE 后复查标题和两次 Check。记录耗时、闪退或无响应情况。
4. Over 仅模块数越界，单文件仍小于 128 KiB，Lua 合计小于 2 MiB。ZIP 导入应拒绝且不留下可打开的残缺工程；若直接放入工程目录，检查或运行时应拒绝。随后重开 Medium 确认仍能运行。
