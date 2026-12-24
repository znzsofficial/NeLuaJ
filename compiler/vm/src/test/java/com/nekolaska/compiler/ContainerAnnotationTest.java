package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering;
import org.junit.Test;
import org.luajvm.lib.ApplicationLibraries;

import static org.junit.Assert.*;

public class ContainerAnnotationTest {
    private static void compare(String source) {
        String plain = source.replace(": Map<String, Int[]>", "")
                .replace(": Map<String, Int>", "").replace(": Int[]", "");
        assertNotEquals(source, plain);
        BackendParity.compareWithHost("mixed.lua", source,
                g -> g.runGuarded(() -> ApplicationLibraries.installPage(g)),
                (g, name, code) -> BackendParity.DIRECT.run(g, name, plain),
                BackendParity.DIRECT,
                (g, name, code) -> new DynamicClassTest.Loader().run(g, code));
    }

    @Test public void erasureKeepsOriginalLinesAndUtf16Offsets() {
        String source = """
                -- 😀
                local function keep(rows: Map<String, Map<String, Int[]>>): Map<String, Map<String, Int[]>>
                    return rows
                end
                local empty: Map<String, Map<String, Int[]>> = {}
                return keep(empty)
                """.replace("\n", "\r\n");
        var result = LuaLocalLowering.INSTANCE.lower(source, LuaLocalLowering.Dialect.APPLICATION);
        assertEquals(String.valueOf(result.getIssue()), LuaLocalLowering.Status.OK, result.getStatus());
        String code = result.getCode();
        assertNotNull(code);
        assertFalse(code, code.contains(":") || code.contains("Map") || code.contains("Int") || code.contains("[]"));
        int offset = code.lastIndexOf("return");
        assertEquals(Integer.valueOf(source.lastIndexOf("return")), result.originalOffset(offset));
        assertEquals(5, code.substring(0, offset).chars().filter(c -> c == '\n').count());
        assertEquals(Integer.valueOf(6), result.originalLine(6));
    }

    @Test public void nestedParametersAndReturnsKeepTableIdentityAndAliases() {
        compare("""
                --!nelua
                local function put(rows: Map<String, Int[]>, row: Int[]): Map<String, Int[]>
                    rows['a'] = row
                    return rows
                end
                local function get(rows: Map<String, Int[]>): Int[]
                    local fallback: Int[] = {}
                    return rows['a'] ?? fallback
                end
                local rows: Map<String, Int[]> = {}
                local row: Int[] = {4, 5}
                local same = put(rows, row)
                local alias = get(same)
                alias[2] = 9
                assert(same == rows and alias == row)
                assert(type(rows) == 'table' and type(row) == 'table')
                assert((row[2] ?? 0) == 9)
                return #row, row[2] ?? 0, row[3] ?? -1
                """);
    }

    @Test public void nilDeletesKeysAndIpairsStopsAtFirstHole() {
        compare("""
                local xs: Int[] = {3, 5, 7}
                local scores: Map<String, Int> = {a=2, b=4, c=8}
                xs[2] = nil
                scores['b'] = nil
                local prefix, total, count = 0, 0, 0
                for i, v in ipairs(xs) do prefix = prefix + i * v end
                for k, v in pairs(scores) do
                    assert(k ~= 'b')
                    count = count + 1
                    total = total + v
                end
                assert(prefix == 3 and count == 2 and total == 10)
                assert(xs[2] == nil and scores['b'] == nil)
                return prefix, count, total, xs[3] ?? 0, scores['b'] ?? -1
                """);
    }

    @Test public void tailCallPreservesInteriorAndTrailingNilResults() {
        compare("""
                local function unpackValues(xs: Int[], scores: Map<String, Int>)
                    return xs[1] ?? 0, nil, scores['a'] ?? 0, nil
                end
                local xs: Int[] = {11}
                local scores: Map<String, Int> = {a=13}
                assert(select('#', unpackValues(xs, scores)) == 4)
                local a, b, c, d = unpackValues(xs, scores)
                assert(a == 11 and b == nil and c == 13 and d == nil)
                return unpackValues(xs, scores)
                """);
    }
}
