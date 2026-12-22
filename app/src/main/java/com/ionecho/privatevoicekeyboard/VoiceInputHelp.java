package com.ionecho.privatevoicekeyboard;

import android.app.Activity;
import android.content.Intent;
import android.speech.RecognizerIntent;
import android.util.Log;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;

import java.util.ArrayList;

/**
 * Voice input in other apps: the setup help and the "Try voice input" test,
 * shared by step 5 of the Setup card and Settings > Other apps.
 */
final class VoiceInputHelp {
    private static final String TAG = "VoiceInputHelp";
    private static final int REQ_VOICE_TEST = 202;

    private VoiceInputHelp() {}

    static void showHelp(Activity activity) {
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.voice_help_title)
                .setMessage(R.string.voice_help_body)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    /**
     * One-tap self-test: fires the exact intent a keyboard's mic does. If ours is
     * the sole handler it launches straight away; if several apps handle it the
     * system shows a chooser, where the user can pick us and "Always", which sets
     * the default and completes step 5 of the Setup card on return.
     */
    static void launchTest(Activity activity) {
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        try {
            activity.startActivityForResult(intent, REQ_VOICE_TEST);
        } catch (RuntimeException e) {
            Log.w(TAG, "No RECOGNIZE_SPEECH handler", e);
            snackbar(activity, activity.getString(R.string.voice_test_failed));
        }
    }

    /** Shows what the test heard; call it from onActivityResult. Other requests are ignored. */
    static void showTestResult(Activity activity, int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_VOICE_TEST || resultCode != Activity.RESULT_OK || data == null) {
            return;
        }
        String heard = null;
        try {
            ArrayList<String> results =
                    data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            heard = (results != null && !results.isEmpty()) ? results.get(0) : null;
        } catch (RuntimeException e) {
            // Another app picked in the chooser may send anything.
            Log.w(TAG, "Unreadable voice test result", e);
        }
        snackbar(activity, heard != null && !heard.trim().isEmpty()
                ? activity.getString(R.string.voice_test_ok, heard)
                : activity.getString(R.string.voice_test_empty));
    }

    private static void snackbar(Activity activity, String message) {
        Snackbar.make(activity.findViewById(android.R.id.content), message,
                Snackbar.LENGTH_LONG).show();
    }
}
