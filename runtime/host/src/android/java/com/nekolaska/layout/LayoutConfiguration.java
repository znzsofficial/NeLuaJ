package com.nekolaska.layout;

import android.content.res.Configuration;

/** Take the same configuration snapshot for previews, Lua and rendered attributes. */
public final class LayoutConfiguration {
    private LayoutConfiguration() {}

    public static LayoutSpec.Resources capture(Configuration config, ResourceCatalog catalog) {
        var locales = config.getLocales();
        String locale = locales.isEmpty() ? "" : locales.get(0).toLanguageTag();
        boolean night = (config.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        return new LayoutSpec.Resources(catalog, locale, night);
    }
}
