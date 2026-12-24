package com.nekolaska.ide

import java.util.zip.ZipFile

/** Read the installed IDE's own resources, including notices outside assets/. */
internal class ThirdPartyNotice(val title: String, val text: String) {
    companion object {
        fun read(apk: String): List<ThirdPartyNotice> = ZipFile(apk).use { zip ->
            fun original(path: String): String {
                val entry = zip.getEntry(path)
                if (entry == null || entry.size <= 0) return "此安装包缺少声明文件 $path"
                return zip.getInputStream(entry).bufferedReader().use { it.readText() }
            }
            buildList {
                add(ThirdPartyNotice("Sora 编辑器声明与源码", original("assets/Sora-NOTICE.txt")))
                add(ThirdPartyNotice("Sora 编辑器许可", original("assets/Sora-LICENSE.txt")))
                add(ThirdPartyNotice("luajvm", original("META-INF/LICENSE-luajvm.txt")))
                add(ThirdPartyNotice("Lua", original("META-INF/LICENSE-lua.txt")))
                add(ThirdPartyNotice("运行时与平台组件", original("META-INF/NeLua-Platform-NOTICE.txt")))
                add(ThirdPartyNotice("打包与签名组件", original("assets/PackUi-NOTICE.txt")))
                add(ThirdPartyNotice("运行时与打包组件的 Apache 2.0 许可", original("META-INF/NeLua-Apache-2.0.txt")))
                add(ThirdPartyNotice("旧实验密钥读取（OpenJDK）", original("META-INF/NeLua-OpenJDK-KeyProtector-LICENSE.txt")))
                val d8 = "assets/D8-LICENSE.txt"
                if (zip.getEntry(d8) != null || zip.getEntry("r8-version.properties") != null ||
                    zip.getEntry("nelua-platform.zip") != null) {
                    add(ThirdPartyNotice("D8 编译工具与随附库", original(d8)))
                    add(ThirdPartyNotice("R8 上游制品与依赖来源", original("nelua-notices/R8-libraries.txt")))
                    add(ThirdPartyNotice("Protocol Buffers", original("nelua-notices/Protobuf.txt")))
                    add(ThirdPartyNotice("ASM 字节码生成库", original("nelua-notices/ASM.txt")))
                    add(ThirdPartyNotice("ECJ 编译器与源码", original("nelua-notices/ECJ.txt")))
                }
            }
        }
    }
}
