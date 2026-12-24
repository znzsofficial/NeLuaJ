# LuaJC 与 NeLua 动态 Class 后端

[执行决策](16-execution.md) · [编译器](05-compiler.md) · 2026-12-17 第二十一批源码对照

**建议先测小参数调用的分配成本，再考虑只读捕获。** 两项都保留现有运行时入口和 VM 对照测试。下文依据 LuaJ v3.0.2 源码和仓内 [DynamicClassEmitter](../../compiler/jvm/src/main/java/com/nekolaska/compiler/DynamicClassEmitter.java)，未跑性能测试。

## 调用约定

LuaJC 的 [JavaGen](https://github.com/luaj/luaj/blob/6694c375c9b887940493751f6fd26f3ad9a55691/src/jse/org/luaj/vm2/luajc/JavaGen.java#L52-L62) 为子原型递归生成类。[JavaBuilder](https://github.com/luaj/luaj/blob/6694c375c9b887940493751f6fd26f3ad9a55691/src/jse/org/luaj/vm2/luajc/JavaBuilder.java#L175-L190) 按形参数量选基类，变参、尾调用、开放或多值返回会要求通用入口。另一个判断发生在 [OP_CALL](https://github.com/luaj/luaj/blob/6694c375c9b887940493751f6fd26f3ad9a55691/src/jse/org/luaj/vm2/luajc/JavaGen.java#L238-L275)。实参固定为 0～3 个且结果丢弃或只取一个时走 `call`，其余走 `invoke`。即使只取一个结果，末位展开的实参仍需通用路径。

NeLua 在同一类中用函数编号分派到 `fnN`，统一传入 Globals、Varargs 和捕获数组。调用点由 `tuple` 组参，`Results.OPEN` 保留结果串。建议先统计固定实参与展开实参的比例、每次分配和 DEX 增量。若收益明确，在运行时试验小参数重载，用 `f(g())`、`f((g()))` 和尾随 nil 校验参数个数。

## 捕获与控制流

LuaJC 由 [ProtoInfo](https://github.com/luaj/luaj/blob/6694c375c9b887940493751f6fd26f3ad9a55691/src/jse/org/luaj/vm2/luajc/ProtoInfo.java#L39-L53) 从指令划分基本块并筛出可达块，结合[变量版本](https://github.com/luaj/luaj/blob/6694c375c9b887940493751f6fd26f3ad9a55691/src/jse/org/luaj/vm2/luajc/UpvalInfo.java#L19-L34)和[子函数写入](https://github.com/luaj/luaj/blob/6694c375c9b887940493751f6fd26f3ad9a55691/src/jse/org/luaj/vm2/luajc/ProtoInfo.java#L424-L438)决定[捕获字段类型](https://github.com/luaj/luaj/blob/6694c375c9b887940493751f6fd26f3ad9a55691/src/jse/org/luaj/vm2/luajc/JavaBuilder.java#L199-L206)。只读绑定可直接保存值，可写绑定共享引用。

NeLua 从 `FlowGraph` 的跳转目标生成标签。捕获变量在声明时分配单槽 LuaTable，数值循环每轮重新分配，沿用 VM 的 GC 遍历和写屏障。若改为直接保存值，需证明捕获时已初始化，之后所有可达路径及内层闭包都不会重绑定，并保证 GC 能遍历该值。用递归局部函数、兄弟闭包共享写入和跨轮闭包配合 continue 验证。同步泛型 for 由 GenericFor 保存迭代状态，退出或异常时按嵌套顺序关闭第四值。

## 动态语义

LuaJC 的 [JavaBuilder](https://github.com/luaj/luaj/blob/6694c375c9b887940493751f6fd26f3ad9a55691/src/jse/org/luaj/vm2/luajc/JavaBuilder.java#L510-L560) 把索引和算术交给 LuaValue。NeLua 的 [LuaCall](../../runtime/core/src/main/java/org/luajvm/vm/LuaCall.java) 在实参求值后解析 `__call` 链，[LuaArith](../../runtime/core/src/main/java/org/luajvm/vm/LuaArith.java) 在直接计算失败时依次查左右操作数的元方法。优化时保留这两个入口。用实参改写 `__call`、实参替换已取出的方法和仅右侧定义 `__add` 的用例，对比 VM 与 Class 的副作用顺序、返回值和错误位置。
