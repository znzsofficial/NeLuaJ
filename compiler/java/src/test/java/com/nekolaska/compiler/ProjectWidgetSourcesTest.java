package com.nekolaska.compiler;

import org.junit.Test;

import java.io.IOException;
import java.util.Map;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

/** Compile project sources against the bundled signatures without loading Android classes. */
public class ProjectWidgetSourcesTest {
    private static final String SCREEN_PATH = "java/demo/Screen.java";
    private static final String CONTROLS_PATH = "java/demo/ui/Controls.java";
    private static final String CONTROLS = """
            package demo.ui;
            import android.content.Context;
            import android.widget.Button;
            import java.util.LinkedHashMap;
            import java.util.Map;
            public class Controls {
                public static Map<String, Button> create(Context context) {
                    Map<String, Button> actions = new LinkedHashMap<>();
                    actions.put("save", new Button(context));
                    return actions;
                }
            }
            """;
    private static final String SCREEN = """
            package demo;
            import android.app.Activity;
            import android.widget.*;
            import demo.ui.Controls;
            import java.util.*;
            public class Screen {
                public static LinearLayout build(Activity activity) {
                    LinearLayout root = new LinearLayout(activity);
                    root.setOrientation(LinearLayout.VERTICAL);
                    Map<String, Button> actions = Controls.create(activity);
                    List<TextView> rows = new ArrayList<>();
                    rows.add(new TextView(activity));
                    rows.addAll(actions.values());
                    for (Map.Entry<String, Button> entry : actions.entrySet()) {
                        entry.getValue().setText(entry.getKey());
                    }
                    for (TextView row : rows) {
                        root.addView(row, new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                    }
                    return root;
                }
            }
            """;

    private static Map<String, byte[]> compile(String screen, String controls) throws IOException {
        return ProjectJavaCompiler.compile(Map.of(
                SCREEN_PATH, screen.getBytes(UTF_8),
                CONTROLS_PATH, controls.getBytes(UTF_8)), () -> false);
    }

    @Test public void genericControlsAcrossPackagesProduceOnlyProjectClasses() throws IOException {
        assertEquals(Set.of("Ldemo/Screen;", "Ldemo/ui/Controls;"), compile(SCREEN, CONTROLS).keySet());
    }

    @Test public void collectionElementTypeIsEnforcedAcrossSources() {
        String incompatible = SCREEN.replace("Map<String, Button> actions", "Map<String, TextView> actions");
        var error = assertThrows(ProjectJavaCompiler.Failure.class, () -> compile(incompatible, CONTROLS));
        assertEquals(SCREEN_PATH, error.path());
        assertEquals(10, error.line());
    }

    @Test public void missingMemberPointsIntoEditedDependencyAndDoesNotPoisonRetry() throws IOException {
        String draft = CONTROLS.replace("return actions;",
                "/* 🔧 */ actions.get(\"save\").missingMember();\n        return actions;")
                .replace("\n", "\r\n");
        var error = assertThrows(ProjectJavaCompiler.Failure.class, () -> compile(SCREEN, draft));
        int start = draft.indexOf("missingMember");
        assertEquals(CONTROLS_PATH, error.path());
        assertEquals(10, error.line());
        assertEquals(start - draft.lastIndexOf('\n', start), error.column());
        assertEquals(2, compile(SCREEN, draft.replace("missingMember()", "setText(\"保存\")")).size());
    }
}
