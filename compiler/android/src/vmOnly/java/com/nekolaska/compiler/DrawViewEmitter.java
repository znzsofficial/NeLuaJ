package com.nekolaska.compiler;

import java.io.IOException;

final class DrawViewEmitter {
    private DrawViewEmitter() {}

    static byte[] emit(String binaryName) throws IOException {
        throw new IOException("main.lua:1: 生成自定义绘制 View 需要 D8");
    }
}
