package com.nekolaska.host;

import org.junit.Test;
import static org.junit.Assert.*;

public class PageRowsTest {
    @Test public void copiesColumnsAndReusedRowsAndMaterializesFreshTables() {
        String[] fields = {"id"};
        Object[] scratch = {0};
        PageRows page = new PageRows(6, 4, 4, fields, index -> {
            scratch[0] = index;
            return scratch;
        });
        fields[0] = "changed";
        scratch[0] = 99;
        var first = page.toTable();
        assertEquals(4, first.get(1).get("id").checkint());
        assertEquals(5, first.get(2).get("id").checkint());
        assertTrue(first.get(3).isnil());
        assertNotSame(first.get(1), page.toTable().get(1));
    }

    @Test public void emptyTailAndInvalidBoundsDoNotReadRows() {
        String[] names = {"id"};
        java.util.function.IntFunction<Object[]> invalid = index -> { throw new AssertionError(index); };
        assertTrue(new PageRows(4, 4, 1, names, invalid).toTable().get(1).isnil());
        assertThrows(IllegalArgumentException.class, () -> new PageRows(4, Long.MAX_VALUE, 1, names, invalid));
        assertThrows(IllegalArgumentException.class, () -> new PageRows(4, 0, 129, names, invalid));
        assertThrows(IllegalArgumentException.class, () -> new PageRows(4, 0, 1, new String[]{"id","id"}, invalid));
    }

    @Test public void rejectsObjectsAndCountsTextAcrossRows() {
        String[] fields = {"value"};
        assertThrows(IllegalArgumentException.class, () ->
                new PageRows(1, 0, 1, fields, i -> new Object[]{new Object()}));
        String text = "a".repeat(65537);
        assertThrows(IllegalArgumentException.class, () ->
                new PageRows(2, 0, 2, fields, i -> new Object[]{text}));
    }
}
