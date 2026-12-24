# 内置打包器

构建、协议与隔离验证见[单包构建](../../docs/language-runtime/09-project-build.md#新版单包)。
该模块只供原生 IDE 消费。运行进程与打包进程共用 UID，进程隔离不能代替签名权限边界。不要把用户私钥或口令放进工程和快照。

源码从 NeLuaJ+Builder 的 legacy/app/src/nelua、shared、vmOnly 和 neluaTest 迁入。下列两份二进制沿用该仓 app/libs 中的文件，未升级。发行前需复核来源、修改和许可，尤其是 apksig 中的扩展签名类。

| 文件 | SHA-256 |
| --- | --- |
| apksig.jar | 9d322e41741475e706172d3bb5f618bb208c72cd808ad45dd62b8c9b228bfe23 |
| ARSCLib-1.4.0.jar | 828d7f64ce61c9e67d2f627c3e47c5ec36a9539862f906c0c3af9cd835e04f82 |
