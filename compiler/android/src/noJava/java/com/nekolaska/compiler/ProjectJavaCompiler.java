package com.nekolaska.compiler;

import java.io.IOException;
import java.util.Map;
import java.util.function.BooleanSupplier;

final class ProjectJavaCompiler {
    static Map<String,byte[]> compile(Map<String,byte[]> sources, Map<String,byte[]> dependencies,
                                      BooleanSupplier cancelled) throws IOException {
        throw new IOException("当前 IDE 未安装 Java 源码编译器");
    }

}
