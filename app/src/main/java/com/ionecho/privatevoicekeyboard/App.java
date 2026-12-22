package com.ionecho.privatevoicekeyboard;

import android.app.Application;

import com.google.android.material.color.DynamicColors;

/**
 * Enables Material You dynamic color on Android 12+. Runs in every process
 * (including the keyboard service).
 */
public class App extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        DynamicColors.applyToActivitiesIfAvailable(this);
    }
}
