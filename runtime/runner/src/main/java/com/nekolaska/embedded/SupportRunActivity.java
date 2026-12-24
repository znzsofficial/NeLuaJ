package com.nekolaska.embedded;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.AttributeSet;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import androidx.appcompat.app.AppCompatActivity;
import com.nekolaska.layout.RuntimeProfile;
import com.nekolaska.runner.RunPage;
import com.nekolaska.platform.SupportPageBack;
import com.nekolaska.ui.PageBack;
import com.nekolaska.ui.PageController;

/** The explicit component selects its theme before AppCompat initializes. Child routes
 * use the identical component and the pinned image, never a new compile or URI grant. */
public abstract class SupportRunActivity extends AppCompatActivity implements PageBack.Host {
    @Override public final Runnable installPageBack(PageBack callback) {
        return SupportPageBack.install(this, callback);
    }

    public static final class AndroidX extends SupportRunActivity {}
    public static final class Material extends SupportRunActivity {}

    private PageController createController() {
        RuntimeProfile profile = this instanceof Material ? RuntimeProfile.MATERIAL : RuntimeProfile.ANDROIDX;
        return getIntent().hasExtra("session")
                ? new PageController(this, true, profile, getClass(), true)
                : new RunPage(this, profile, getClass());
    }

    private PageController page;

    @Override public View onCreateView(View parent, String name, Context context, AttributeSet attrs) {
        View view = page == null ? null : page.createProjectView(name, context, attrs);
        return view != null ? view : super.onCreateView(parent, name, context, attrs);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        page = createController();
        page.onCreate(state, getLastCustomNonConfigurationInstance());
    }

    @Override public Object onRetainCustomNonConfigurationInstance() { return page.retained(); }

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
