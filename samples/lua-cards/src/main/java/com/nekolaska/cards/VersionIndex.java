package com.nekolaska.cards;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Only the numeric release name is shown. Never execute content from the remote index. */
public final class VersionIndex {
    private VersionIndex() {}
    private static final Pattern RELEASE = Pattern.compile(
            "lua-([1-9][0-9]{0,2})\\.([0-9]{1,3})\\.([0-9]{1,3})\\.tar\\.gz");
    public static String latest(String listing) {
        Matcher matcher = RELEASE.matcher(listing);
        int highest = 0;
        String version = null;
        while (matcher.find()) {
            int value = 0;
            for (int i = 1; i <= 3; i++) value = value * 1000 + Integer.parseInt(matcher.group(i));
            if (value > highest) {
                highest = value;
                version = listing.substring(matcher.start(1), matcher.end(3));
            }
        }
        return version;
    }

}
