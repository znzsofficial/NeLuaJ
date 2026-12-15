package com.nekolaska.cards;

import com.nekolaska.ui.LuaScreenActivity;
import java.util.Collections;
import java.util.Map;

public final class CardsActivity extends LuaScreenActivity {
    @Override protected boolean trustedJava() { return true; }

    @Override protected Map<String,Class<? extends LuaScreenActivity>> routes() {
        return Collections.singletonMap("catalog", CatalogActivity.class);
    }

    @Override protected Map<String,String> endpoints() {
        return Collections.singletonMap("index", "fixture".equals(BuildConfig.BUILD_TYPE)
                ? "http://127.0.0.1:18731/index" : "https://www.lua.org/ftp/");
    }
}
