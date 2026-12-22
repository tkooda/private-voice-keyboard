package com.ionecho.privatevoicekeyboard;

import android.content.Context;
import android.content.res.Configuration;

/** The app and the keyboard follow the system dark mode. */
public final class ThemePrefs {
    private ThemePrefs() {}

    /** True if the given context currently resolves to night (dark) resources. */
    public static boolean isNight(Context context) {
        int flags = context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return flags == Configuration.UI_MODE_NIGHT_YES;
    }
}
