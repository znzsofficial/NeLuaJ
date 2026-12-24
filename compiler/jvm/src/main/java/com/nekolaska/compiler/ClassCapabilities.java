package com.nekolaska.compiler;

import org.luajvm.compiler.Lexer;
import java.nio.charset.StandardCharsets;

/** Shared limits and supported operations. Policy can inspect these without an ASM writer. */
final class ClassCapabilities {
    private ClassCapabilities() {}

    static final int MAX_TUPLE = 128;
    static final int MAX_FUNCTIONS = 256;
    static final int MAX_TEXT = 65535 / 3;
    static final int MAX_LINE = 65535;

    static boolean supportsHost(String name) {
        return "java".equals(name) || "json".equals(name) || "error".equals(name)
                || com.nekolaska.language.ApplicationNames.INSTANCE.getStandard().contains(name);
    }

    static String comparison(String op) {
        return switch (op) {
            case "==", "~=" -> "equalObj";
            case "<", ">" -> "lessThan";
            case "<=", ">=" -> "lessEqual";
            default -> null;
        };
    }

    static String operationName(String op) {
        return switch (op) {
            case "+" -> "ADD";
            case "-" -> "SUB";
            case "*" -> "MUL";
            case "/" -> "DIV";
            case "//" -> "IDIV";
            case "%" -> "MOD";
            case "^" -> "POW";
            case ".." -> "CONCAT";
            case "&" -> "BAND";
            case "|" -> "BOR";
            case "~" -> "BXOR";
            case "<<" -> "SHL";
            case ">>" -> "SHR";
            default -> null;
        };
    }

    static Lexer literalLexer(String raw) {
        byte[] bytes = raw.getBytes(StandardCharsets.UTF_8);
        var lexer = new Lexer(bytes, 0, bytes.length, false, "@constant", true);
        lexer.nextToken();
        return lexer;
    }
}
