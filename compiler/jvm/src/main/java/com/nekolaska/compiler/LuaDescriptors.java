package com.nekolaska.compiler;

/** Runtime names and descriptors shared by the JVM instruction writers. */
final class LuaDescriptors {
    private LuaDescriptors() {}
    static final String CORE = "org/luajvm/core/", VM = "org/luajvm/vm/";
    static final String VALUE = CORE + "LuaValue", V = "L" + VALUE + ";";
    static final String ARGS = CORE + "Varargs", A = "L" + ARGS + ";";
    static final String GLOBALS = CORE + "Globals";
}
