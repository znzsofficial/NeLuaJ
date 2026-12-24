package com.nekolaska.ui;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.AttributeSet;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import com.nekolaska.platform.PageActivityBase;
import java.util.Collections;
import java.util.Map;

/** Activity adapter shared by Lite, packaged support profiles and the legacy runner. */
public class LuaScreenActivity extends PageActivityBase {
    protected String module() { return "main"; }
    protected boolean trustedJava() { return false; }
    protected Map<String,String> endpoints() { return Collections.emptyMap(); }
    protected Map<String,Class<? extends LuaScreenActivity>> routes() { return Collections.emptyMap(); }

    protected PageController createController() {
        return new PageController(this, manifestOwnsTheme(), null, ProjectPageActivity.class,
                this instanceof ProjectPageActivity) {
            @Override protected String module() { return LuaScreenActivity.this.module(); }
            @Override protected boolean trustedJava() { return LuaScreenActivity.this.trustedJava(); }
            @Override protected Map<String,String> endpoints() { return LuaScreenActivity.this.endpoints(); }
            @Override protected Map<String,Class<? extends LuaScreenActivity>> routes() {
                return LuaScreenActivity.this.routes();
            }
        };
    }

    private PageController page;

    @Override public View onCreateView(View parent, String name, Context context, AttributeSet attrs) {
        View view = page == null ? null : page.createProjectView(name, context, attrs);
        return view != null ? view : super.onCreateView(parent, name, context, attrs);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        page = createController();
        page.onCreate(state, retainedPageState());
    }

    @Override protected final Object retainPageState() { return page.retained(); }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        page.onSaveInstanceState(state);
    }

    @Override public boolean onCreateOptionsMenu(Menu menu) {
        boolean inherited = super.onCreateOptionsMenu(menu);
        return (page != null && page.onCreateOptionsMenu(menu)) || inherited;
    }

    @Override public boolean onOptionsItemSelected(MenuItem item) {
        return (page != null && page.onOptionsItemSelected(item)) || super.onOptionsItemSelected(item);
    }

    @Override protected void onResume() {
        super.onResume();
        page.onResume();
    }

    @Override protected void onPause() {
        page.onPause();
        super.onPause();
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] grants) {
        super.onRequestPermissionsResult(code, names, grants);
        page.onRequestPermissionsResult(code, names, grants);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        page.onActivityResult(request, result, data);
    }

    @Override protected void onDestroy() {
        try { if (page != null) page.onDestroy(); }
        finally { super.onDestroy(); }
    }
}
