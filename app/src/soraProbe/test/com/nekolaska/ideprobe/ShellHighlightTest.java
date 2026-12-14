package com.nekolaska.ideprobe;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;

import static org.junit.Assert.*;

public class ShellHighlightTest {
    private static void check(String ext, String text, String... expected) {
        var actual = new ArrayList<String>();
        for (var token : FileHighlight.scan(ext, text, () -> false)) {
            actual.add(token.getKind() + ":" + text.substring(token.getStart(), token.getEnd()));
        }
        assertEquals(Arrays.asList(expected), actual);
    }

    @Test public void shellCommentsNeedWordBoundaryAndQuotesAreOpaque() {
        check("sh", "#!/bin/sh\r\necho a#b \\#x '#😀' \"\\\"#\" $HOME ${name} $# $1 # end",
                "COMMENT:#!/bin/sh", "KEYWORD:echo", "STRING:'#😀'", "STRING:\"\\\"#\"",
                "FUNCTION:$HOME", "FUNCTION:${name}", "FUNCTION:$#", "FUNCTION:$1", "COMMENT:# end");
    }

    @Test public void batchCommentsStartCommandsAndWordsIgnoreCase() {
        check("bat", "@REM 😀\r\n ::说明\rEcHo rem \"%PATH%\" %TEMP% !name! %1 & rem done",
                "COMMENT:REM 😀", "COMMENT:::说明", "KEYWORD:EcHo", "STRING:\"%PATH%\"",
                "FUNCTION:%TEMP%", "FUNCTION:!name!", "FUNCTION:%1", "OPERATOR:&", "COMMENT:rem done");
    }

    @Test public void incompleteBuffersRemainBounded() {
        check("sh", "if 'open\n# text", "KEYWORD:if", "STRING:'open\n# text");
        check("bat", "\"open\n@echo %bad", "STRING:\"open", "KEYWORD:echo");
        int[] polls = {0};
        assertTrue(FileHighlight.scan("sh", "echo #" + "z".repeat(30_000), () -> ++polls[0] > 8).isEmpty());
        assertTrue(polls[0] > 8);
    }
}
