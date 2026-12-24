package com.ionecho.privatevoicekeyboard;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.util.Log;

import com.google.android.material.color.DynamicColors;

/**
 * Enables Material You dynamic color on Android 12+, and gives the model
 * tests (ModelJobs) their context, and on the first run the Spoken language
 * its default. Runs in every process (including the keyboard service).
 * Counts the started activities, for the model tests.
 */
public class App extends Application {
    private static final String TAG = "App";
    /** The number of started activities of this process; main thread only. */
    private static int started;

    /** Whether an activity of this app shows: the app is not in the background. */
    static boolean inForeground() {
        return started > 0;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        DynamicColors.applyToActivitiesIfAvailable(this);
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override
            public void onActivityStarted(Activity activity) {
                started++;
            }

            @Override
            public void onActivityStopped(Activity activity) {
                started--;
            }

            @Override
            public void onActivityCreated(Activity activity, Bundle state) {}

            @Override
            public void onActivityResumed(Activity activity) {}

            @Override
            public void onActivityPaused(Activity activity) {}

            @Override
            public void onActivitySaveInstanceState(Activity activity, Bundle state) {}

            @Override
            public void onActivityDestroyed(Activity activity) {}
        });
        ModelJobs.init(this);
        SettingsActivity.initLanguage(this);
    }

    // Called from Rust with the engine status while it loads the active model
    // again after the model tests (ModelTester.loadActiveModelNative).
    public void onStatusUpdate(String status) {
        Log.d(TAG, "engine: " + status);
    }
}
