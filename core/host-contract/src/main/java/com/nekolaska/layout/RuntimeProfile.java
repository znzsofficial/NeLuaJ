package com.nekolaska.layout;

import java.util.Arrays;
import java.util.Collections;
import java.util.ArrayList;
import java.util.List;

/** Exported dependency surface. Never infer this from the IDE class loader.
 * This is an availability contract for trusted code, not an access sandbox. */
public enum RuntimeProfile {
    LITE("lite", "nelua-template.apk", null, Collections.emptyList(),
            "android.widget.Button", "android.widget.EditText", "android.widget.TextView",
            "android.widget.ImageView", "android.widget.CheckBox", "android.widget.Switch",
            "android.widget.ProgressBar", "android.widget.RadioButton", "android.widget.SeekBar",
            "android.widget.Toolbar"),
    ANDROIDX("androidx", "nelua-androidx.apk", LITE, Arrays.asList(
            "androidx.core.view.ViewCompat", "androidx.core.content.ContextCompat",
            "androidx.recyclerview.widget.LinearLayoutManager",
            "androidx.recyclerview.widget.GridLayoutManager"),
            "androidx.appcompat.widget.AppCompatButton",
            "androidx.appcompat.widget.AppCompatTextView",
            "androidx.appcompat.widget.AppCompatEditText",
            "androidx.appcompat.widget.AppCompatImageView",
            "androidx.appcompat.widget.AppCompatCheckBox",
            "androidx.appcompat.widget.SwitchCompat",
            "androidx.appcompat.widget.Toolbar",
            "androidx.core.widget.NestedScrollView",
            "androidx.recyclerview.widget.RecyclerView"),
    MATERIAL("material", "nelua-material.apk", ANDROIDX, Arrays.asList(
            "com.google.android.material.snackbar.Snackbar",
            "com.google.android.material.dialog.MaterialAlertDialogBuilder"),
            "com.google.android.material.button.MaterialButton",
            "com.google.android.material.button.MaterialButtonToggleGroup",
            "com.google.android.material.card.MaterialCardView",
            "com.google.android.material.checkbox.MaterialCheckBox",
            "com.google.android.material.radiobutton.MaterialRadioButton",
            "com.google.android.material.materialswitch.MaterialSwitch",
            "com.google.android.material.progressindicator.LinearProgressIndicator",
            "com.google.android.material.progressindicator.CircularProgressIndicator",
            "com.google.android.material.chip.Chip",
            "com.google.android.material.chip.ChipGroup",
            "com.google.android.material.floatingactionbutton.FloatingActionButton",
            "com.google.android.material.textfield.TextInputEditText",
            "com.google.android.material.textfield.MaterialAutoCompleteTextView",
            "com.google.android.material.textfield.TextInputLayout",
            "com.google.android.material.textview.MaterialTextView",
            "com.google.android.material.appbar.MaterialToolbar",
            "com.google.android.material.appbar.AppBarLayout",
            "com.google.android.material.bottomnavigation.BottomNavigationView");

    public final String id, templateAsset;
    private final List<String> classes, widgets;

    RuntimeProfile(String id, String templateAsset, RuntimeProfile base, List<String> helpers, String... views) {
        this.id = id;
        this.templateAsset = templateAsset;
        List<String> names = new ArrayList<>();
        if (base != null) names.addAll(base.classes);
        names.addAll(helpers);
        // Platform imports come from the Android SDK index, not this supplement.
        if (base != null) names.addAll(Arrays.asList(views));
        classes = Collections.unmodifiableList(names);
        List<String> controls = new ArrayList<>();
        if (base != null) controls.addAll(base.widgets);
        controls.addAll(Arrays.asList(views));
        widgets = Collections.unmodifiableList(controls);
    }

    public static RuntimeProfile parse(String id) {
        for (RuntimeProfile profile : values()) if (profile.id.equals(id)) return profile;
        throw new IllegalArgumentException("runtime 仅支持 lite、androidx 或 material");
    }

    public List<String> classes() { return classes; }
    /** Resource names keep the Lite template independent of support libraries. */
    public String themeName() {
        return switch (this) {
            case LITE -> null;
            case ANDROIDX -> "Theme.AppCompat.DayNight.NoActionBar";
            case MATERIAL -> "Theme.Material3.DayNight.NoActionBar";
        };
    }
    public List<String> widgets() { return widgets; }

    public boolean allowsClass(String name) {
        if (name.startsWith("android.") || name.startsWith("java.") || name.startsWith("javax.")
                || name.startsWith("org.json.") || name.startsWith("org.xml.")
                || name.startsWith("org.w3c.") || name.startsWith("org.xmlpull.")
                || name.startsWith("dalvik.")) return true;
        if (this != LITE &&
                (name.startsWith("androidx.appcompat.") || name.startsWith("androidx.core.") ||
                 name.startsWith("androidx.recyclerview."))) return true;
        return this == MATERIAL && name.startsWith("com.google.android.material.");
    }
}
