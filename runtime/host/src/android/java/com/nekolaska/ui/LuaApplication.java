package com.nekolaska.ui;

import android.app.Application;
import android.content.SharedPreferences;
import com.nekolaska.host.LuaTaskHost;
import java.io.IOException;

/** Optional Android application hooks for packaged projects. */
public class LuaApplication extends Application implements LuaTaskHost.Operations {
    protected SharedPreferences storage() { return getSharedPreferences("nelua", MODE_PRIVATE); }

    /** Override for application-specific operations. Runs on the same serial queue as store.*. */
    protected Object[] request(String operation, Object[] args) throws IOException {
        return new Object[]{null, "unknown"};
    }

    @Override public final Runnable register(String op, Object[] args, LuaTaskHost.Reply reply) {
        return LuaHost.of(this).register(null, op, args, reply);
    }
}
