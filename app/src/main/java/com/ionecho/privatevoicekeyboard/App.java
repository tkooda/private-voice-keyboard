package com.ionecho.privatevoicekeyboard;

import android.app.Application;

import com.google.android.material.color.DynamicColors;

/**
 * Enables Material You dynamic color on Android 12+, and gives the model
 * tests (ModelJobs) their context, and on the first run the Spoken language
 * its default. Runs in every process (including the keyboard service).
 */
public class App extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        DynamicColors.applyToActivitiesIfAvailable(this);
        ModelJobs.init(this);
        SettingsActivity.initLanguage(this);
    }
}
