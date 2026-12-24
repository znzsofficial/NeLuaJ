package com.nekolaska.runner;

import com.nekolaska.ui.LuaScreenActivity;
import com.nekolaska.ui.PageController;
import com.nekolaska.ui.ProjectPageActivity;

/** Platform entry for Lite and for separately installed companion runners. */
public final class RunActivity extends LuaScreenActivity {
    @Override protected PageController createController() {
        return new RunPage(this, null, ProjectPageActivity.class);
    }
}
