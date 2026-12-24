package com.nekolaska.ui;

import android.util.Log;
import com.nekolaska.host.LuaPage;
import com.nekolaska.host.OwnerLuaPage;
import com.nekolaska.host.LuaTaskHost;
import com.nekolaska.http.HttpRequests;
import com.nekolaska.files.AppFiles;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;

/** One Activity's resources, including partial startup. Lifecycle transitions run on main. */
final class PageSession {
    private final Consumer<Throwable> errors;
    private boolean closed;
    LuaHost.Loading loading;
    Runnable detachResources;
    LuaPage page;
    OwnerLuaPage owner;
    PageEnvironment environment;
    LuaTaskHost workers;
    HttpRequests http;
    AppFiles files;

    PageSession(Consumer<Throwable> errors) { this.errors = errors; }

    boolean closed() { return closed; }

    boolean hasBackHandler() {
        return !closed && owner != null && owner.hasBackHandler();
    }

    boolean backPressed() {
        return !closed && owner != null && consume(owner::backPressed);
    }

    boolean hasMenuHandler() {
        return !closed && environment != null && owner != null && owner.hasMenuHandler();
    }

    void createOptionsMenu(android.view.Menu menu) {
        if (!closed && owner != null) invoke(() -> owner.createOptionsMenu(menu));
    }

    boolean optionsItemSelected(android.view.MenuItem item) {
        return !closed && owner != null && consume(() -> owner.optionsItemSelected(item));
    }

    private boolean consume(BooleanSupplier action) {
        try { return action.getAsBoolean(); }
        catch (RuntimeException | LinkageError | StackOverflowError failure) {
            errors.accept(failure);
            return false;
        }
    }

    void resume() {
        if (!closed && owner != null) invoke(owner::resume);
    }

    void pause() {
        if (!closed && owner != null) invoke(owner::pause);
    }

    private void invoke(Runnable action) {
        try { action.run(); }
        catch (RuntimeException | LinkageError | StackOverflowError failure) { errors.accept(failure); }
    }

    void close(LuaUi ui, PageDocuments documents, boolean changingConfiguration) {
        if (closed) return;
        closed = true;
        // Lua's destruction hook still has its page environment until it returns.
        if (owner != null) invoke(owner::close);
        if (environment != null) invoke(environment::close);
        if (documents != null) invoke(documents::close);
        if (ui != null) invoke(ui::close);
        if (detachResources != null) {
            invoke(detachResources);
            detachResources = null;
        }
        if (loading != null) invoke(() -> loading.close(changingConfiguration));
        if (page != null) invoke(() -> page.close(() -> Log.i("NeLuaScreen", "Page released")));
        if (workers != null) invoke(workers::close);
        if (http != null) invoke(http::close);
        if (files != null) invoke(files::close);
    }
}
